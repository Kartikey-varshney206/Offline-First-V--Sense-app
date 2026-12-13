package com.vsense.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Continuous, local keyword-only inference. PCM is consumed in RAM, never saved or uploaded. */
class WakeListener(private val ctx: Context) {
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "vsense-keywords").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    private var worker: Job? = null
    @Volatile private var microphone: AudioRecord? = null
    private var spotter: KeywordSpotter? = null // accessed only on the dedicated worker
    var captureStarts = 0; private set
    @Volatile var armed = false; private set

    companion object {
        const val RATE = 16000
        fun config() = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "wake/encoder.int8.onnx",
                    decoder = "wake/decoder.int8.onnx",
                    joiner = "wake/joiner.int8.onnx"
                ),
                tokens = "wake/tokens.txt", numThreads = 1, provider = "cpu", modelType = "zipformer2", debug = false
            ),
            maxActivePaths = 8,
            keywordsFile = "wake/keywords.txt", keywordsScore = 2.0f,
            keywordsThreshold = 0.20f, numTrailingBlanks = 2
        )
    }

    fun start(onReady: () -> Unit, onKeyword: () -> Unit, onFailure: (String) -> Unit, repeatKeywords: Boolean = false) {
        check(worker?.isActive != true) { "Previous wake microphone must be stopped before starting" }
        val ticket = generation.incrementAndGet()
        val phrases = Store.wakeWords
        worker = scope.launch {
            var decoder: WakeUtteranceDetector? = null
            var record: AudioRecord? = null
            var matched = false
            var failure: String? = null
            var lastWakeAt = 0L
            try {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    failure = "Allow microphone permission to enable offline wake listening."; return@launch
                }
                val kws = spotter ?: KeywordSpotter(ctx.assets, config()).also { spotter = it }
                ensureActive()
                val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
                decoder = WakeUtteranceDetector(ctx.assets, kws, tokenizer.keywords(phrases).replace('\n', '/'))
                val minBytes = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                check(minBytes > 0) { "16kHz mono microphone unavailable" }
                record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes * 2, 6400))
                check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone could not initialize" }
                microphone = record
                ensureActive()
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone could not start" }
                armed = true; captureStarts++
                Log.i("VSenseWake", "armed capture=$captureStarts engine=offline-keywords")
                main.post { if (ticket == generation.get()) onReady() }
                val pcm = ShortArray(1600)
                var ownSpeech = false
                while (isActive && ticket == generation.get()) {
                    val n = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IllegalStateException("Microphone read failed")
                    if (n == 0) continue
                    // Keep the microphone open but discard/reset during our own TTS.
                    // This prevents self-triggering without silence-session mic cycling.
                    if (Tts.isSpeaking()) {
                        if (!ownSpeech) decoder.reset()
                        ownSpeech = true; continue
                    }
                    if (ownSpeech) { decoder.reset(); ownSpeech = false }
                    val samples = FloatArray(n) { pcm[it] / 32768f }
                    if (decoder.accept(samples)) {
                        // Only boolean events leave the worker. The check never opens command STT.
                        if (repeatKeywords) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastWakeAt >= 1000) {
                                lastWakeAt = now
                                main.post { if (ticket == generation.get()) onKeyword() }
                            }
                        } else matched = true
                    }
                    if (matched) break
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { failure = "Microphone permission is required for offline wake listening." }
            catch (_: Exception) { failure = "Offline wake listener could not run. Close other microphone apps and retry." }
            catch (_: LinkageError) { failure = "Offline wake runtime is unavailable on this phone. Tap-to-speak is still available." }
            finally {
                armed = false
                try { record?.stop() } catch (_: Exception) {}
                record?.release()
                if (microphone === record) microphone = null
                decoder?.release()
                Log.i("VSenseWake", "released matched=$matched capture=$captureStarts")
                // The capture is fully released BEFORE acknowledging or opening command STT.
                if (ticket == generation.get()) main.post {
                    if (ticket == generation.get()) {
                        if (matched) onKeyword() else failure?.let(onFailure)
                    }
                }
            }
        }
    }

    fun stop() {
        generation.incrementAndGet(); armed = false
        try { microphone?.stop() } catch (_: Exception) {}
        worker?.cancel()
    }
    suspend fun stopAndAwait() {
        val old = worker
        stop()
        withContext(NonCancellable) { old?.join() }
    }
    suspend fun release() {
        stopAndAwait()
        withContext(dispatcher) { spotter?.release(); spotter = null }
    }
}
