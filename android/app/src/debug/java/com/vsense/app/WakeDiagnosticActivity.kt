package com.vsense.app

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Debug-only, non-exported foreground host. No account, camera, sharing, or microphone action. */
class WakeDiagnosticActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = "V-Sense microphone diagnostic\nNo commands or guardian messages run here."
            textSize = 22f
            setPadding(32, 64, 32, 32)
        })
    }
}
