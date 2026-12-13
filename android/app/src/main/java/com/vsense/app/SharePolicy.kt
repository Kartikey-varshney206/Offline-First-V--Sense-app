package com.vsense.app

/** Apply at send time, every retry, receiver ingestion and display. No location leakage in message metadata. */
object SharePolicy {
    fun permits(link: Link, kind: String): Boolean = link.active && when (kind) {
        "LOCATION", "AUTO_LOCATION" -> link.canLocation
        "ACTIVITY" -> link.canActivity
        else -> link.canMessages
    }
    fun sanitize(alert: Alert, link: Link): Alert? {
        if (alert.blindId != link.blindId || !permits(link, alert.kind)) return null
        return alert.copy(
            lat = if (link.canLocation) alert.lat else null,
            lng = if (link.canLocation) alert.lng else null,
            locTime = if (link.canLocation) alert.locTime else null,
            frameB64 = if (link.canFrame && alert.kind == "SOS") alert.frameB64 else null,
            frameTime = if (link.canFrame && alert.kind == "SOS") alert.frameTime else null,
        )
    }
}
