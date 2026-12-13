package com.vsense.app

import org.junit.Assert.*
import org.junit.Test

class SpeechPolicyTest {
    @Test fun repeatedSilenceNeverBecomesAnErrorStorm() {
        var count = 0
        repeat(30) {
            val recovery = SpeechPolicy.recovery(SpeechPolicy.native(if (it % 2 == 0) 6 else 7), count)
            assertTrue(recovery.retry)
            assertEquals(0, recovery.failures)
            assertEquals(700L, recovery.delayMs)
            count = recovery.failures
        }
    }
    @Test fun silenceResetsRealFailureCounter() {
        assertEquals(0, SpeechPolicy.recovery(SpeechPolicy.native(6), 3).failures)
    }
    @Test fun permissionsAndLanguagePacksStopWithoutRetry() {
        for (code in listOf(9, 12, 13)) assertFalse(SpeechPolicy.recovery(SpeechPolicy.native(code), 0).retry)
    }
    @Test fun unavailableServiceIsActionableNotAnEndlessLoop() {
        val f = SpeechFailure(SpeechFailureKind.CONFIGURATION, "No speech service installed")
        assertFalse(SpeechPolicy.recovery(f, 0).retry)
    }
    @Test fun busyAndDisconnectErrorsHaveBoundedRecovery() {
        for (code in listOf(8, 11, 4, 3, 5)) {
            var count = 0
            repeat(4) { i ->
                val r = SpeechPolicy.recovery(SpeechPolicy.native(code), count)
                assertEquals(i < 3, r.retry)
                count = r.failures
            }
            assertEquals(4, count)
        }
    }
    @Test fun speechFourIsNotReportedAsHttp404() {
        val f = SpeechPolicy.native(4)
        assertEquals(SpeechFailureKind.TRANSIENT, f.kind)
        assertTrue(f.message.contains("code 4, not HTTP 404"))
    }
    @Test fun rateLimitUsesLongerDelay() {
        assertEquals(15000L, SpeechPolicy.recovery(SpeechPolicy.native(10), 0).delayMs)
    }
    @Test fun unknownErrorsAreExplicitAndBounded() {
        assertTrue(SpeechPolicy.native(404).message.contains("speech error 404"))
        assertFalse(SpeechPolicy.recovery(SpeechPolicy.native(404), 3).retry)
    }
}
