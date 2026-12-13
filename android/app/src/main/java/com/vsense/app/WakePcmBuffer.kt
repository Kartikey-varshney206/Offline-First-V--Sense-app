package com.vsense.app

/** Bounded RAM-only audio pre-roll. Never persisted, logged or sent to another component. */
internal class WakePcmBuffer(private val capacity: Int = 16000 * 12) {
    init { require(capacity > 0) }
    private val data = FloatArray(capacity)
    var total = 0L; private set
    val oldest get() = maxOf(0L, total - capacity)
    fun append(samples: FloatArray) {
        for (sample in samples) { data[(total % capacity).toInt()] = sample; total++ }
    }
    fun copy(from: Long, until: Long): FloatArray? {
        if (from < oldest || until > total || until < from || until - from > capacity) return null
        return FloatArray((until - from).toInt()) { data[((from + it) % capacity).toInt()] }
    }
    fun reset() { data.fill(0f); total = 0L }
}
