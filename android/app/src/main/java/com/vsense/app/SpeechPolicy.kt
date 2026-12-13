package com.vsense.app

/** Native Android speech codes, never HTTP status codes. Kept Android-free for regression tests. */
enum class SpeechFailureKind { SILENCE, PERMISSION, CONFIGURATION, TRANSIENT }
data class SpeechFailure(val kind: SpeechFailureKind, val message: String, val code: Int? = null)
data class WakeRecovery(val retry: Boolean, val failures: Int, val delayMs: Long)

object SpeechPolicy {
    fun native(code: Int): SpeechFailure = when (code) {
        6, 7 -> SpeechFailure(SpeechFailureKind.SILENCE, "Nothing heard. Try speaking when the microphone says Listening.", code)
        9 -> SpeechFailure(SpeechFailureKind.PERMISSION, "Microphone permission required. Allow it in Android app permissions.", code)
        12 -> SpeechFailure(SpeechFailureKind.CONFIGURATION, "Phone speech does not support this language. Select/install a supported speech language in Android settings.", code)
        13 -> SpeechFailure(SpeechFailureKind.CONFIGURATION, "The phone speech language pack is not ready. Install it in Android speech settings, then retry.", code)
        1, 2 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech connection failed (code $code). Check the selected speech service; no cloud AI key is involved.", code)
        3 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone microphone could not record (code 3). Close other microphone apps and retry.", code)
        4 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech service error (code 4, not HTTP 404). Retry or check Android speech settings.", code)
        8 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech service busy (code 8). Close other microphone apps and retry.", code)
        10 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech service rate limit (code 10). Wait, then retry.", code)
        11 -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech service disconnected (code 11). Retry or check Android speech settings.", code)
        else -> SpeechFailure(SpeechFailureKind.TRANSIENT, "Phone speech error $code. Retry or check Android speech settings.", code)
    }

    fun recovery(failure: SpeechFailure, consecutive: Int): WakeRecovery = when (failure.kind) {
        SpeechFailureKind.SILENCE -> WakeRecovery(true, 0, 700)
        SpeechFailureKind.PERMISSION, SpeechFailureKind.CONFIGURATION -> WakeRecovery(false, consecutive, 0)
        SpeechFailureKind.TRANSIENT -> {
            val count = (consecutive + 1).coerceAtMost(4)
            WakeRecovery(count < 4, count, if (failure.code == 10) 15000 else (1500L * count).coerceAtMost(4500))
        }
    }
}
