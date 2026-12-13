package com.vsense.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

object Tts {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var initialized = false
    @Volatile private var queued: String? = null
    private val completed = java.util.concurrent.atomic.AtomicInteger()
    val completedCount get() = completed.get()
    val available get() = ready
    private val main = Handler(Looper.getMainLooper())
    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) { state -> main.post {
            val engine = tts
            initialized = true
            if (state == TextToSpeech.SUCCESS && engine != null) {
                val voice = engine.voices.orEmpty().filter { !it.isNetworkConnectionRequired &&
                    !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) && it.locale.language == "en" }
                    .sortedByDescending { if (it.locale == Locale.getDefault()) 2 else if (it.locale == Locale.US) 1 else 0 }.firstOrNull()
                ready = voice != null
                if (voice != null) engine.voice = voice
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { Log.i("VSenseTts", "utterance started") }
                    override fun onDone(id: String?) { completed.incrementAndGet(); Log.i("VSenseTts", "utterance completed") }
                    override fun onError(id: String?) { Log.i("VSenseTts", "utterance failed") }
                })
                Log.i("VSenseTts", "initialized offlineEnglishVoice=$ready")
                val pending = queued; queued = null
                if (ready && pending != null) speak(pending)
            } else { ready = false; queued = null; Log.i("VSenseTts", "initialization failed") }
        } }
        main.postDelayed({ if (!ready) { initialized = true; queued = null; Log.i("VSenseTts", "offline voice not ready; check Android TTS voice pack") } }, 6000)
    }
    fun speak(text: String) { main.post {
        if (ready) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vs-${System.nanoTime()}")
        else if (!initialized) queued = text
        else Log.i("VSenseTts", "offline voice unavailable")
    } }
    fun isSpeaking(): Boolean = queued != null || tts?.isSpeaking == true
    fun stop() { main.post { queued = null; tts?.stop() } }
}

/** One recognizer session at a time; cancellation destroys only the captured old instance. */
class Stt(private val ctx: Context) : CommandSpeech {
    private var rec: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0L
    override var listening = false; private set
    private var active = false
    private var offlineEngine: Boolean? = null
    override var lastFailure: SpeechFailure? = null; private set
    var engineCreations = 0; private set
    override val engineLabel get() = "${if (offlineEngine == true) "On-device speech" else "System speech"} · ${Locale.getDefault().toLanguageTag()}"
    fun onDeviceAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
    fun available() = onDeviceAvailable() || SpeechRecognizer.isRecognitionAvailable(ctx)
    override fun listen(onPartial: (String) -> Unit, onResult: (String) -> Unit, onFail: (String) -> Unit, onReady: () -> Unit, onSpeechStart: () -> Unit) {
        main.post {
            // A completed session can be reused. Recreating it every few seconds caused
            // ERROR_RECOGNIZER_BUSY / SERVER_DISCONNECTED on the physical Motorola.
            if (active) cancelNow()
            generation++; lastFailure = null
            val ticket = generation
            fun fail(failure: SpeechFailure) {
                if (ticket != generation) return
                active = false; listening = false; lastFailure = failure
                Log.i("VSenseSpeech", "failure kind=${failure.kind} code=${failure.code} session=$ticket")
                onFail(failure.message)
            }
            val useOffline = onDeviceAvailable()
            if (!available()) { fail(SpeechFailure(SpeechFailureKind.CONFIGURATION, "No speech recognition service installed. Install one in Android settings.")); return@post }
            if (!useOffline && (Store.offlineOnly || !ProfilePrefs.allowNetworkSpeech)) {
                // Also release a previously permitted system recognizer on a policy change.
                val old = rec; rec = null; offlineEngine = null
                try { old?.destroy() } catch (_: Exception) {}
                fail(SpeechFailure(SpeechFailureKind.CONFIGURATION, if (Store.offlineOnly) "Offline-only mode blocks network speech. Install an on-device speech service and language pack." else "Enable a phone speech pack, or deliberately allow system/network speech in Settings.")); return@post
            }
            try {
                if (rec != null && offlineEngine != useOffline) {
                    rec?.destroy(); rec = null
                }
                val r = rec ?: (if (useOffline) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)).also { engineCreations++ }
                rec = r
                offlineEngine = useOffline
                active = true
                var finished = false
                fun finish(result: String?, failure: SpeechFailure?) {
                    if (ticket != generation || finished) return
                    finished = true; active = false; listening = false
                    if (result != null) {
                        // Never log recognized speech, images, tokens or keys.
                        Log.i("VSenseSpeech", "result received session=$ticket")
                        onResult(result)
                    } else fail(failure ?: SpeechPolicy.native(7))
                }
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { if (ticket == generation && !finished) { listening = true; Log.i("VSenseSpeech", "ready engine=${if (useOffline) "on-device" else "system"} language=${Locale.getDefault().toLanguageTag()} session=$ticket creations=$engineCreations"); onReady() } }
                    override fun onBeginningOfSpeech() { if (ticket == generation && !finished) onSpeechStart() }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) { finish(null, SpeechPolicy.native(error)) }
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                        if (text.isNullOrEmpty()) finish(null, SpeechPolicy.native(7)) else finish(text, null)
                    }
                    override fun onPartialResults(partialResults: Bundle?) { if (ticket == generation && !finished) partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial) }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
                Log.i("VSenseSpeech", "start engine=${if (useOffline) "on-device" else "system"} session=$ticket creations=$engineCreations")
                r.startListening(intent)
            } catch (_: SecurityException) { fail(SpeechPolicy.native(9)) }
            catch (_: Exception) {
                val old = rec; rec = null; offlineEngine = null
                try { old?.destroy() } catch (_: Exception) {}
                fail(SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech could not start. Retry or check Android speech settings."))
            }
        }
    }
    private fun cancelNow() {
        generation++; listening = false; active = false
        val old = rec; rec = null; offlineEngine = null
        try { old?.cancel(); old?.destroy() } catch (_: Exception) {}
    }
    override fun stop() { if (Looper.myLooper() == Looper.getMainLooper()) cancelNow() else main.post { cancelNow() } }
}

object Loc {
    @SuppressLint("MissingPermission") fun last(ctx: Context): Location? = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.filter { valid(it) }.maxByOrNull { it.time }
    } catch (_: SecurityException) { null }
    fun valid(l: Location) = l.latitude.isFinite() && l.longitude.isFinite() && l.latitude in -90.0..90.0 && l.longitude in -180.0..180.0
    fun freshness(t: Long?): String {
        if (t == null || t <= 0) return "Location unavailable"
        val age = System.currentTimeMillis() - t
        return when { age < 0 -> "Timestamp uncertain"; age < 120000 -> "Received recently, not live tracking"; age < 1800000 -> "Last known ${(age / 60000)} min ago"; else -> "Stale: ${age / 60000} min ago" }
    }
}

object WhatsApp {
    fun open(ctx: Context, contactName: String, message: String): String {
        val c = Store.contacts.firstOrNull { it.name.equals(contactName, true) }
        val phone = c?.phone?.filter { it.isDigit() } ?: ""
        val uri = Uri.parse(if (phone.isNotEmpty()) "https://wa.me/$phone?text=${Uri.encode(message)}" else "https://wa.me/?text=${Uri.encode(message)}")
        val i = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { i.setPackage("com.whatsapp"); ctx.startActivity(i); "WhatsApp opened. Tap Send to deliver." }
        catch (_: Exception) { try { i.setPackage(null); ctx.startActivity(i); "WhatsApp opened in browser; choose the contact and send." } catch (_: Exception) { "Could not open WhatsApp." } }
    }
}
object Haptics {
    fun buzz(ctx: Context, ms: Long = 40) {
        try { (ctx.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).vibrate(android.os.VibrationEffect.createOneShot(ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
    }
}
