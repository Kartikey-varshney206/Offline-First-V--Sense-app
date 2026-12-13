package com.vsense.app

/** A keyword only opens a short command window. It never becomes a guardian/SOS action. */
object WakeFlow {
    const val ACKNOWLEDGEMENT = "Yes, I'm listening."
    const val COMMAND_WINDOW_MS = 12000L
    const val COMMAND_IDLE_MS = 3500L
    const val ACK_WAIT_MS = 6000L
    const val REARM_MS = 180L
    const val TEST_WINDOW_MS = 60000L
    fun commandWindow(now: Long, until: Long, pending: Boolean, emergencyCancel: Boolean): Boolean =
        emergencyCancel || (now < until && (pending || until > 0))
    fun recognitionLimit(now: Long, until: Long): Long =
        if (until > 0) (until - now).coerceIn(1L, COMMAND_WINDOW_MS) else COMMAND_WINDOW_MS
    fun idleExpired(readyAt: Long, now: Long, speechStarted: Boolean): Boolean =
        readyAt > 0 && !speechStarted && now - readyAt >= COMMAND_IDLE_MS
}
