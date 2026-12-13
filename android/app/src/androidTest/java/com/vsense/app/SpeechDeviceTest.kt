package com.vsense.app

import android.os.Build
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Physical microphone test: results are discarded, never parsed/executed/logged/recorded. */
@RunWith(AndroidJUnit4::class)
class SpeechDeviceTest {
    @Test fun offlineRecognizerIsReadyAndReusesOneEngineAcrossSixSessions() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val stt = Stt(ctx)
        var offline = false
        inst.runOnMainSync { offline = stt.onDeviceAvailable() }
        assertTrue("No on-device speech service; this test must not silently use a network engine", offline)
        val ready = AtomicInteger()
        val results = AtomicInteger()
        val failures = mutableListOf<SpeechFailure>()
        try {
            repeat(6) {
                val done = CountDownLatch(1)
                val failure = AtomicReference<SpeechFailure?>()
                inst.runOnMainSync {
                    stt.listen(onResult = { results.incrementAndGet(); done.countDown() }, onFail = {
                        failure.set(stt.lastFailure); done.countDown()
                    }, onReady = { ready.incrementAndGet() })
                }
                assertTrue("Speech session $it hung without a result/error", done.await(18, TimeUnit.SECONDS))
                failure.get()?.let { f -> failures.add(f) }
                Thread.sleep(800)
            }
            println("VSENSE_SPEECH_CHECK engine=on-device locale=${Locale.getDefault().toLanguageTag()} ready=${ready.get()} sessions=6 creations=${stt.engineCreations} resultCount=${results.get()} failureCodes=${failures.map { it.code }}")
            assertEquals("The microphone did not become ready in every session", 6, ready.get())
            assertEquals("Completed idle sessions should reuse a single recognizer", 1, stt.engineCreations)
            assertTrue("Unexpected native errors: ${failures.map { it.code }}", failures.all { it.kind == SpeechFailureKind.SILENCE })
        } finally { inst.runOnMainSync { stt.stop() } }
    }

    @Test fun reportOfflineLanguageSupportWithoutDownloadingAnything() {
        if (Build.VERSION.SDK_INT < 33) return
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val done = CountDownLatch(1)
        var recognizer: SpeechRecognizer? = null
        inst.runOnMainSync {
            assertTrue(SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            recognizer!!.checkRecognitionSupport(intent, ctx.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    println("VSENSE_SPEECH_SUPPORT locale=${Locale.getDefault().toLanguageTag()} installed=${support.installedOnDeviceLanguages} pending=${support.pendingOnDeviceLanguages}")
                    done.countDown()
                }
                override fun onError(error: Int) {
                    // A provider may legally decline this optional query; actual microphone
                    // readiness remains asserted by the six-session physical test above.
                    println("VSENSE_SPEECH_SUPPORT queryUnavailableCode=$error")
                    done.countDown()
                }
            })
        }
        try { assertTrue("Offline support query never returned", done.await(12, TimeUnit.SECONDS)) }
        finally { inst.runOnMainSync { recognizer?.destroy() } }
    }
}
