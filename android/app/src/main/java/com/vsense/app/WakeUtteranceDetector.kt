package com.vsense.app

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Continuous microphone input, speech-bounded KWS. Silero preserves onset pre-roll and
 * ends speech after 300 ms of silence. Every segment gets a fresh native KWS stream;
 * feeding the previous segment's trailing silence into the next stream lost repeats.
 * PCM stays only in bounded native/RAM buffers; only boolean wake events leave here.
 * Single-worker owner, just like WakeDecoder. No ASR, network calls or stored audio.
 */
class WakeUtteranceDetector(assets: AssetManager, spotter: KeywordSpotter, keywords: String) {
    private val vad = Vad(assets, VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = "wake/silero_vad.onnx", threshold = 0.5f,
            minSilenceDuration = 0.30f, minSpeechDuration = 0.15f,
            windowSize = 512, maxSpeechDuration = 5f
        ), sampleRate = WakeListener.RATE, numThreads = 1, provider = "cpu", debug = false
    ))
    private val decoder = WakeDecoder(spotter, keywords)
    private val tail = FloatArray(20000) // Flush acoustic look-ahead, not a real-time delay.
    private val audio = WakePcmBuffer()
    var completedUtterances = 0; private set

    fun accept(samples: FloatArray): Boolean {
        audio.append(samples)
        var matched = false
        // Small windows avoid combining separate boundaries in one native VAD update.
        for (start in samples.indices step 512) {
            vad.acceptWaveform(samples.copyOfRange(start, minOf(start + 512, samples.size)))
            while (!vad.empty()) {
                val segment = vad.front()
                // Native VAD's short onset margin clipped useful acoustic context for
                // V-Sense on repeated trials. Keep another 500 ms of actual source PCM.
                val speech = audio.copy(maxOf(audio.oldest, segment.start - 8000), segment.start + segment.samples.size)
                vad.pop()
                completedUtterances++
                // Reject an unusually long unsegmented buffer rather than retaining it
                // or decoding unbounded speech. Native maxSpeechDuration normally splits it.
                if (speech != null && speech.size <= WakeListener.RATE * 10) {
                    // One acoustic alignment only. Experimental shifted retries improved
                    // synthetic recall but falsely accepted "We sense..."; not shipped.
                    if (matchesSpeech(speech)) matched = true
                }
            }
        }
        return matched
    }

    private fun matchesSpeech(speech: FloatArray): Boolean {
        decoder.reset()
        for (offset in speech.indices step 1600) {
            if (decoder.accept(speech.copyOfRange(offset, minOf(offset + 1600, speech.size)))) return true
        }
        return decoder.accept(tail)
    }

    /** Discard our own acknowledgement/object speech, including pending VAD samples. */
    fun reset() { vad.reset(); decoder.reset(); audio.reset() }
    fun release() { decoder.release(); vad.release(); audio.reset() }
}
