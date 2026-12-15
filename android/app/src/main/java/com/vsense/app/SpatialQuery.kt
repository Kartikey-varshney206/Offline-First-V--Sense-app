package com.vsense.app

/** Answers from a fresh camera result first, then from the most recent matching sighting. */
internal object SpatialQuery {
    const val TTL_MS = 10 * 60 * 1_000L
    private const val LIVE_MS = 1_800L

    data class Sighting(val label: String, val zone: String, val time: Long, val largeInView: Boolean = false)
    data class Frame(val time: Long, val sightings: List<Sighting>)

    fun zone(x: Float): String = when {
        x < 0.4f -> "left"
        x > 0.6f -> "right"
        else -> "ahead"
    }

    fun answer(query: String, frame: Frame?, history: List<Sighting>, now: Long): String {
        val name = query.trim().lowercase().trimEnd('?', '.', '!')
        if (name.isBlank()) return "Which object are you looking for?"
        val target = when (name) {
            "laptop computer", "notebook computer" -> "laptop"
            "phone", "mobile phone", "smartphone" -> "cell phone"
            else -> name
        }
        fun matches(sighting: Sighting) = target == sighting.label || target == "${sighting.label}s"

        val visible = frame?.takeIf { now - it.time in 0..LIVE_MS }?.sightings.orEmpty().filter(::matches)
        if (visible.size == 1) {
            val item = visible.single()
            return "I can see the ${item.label} ${direction(item.zone)}."
        }
        if (visible.size > 1) {
            val positions = visible.map { direction(it.zone) }.distinct().joinToString(" and ")
            return "I can see ${visible.size} matches $positions."
        }

        val last = history.filter { matches(it) && now - it.time in 0..TTL_MS }.maxByOrNull { it.time }
            ?: return "I haven’t seen the $name in the last ten minutes."
        val then = when (last.zone) {
            "left" -> "on the left side of the camera view"
            "right" -> "on the right side of the camera view"
            else -> "in the center of the camera view"
        }
        val size = if (last.largeInView) " It filled a large part of the view." else ""
        return "I last saw the ${last.label} ${age(now - last.time)}, $then.$size"
    }

    private fun direction(zone: String): String = when (zone) {
        "left" -> "to your left"
        "right" -> "to your right"
        else -> "straight ahead"
    }

    private fun age(elapsed: Long): String {
        val seconds = elapsed / 1_000
        val minutes = seconds / 60
        return when {
            elapsed < 2_000 -> "just now"
            minutes == 0L -> "$seconds seconds ago"
            minutes == 1L -> "one minute ago"
            else -> "$minutes minutes ago"
        }
    }
}
