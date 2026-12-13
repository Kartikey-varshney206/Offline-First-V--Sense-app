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
class WakeTuningProbeTest {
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

    @Test fun modelOnlyTuningProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        for (paths in listOf(4, 8, 16, 32)) for (bias in listOf(1.5f, 2.0f)) {
            val config = WakeListener.config().copy(maxActivePaths = paths, keywordsScore = bias, keywordsThreshold = 0.25f)
            val kws = KeywordSpotter(ctx.assets, config)
            val words = tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace(":2.0 #0.20", ":$bias #0.25").replace('\n', '/')
            val decoder = WakeDecoder(kws, words)
            var matches = 0
            try {
                for (name in listOf("v-sense", "rubix")) repeat(5) {
                    val audio = pcm(name)
                    var count = 0
                    for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                    if (count == 1) matches++
                }
                println("VSENSE_KWS_TUNE paths=$paths bias=$bias threshold=0.25 exactTrials=$matches/10")
            } finally { decoder.release(); kws.release() }
        }
    }
    @Test fun modelOnlyExactKeywordProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val dir = java.io.File(ctx.cacheDir, "wake-model-probe").apply { mkdirs() }
        for (name in listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")) {
            val target = java.io.File(dir, name)
            if (!target.exists()) ctx.assets.open("wake/$name").use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        for (paths in listOf(8, 16)) {
            val config = WakeListener.config().copy(maxActivePaths = paths, keywordsScore = 2f, keywordsThreshold = 0.25f)
            config.modelConfig.transducer.encoder = java.io.File(dir, "encoder.int8.onnx").path
            config.modelConfig.transducer.decoder = java.io.File(dir, "decoder.int8.onnx").path
            config.modelConfig.transducer.joiner = java.io.File(dir, "joiner.int8.onnx").path
            config.modelConfig.tokens = java.io.File(dir, "tokens.txt").path
            val words = tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace("#0.20", "#0.25")
            val wordFile = java.io.File(dir, "keywords.txt").apply { writeText(words) }
            config.keywordsFile = wordFile.path
            val kws = KeywordSpotter(config = config)
            val decoder = WakeDecoder(kws, "")
            var matches = 0
            try {
                for (name in listOf("v-sense", "rubix")) repeat(5) { trial ->
                    val audio = pcm(name)
                    var count = 0
                    for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                    if (count == 1) matches++
                    println("VSENSE_KWS_EXACT paths=$paths fixture=$name trial=$trial count=$count")
                }
                println("VSENSE_KWS_EXACT_SUMMARY paths=$paths exactTrials=$matches/10")
            } finally { decoder.release(); kws.release() }
        }
    }
    @Test fun modelOnlyPrecisionProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        for (precision in listOf("fp32", "int8")) {
            val config = WakeListener.config().copy(maxActivePaths = 8, keywordsScore = 2f, keywordsThreshold = 0.25f)
            if (precision == "fp32") {
                val dir = java.io.File(ctx.cacheDir, "wake-fp32").apply { mkdirs() }
                for (name in listOf("encoder", "decoder", "joiner")) {
                    val target = java.io.File(dir, "$name.onnx")
                    inst.context.assets.open("wake-fp32/$name.onnx").use { input -> target.outputStream().use { input.copyTo(it) } }
                }
                config.modelConfig.transducer.encoder = java.io.File(dir, "encoder.onnx").path
                config.modelConfig.transducer.decoder = java.io.File(dir, "decoder.onnx").path
                config.modelConfig.transducer.joiner = java.io.File(dir, "joiner.onnx").path
                val tokens = java.io.File(dir, "tokens.txt")
                ctx.assets.open("wake/tokens.txt").use { input -> tokens.outputStream().use { input.copyTo(it) } }
                config.modelConfig.tokens = tokens.path
                config.keywordsFile = java.io.File(dir, "keywords.txt").apply {
                    writeText(tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace("#0.20", "#0.25"))
                }.path
            }
            val kws = KeywordSpotter(if (precision == "fp32") null else ctx.assets, config)
            val words = if (precision == "fp32") "" else tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace("#0.20", "#0.25").replace('\n', '/')
            val decoder = WakeDecoder(kws, words)
            var matches = 0; var negatives = 0
            try {
                for (name in listOf("v-sense", "rubix")) repeat(10) {
                    val audio = pcm(name); var count = 0
                    for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                    if (count == 1) matches++
                }
                for (name in listOf("negative", "negative-robot", "negative-ruby", "negative-sense", "negative-message", "negative-six")) {
                    decoder.reset(); val audio = pcm(name)
                    for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) negatives++
                }
                println("VSENSE_KWS_PRECISION type=$precision exactTrials=$matches/20 negativeEvents=$negatives")
            } finally { decoder.release(); kws.release() }
        }
    }
    @Test fun modelOnlyUtteranceBoundaryProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        val decoder = WakeDecoder(kws, tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace('\n', '/'))
        var matches = 0
        try {
            for (name in listOf("v-sense", "rubix")) repeat(10) {
                decoder.reset()
                val audio = pcm(name); var count = 0
                for (start in audio.indices step 1600) if (decoder.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                if (count == 1) matches++
            }
            println("VSENSE_KWS_BOUNDARY exactTrials=$matches/20")
        } finally { decoder.release(); kws.release() }
    }

    @Test fun modelOnlySegmentationProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        try {
            for (profile in listOf("all-current", "all-conservative", "short-current")) {
                val csv = if (profile == "short-current") "v-sense, rubix" else "hey v-sense, v-sense, hey rubix, rubix"
                var words = tokenizer.keywords(csv)
                if (profile == "all-conservative") words = words.replace(":2.0 #0.20", ":1.5 #0.25")
                words = words.replace('\n', '/')
                val raw = WakeDecoder(kws, words)
                val segmented = WakeUtteranceDetector(ctx.assets, kws, words)
                try {
                    for (name in listOf("v-sense", "vee-sense", "rubix", "rubiks", "robix", "negative", "negative-robot", "negative-ruby", "negative-sense", "negative-message", "negative-six")) {
                        raw.reset(); segmented.reset()
                        var r = 0; var s = 0
                        val before = segmented.completedUtterances
                        val audio = pcm(name)
                        for (start in audio.indices step 1600) {
                            val part = audio.copyOfRange(start, minOf(start + 1600, audio.size))
                            if (raw.accept(part)) r++
                            if (segmented.accept(part)) s++
                        }
                        println("VSENSE_KWS_SEGMENT profile=$profile fixture=$name raw=$r segmented=$s segments=${segmented.completedUtterances - before}")
                    }
                } finally { raw.release(); segmented.release() }
            }
        } finally { kws.release() }
    }

    @Test fun modelOnlySegmentRepeatProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        val detector = WakeUtteranceDetector(ctx.assets, kws, tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace('\n', '/'))
        try {
            for (name in listOf("v-sense", "rubix", "robix")) repeat(10) { trial ->
                val before = detector.completedUtterances
                val audio = pcm(name); var count = 0
                for (start in audio.indices step 1600) if (detector.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) count++
                println("VSENSE_KWS_SEGMENT_REPEAT fixture=$name trial=${trial + 1} hits=$count segments=${detector.completedUtterances - before}")
            }
        } finally { detector.release(); kws.release() }
    }

    @Test fun modelOnlySegmentThresholdProbe() {
        val tokenizer = WakeTokenizer.fromLines(ctx.assets.open("wake/vocab.tsv").bufferedReader().use { it.readLines() })
        val kws = KeywordSpotter(ctx.assets, WakeListener.config())
        try {
            for (threshold in listOf("0.50", "0.65", "0.80")) {
                val words = tokenizer.keywords("hey v-sense, v-sense, hey rubix, rubix").replace("#0.20", "#$threshold").replace('\n', '/')
                val detector = WakeUtteranceDetector(ctx.assets, kws, words)
                var positives = 0; var negatives = 0
                try {
                    repeat(130) { detector.accept(FloatArray(1600)) }
                    for (name in listOf("v-sense", "rubix", "robix")) repeat(10) {
                        var hits = 0; val audio = pcm(name)
                        for (start in audio.indices step 1600) if (detector.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) hits++
                        if (hits == 1) positives++
                    }
                    for (name in listOf("negative", "negative-robot", "negative-ruby", "negative-sense", "negative-message", "negative-six")) repeat(5) {
                        val audio = pcm(name)
                        for (start in audio.indices step 1600) if (detector.accept(audio.copyOfRange(start, minOf(start + 1600, audio.size)))) negatives++
                    }
                    println("VSENSE_KWS_THRESHOLD threshold=$threshold exactPositives=$positives/30 negativeEvents=$negatives/30")
                } finally { detector.release() }
            }
        } finally { kws.release() }
    }
}
