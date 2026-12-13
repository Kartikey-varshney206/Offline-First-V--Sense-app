package com.vsense.app

import com.k2fsa.sherpa.onnx.KeywordSpotter

/** Single-worker owner. A fresh stream also clears the feature buffer and frame cursor. */
class WakeDecoder(private val spotter: KeywordSpotter, private val keywords: String) {
    private var stream = spotter.createStream(keywords)
    fun accept(samples: FloatArray): Boolean {
        stream.acceptWaveform(samples, WakeListener.RATE)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword.isNotBlank()) {
                reset()
                return true
            }
        }
        return false
    }
    fun reset() {
        val fresh = spotter.createStream(keywords)
        stream.release()
        stream = fresh
    }
    fun release() = stream.release()
}
