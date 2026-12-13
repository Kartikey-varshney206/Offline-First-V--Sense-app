package com.vsense.app

import java.util.Locale

data class SpeedSample(val timeMs: Long, val speedMps: Float)
data class ActivityStats(val observedSeconds: Long, val movingSeconds: Long, val distanceM: Double, val averageMps: Double, val count: Int) {
    fun summary(): String = if (observedSeconds == 0L) "No continuous usable GPS-speed coverage in the last hour. Activity is unknown."
    else String.format(Locale.US, "Last hour: GPS covered %d min; moving %d min; estimated distance %.0f m; average observed speed %.1f km/h. Unobserved time is unknown, not inactivity.", observedSeconds / 60, movingSeconds / 60, distanceM, averageMps * 3.6)
}
object ActivityMath {
    fun summarize(samples: List<SpeedSample>, now: Long): ActivityStats {
        val valid = samples.filter { it.timeMs in (now - 3600000)..now && it.speedMps.isFinite() && it.speedMps in 0f..8f }.sortedBy { it.timeMs }.distinctBy { it.timeMs }
        var seconds = 0.0; var moving = 0.0; var distance = 0.0
        for ((a, b) in valid.zipWithNext()) {
            val gap = (b.timeMs - a.timeMs) / 1000.0
            if (gap <= 0 || gap > 45) continue // A gap is missing data, never zero speed.
            val speed = (a.speedMps + b.speedMps) / 2.0
            seconds += gap; if (speed >= 0.5) moving += gap; distance += speed * gap
        }
        return ActivityStats(seconds.toLong(), moving.toLong(), distance, if (seconds > 0) distance / seconds else 0.0, valid.size)
    }
}
