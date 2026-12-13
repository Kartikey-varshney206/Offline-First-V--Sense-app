package com.vsense.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.KeywordSpotter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Synthetic stimuli and metadata only. No ambient transcript/audio is saved or acted upon. */
@RunWith(AndroidJUnit4::class)
class ContinuousWakeDeviceTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    @Before fun keepMicrophoneTestForeground() {
        inst.startActivitySync(android.content.Intent(ctx, WakeDiagnosticActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        inst.waitForIdleSync()
        // The diagnostic owns the microphone. Never allow the production assistant
        // to interpret test/background speech or compete with this capture.
        inst.runOnMainSync { VoiceService.stop(ctx); Assistant.reset(ctx) }
        inst.waitForIdleSync()
    }
    private fun pcm(name: String): FloatArray {
        val bytes = inst.context.assets.open("wake-fixtures/$name.wav").use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val type = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = b.getInt(pos + 4)
            require(size >= 0 && pos + 8 + size <= bytes.size)
            if (type == "fmt ") {
                require(b.getShort(pos + 8).toInt() == 1 && b.getShort(pos + 10).toInt() == 1)
                require(b.getInt(pos + 12) == 16000 && b.getShort(pos + 22).toInt() == 16)
            }
            if (type == "data") return FloatArray(size / 2 + 20000) { i -> if (i < size / 2) b.getShort(pos + 8 + i * 2) / 32768f else 0f }
            pos += 8 + size + size % 2
        }
        error("No PCM data")
    }

    @Test fun syntheticV_senseAndRubixMatchButOrdinarySpeechDoesNot() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        try {
            for (name in listOf("v-sense", "vee-sense", "rubix", "rubiks", "robix", "hey-v-sense", "hey-rubix", "negative", "negative-robot", "negative-ruby", "negative-sense", "negative-message", "negative-six")) {
                val decoder = WakeUtteranceDetector(ctx.assets, kws, tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace('\n', '/'))
                var found = false
                try {
                    val audio = pcm(name)
                    for (start in audio.indices step 1600) {
                        if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) found = true
                    }
                    println("VSENSE_KWS_FIXTURE name=$name matched=$found")
                    assertEquals("Synthetic fixture $name", !name.startsWith("negative"), found)
                } finally { decoder.release() }
            }
        } finally { kws.release() }
    }

    @Test fun idleMicrophoneUsesOneContinuousCaptureForTwentySeconds() {
        val detector = WakeListener(ctx)
        val ready = CountDownLatch(1)
        val hits = AtomicInteger()
        val error = AtomicReference<String?>()
        try {
            inst.runOnMainSync { detector.start(onReady = { ready.countDown() }, onKeyword = { hits.incrementAndGet() }, onFailure = { error.set(it); ready.countDown() }, repeatKeywords = true) }
            assertTrue(ready.await(12, TimeUnit.SECONDS))
            assertNull(error.get())
            Thread.sleep(20000)
            assertEquals("Idle wake microphone must not recreate/restart on silence", 1, detector.captureStarts)
            assertNull(error.get())
            assertEquals("A quiet idle test must not produce a false wake", 0, hits.get())
            assertTrue("Wake capture stopped without a wake phrase", detector.armed)
            println("VSENSE_KWS_CAPTURE durationSeconds=20 starts=${detector.captureStarts} armed=${detector.armed} wakeEvents=${hits.get()}")
        } finally { runBlocking { detector.release() } }
    }

    @Test fun keywordCaptureReleasesBeforeCommandMicrophoneStarts() {
        val detector = WakeListener(ctx)
        val ready = CountDownLatch(1)
        val error = AtomicReference<String?>()
        val stt = Stt(ctx)
        try {
            inst.runOnMainSync { detector.start(onReady = { ready.countDown() }, onKeyword = {}, onFailure = { error.set(it); ready.countDown() }) }
            assertTrue(ready.await(12, TimeUnit.SECONDS)); assertNull(error.get())
            runBlocking { detector.stopAndAwait() }
            assertFalse(detector.armed)
            val commandReady = CountDownLatch(1)
            inst.runOnMainSync { stt.listen(onResult = {}, onFail = { error.set(it); commandReady.countDown() }, onReady = { commandReady.countDown() }) }
            assertTrue(commandReady.await(12, TimeUnit.SECONDS)); assertNull(error.get())
            assertTrue(stt.listening)
            println("VSENSE_KWS_HANDOFF wakeReleased=true commandReady=true")
        } finally { inst.runOnMainSync { stt.stop() }; runBlocking { detector.release() } }
    }

    @Test fun installedOfflineVoiceRendersWakeAcknowledgement() {
        inst.runOnMainSync { Tts.init(ctx) }
        var limit = System.currentTimeMillis() + 10000
        while (!Tts.available && System.currentTimeMillis() < limit) Thread.sleep(100)
        assertTrue("An installed offline English Android TTS voice is needed", Tts.available)
        val before = Tts.completedCount
        Tts.speak(WakeFlow.ACKNOWLEDGEMENT)
        limit = System.currentTimeMillis() + 10000
        while (Tts.completedCount == before && System.currentTimeMillis() < limit) Thread.sleep(100)
        assertTrue("Android TTS did not complete the acknowledgement", Tts.completedCount > before)
        println("VSENSE_KWS_ACK offlineVoiceReady=true completed=true")
    }

    @Test fun thirtyRepeatedSyntheticWakesWithSpeechBoundaries() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        val decoder = WakeUtteranceDetector(ctx.assets, kws, tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace('\n', '/'))
        try {
            repeat(130) { assertFalse("Synthetic silence cannot wake", decoder.accept(FloatArray(1600))) }
            val failures = mutableListOf<String>()
            val positives = mutableMapOf<String, Int>()
            var negativeEvents = 0
            for (name in listOf("v-sense", "rubix", "robix")) repeat(10) { trial ->
                var count = 0
                val audio = pcm(name)
                for (start in audio.indices step 1600) {
                    if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                }
                if (count == 1) positives[name] = (positives[name] ?: 0) + 1
                else failures += "Repeated $name trial ${trial + 1}: $count events, expected 1"
            }
            for (name in listOf("negative", "negative-robot", "negative-ruby", "negative-sense", "negative-message", "negative-six")) repeat(5) { trial ->
                val audio = pcm(name)
                for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) {
                    negativeEvents++; failures += "Repeated negative $name trial ${trial + 1} produced a wake"
                }
            }
            println("VSENSE_KWS_REPEAT vSense=${positives["v-sense"] ?: 0}/10 rubix=${positives["rubix"] ?: 0}/10 robix=${positives["robix"] ?: 0}/10 negativeEvents=$negativeEvents/30 quietPadSeconds=13 speechBoundaries=true synthetic=true")
            assertTrue(failures.joinToString("; "), failures.isEmpty())
        } finally { decoder.release(); kws.release() }
    }

    @Test fun configuredWakeWordsDoNotInheritOtherProfileKeywords() {
        assertEquals("Bootstrap must not add hidden default phrases", 0, ctx.assets.open("wake/keywords.txt").use { it.readBytes().size })
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        val decoder = WakeUtteranceDetector(ctx.assets, kws, tokenizer.keywords("v-sense").replace('\n', '/'))
        try {
            for (name in listOf("rubix", "robix", "v-sense")) {
                var hits = 0
                val audio = pcm(name)
                for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) hits++
                assertEquals("Only configured wake family should match: $name", if (name == "v-sense") 1 else 0, hits)
            }
        } finally { decoder.release(); kws.release() }
    }

    private class NoAudioSpeech(private val beginsSpeech: Boolean = false) : CommandSpeech {
        override var listening = false
        override val engineLabel = "DIAGNOSTIC no-audio fake"
        override val lastFailure: SpeechFailure? = null
        var starts = 0
        lateinit var partial: (String) -> Unit
        lateinit var result: (String) -> Unit
        override fun listen(onPartial: (String) -> Unit, onResult: (String) -> Unit, onFail: (String) -> Unit, onReady: () -> Unit, onSpeechStart: () -> Unit) {
            partial = onPartial
            result = onResult
            starts++; listening = true; onReady()
            if (beginsSpeech) onSpeechStart()
            // Never invokes a text result or consumes microphone audio.
        }
        override fun stop() { listening = false }
    }
    @Test fun wakeOnlyPartialDoesNotInterruptDescriptionCommand() {
        val fake = NoAudioSpeech()
        diagnosticAssistant(fake) {
            inst.runOnMainSync { FrameKeeper.clear(); Assistant.tap(ctx) }
            awaitState(3000) { fake.starts == 1 && Assistant.listening }
            inst.runOnMainSync {
                fake.partial("Rubix")
                assertTrue(Assistant.listening)
                fake.result("Rubix, can you please describe?")
                assertEquals("No recent camera image. Return to the camera first.", Assistant.reply)
                assertEquals(1, fake.starts)
            }
        }
    }
    private fun awaitState(timeout: Long, condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + timeout
        while (!condition() && System.currentTimeMillis() < limit) Thread.sleep(50)
        assertTrue("Assistant state deadline exceeded", condition())
    }
    private fun diagnosticAssistant(fake: NoAudioSpeech, block: () -> Unit) {
        val previous = Store.currentUser
        inst.runOnMainSync {
            // Isolated role exists only in RAM: not registered, persisted, linked or authenticated.
            Store.currentUser = User("wake-diagnostic", "DIAGNOSTIC", Role.BLIND, "")
            Assistant.replaceCommandSpeechForTest(fake)
            Assistant.setWake(ctx, true)
        }
        try { block() } finally {
            inst.runOnMainSync { Assistant.reset(ctx); Assistant.replaceCommandSpeechForTest(null); Store.currentUser = previous }
        }
    }
    @Test fun actualAssistantRearmsAfterQuietCommandInUnderSevenSeconds() {
        val fake = NoAudioSpeech()
        diagnosticAssistant(fake) {
            inst.runOnMainSync { Assistant.tap(ctx) }
            awaitState(3000) { fake.starts > 0 && Assistant.listening }
            val ready = android.os.SystemClock.elapsedRealtime()
            awaitState(7000) { Assistant.wakeArmed && !Assistant.listening }
            assertTrue(android.os.SystemClock.elapsedRealtime() - ready < 7000)
            assertFalse(fake.listening)
            assertNull(Assistant.pending)
        }
    }
    @Test fun actualAssistantEnforcesHardDeadlineEvenAfterSpeechBegan() {
        val fake = NoAudioSpeech(true)
        diagnosticAssistant(fake) {
            inst.runOnMainSync { Assistant.tap(ctx) }
            awaitState(3000) { fake.starts > 0 && Assistant.listening }
            Thread.sleep(4000)
            assertTrue("Speech must not be cut at the quiet-idle limit", Assistant.listening)
            awaitState(10000) { Assistant.wakeArmed && !Assistant.listening }
            assertFalse(fake.listening)
            assertNull(Assistant.pending)
        }
    }
    @Test fun wakeOnlyCheckCannotExecuteCommandsOrOpenCommandSpeech() {
        val fake = NoAudioSpeech()
        diagnosticAssistant(fake) {
            inst.runOnMainSync { Assistant.startWakeCheck(ctx) }
            awaitState(12000) { Assistant.wakeChecking && Assistant.wakeArmed }
            inst.runOnMainSync {
                Assistant.handle(ctx, "rubix notify my guardian with this message diagnostic", false)
                Assistant.handle(ctx, "rubix emergency", false)
            }
            assertEquals(0, fake.starts)
            assertNull(Assistant.pending)
            assertEquals(0, Assistant.sosCountdown)
            assertEquals("", Assistant.transcript)
            inst.runOnMainSync { Assistant.stopWakeCheck(ctx) }
            awaitState(5000) { !Assistant.wakeChecking && Assistant.wakeArmed }
        }
    }
}
