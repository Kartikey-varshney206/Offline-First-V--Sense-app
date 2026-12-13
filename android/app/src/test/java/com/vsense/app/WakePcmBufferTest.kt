package com.vsense.app

import org.junit.Assert.*
import org.junit.Test

class WakePcmBufferTest {
    @Test fun preRollKeepsOrderAcrossChunkBoundaries() {
        val b = WakePcmBuffer(8)
        b.append(floatArrayOf(1f, 2f, 3f)); b.append(floatArrayOf(4f, 5f))
        assertArrayEquals(floatArrayOf(2f, 3f, 4f), b.copy(1, 4)!!, 0f)
        assertEquals(5L, b.total)
    }
    @Test fun ringEvictsOnlyOldSamplesAndKeepsAbsolutePositions() {
        val b = WakePcmBuffer(4)
        b.append(FloatArray(10) { it.toFloat() })
        assertEquals(6L, b.oldest)
        assertNull(b.copy(5, 8))
        assertArrayEquals(floatArrayOf(6f, 7f, 8f, 9f), b.copy(6, 10)!!, 0f)
    }
    @Test fun resetDiscardsOwnSpeechAndRestartsSampleClock() {
        val b = WakePcmBuffer(4)
        b.append(floatArrayOf(9f, 9f, 9f)); b.reset()
        assertEquals(0L, b.total); assertNull(b.copy(0, 1))
        b.append(floatArrayOf(1f))
        assertArrayEquals(floatArrayOf(1f), b.copy(0, 1)!!, 0f)
    }
    @Test fun invalidRangesCannotReadFutureOrNegativePositions() {
        val b = WakePcmBuffer(4)
        b.append(floatArrayOf(1f, 2f))
        assertNull(b.copy(-1, 1)); assertNull(b.copy(0, 3)); assertNull(b.copy(2, 1))
        assertEquals(0, b.copy(2, 2)!!.size)
    }
}
