package com.vsense.app

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpatialMemoryDeviceTest {
    @Test fun cameraDetectionsAndLastSeenProduceSpokenDirections() {
        val parser = IntentParser("hey rubix")
        val query = parser.parse("Hey Rubix, where is my laptop?") as WhereIntent
        val centered = Det("laptop", 0.91f, RectF(0.20f, 0.20f, 0.80f, 0.80f))
        val left = centered.copy(box = RectF(0.05f, 0.20f, 0.50f, 0.80f))
        SpatialMemory.clear()
        try {
            SpatialMemory.update(listOf(centered), 1_000)
            assertEquals("I can see the laptop straight ahead.", SpatialMemory.where(query.obj, 1_100))

            SpatialMemory.update(listOf(left), 2_000)
            assertEquals("I can see the laptop to your left.", SpatialMemory.where(query.obj, 2_100))

            SpatialMemory.endView()
            assertEquals("I last saw the laptop just now, on the left side of the camera view. It filled a large part of the view.",
                SpatialMemory.where(query.obj, 2_200))

            val fiveMinutesLater = 2_000 + 5 * 60_000L
            SpatialMemory.update(emptyList(), fiveMinutesLater)
            assertEquals("I last saw the laptop 5 minutes ago, on the left side of the camera view. It filled a large part of the view.",
                SpatialMemory.where(query.obj, fiveMinutesLater))
        } finally {
            SpatialMemory.clear()
        }
    }
}
