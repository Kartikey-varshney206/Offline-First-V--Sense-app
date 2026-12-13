package com.vsense.app

/** Real Android STT in production; diagnostics replace it with a no-audio fake. */
interface CommandSpeech {
    val listening: Boolean
    val engineLabel: String
    val lastFailure: SpeechFailure?
    fun listen(onPartial: (String) -> Unit = {}, onResult: (String) -> Unit,
               onFail: (String) -> Unit, onReady: () -> Unit = {}, onSpeechStart: () -> Unit = {})
    fun stop()
}
