package com.vsense.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialQueryTest {
    private val parser = IntentParser("hey rubix")
    private val centered = SpatialQuery.Sighting("laptop", SpatialQuery.zone(0.5f), 0, largeInView = true)

    @Test fun turningRightUsesLaptopPositionFromLatestCameraFrame() {
        val intent = parser.parse("Hey Rubix, where is my laptop?") as WhereIntent
        assertEquals(intent, parser.parse("Where’s my laptop?"))
        val now = 3_000L
        val shifted = centered.copy(zone = SpatialQuery.zone(0.29f), time = now)
        assertEquals("I can see the laptop straight ahead.",
            SpatialQuery.answer(intent.obj, SpatialQuery.Frame(0, listOf(centered)), listOf(centered), 0))
        assertEquals("I can see the laptop to your left.",
            SpatialQuery.answer(intent.obj, SpatialQuery.Frame(now, listOf(shifted)), listOf(centered, shifted), now))
    }

    @Test fun missingObjectUsesPastTenseAndOriginalCameraPosition() {
        val now = 5 * 60 * 1_000L
        assertEquals("I last saw the laptop 5 minutes ago, in the center of the camera view. It filled a large part of the view.",
            SpatialQuery.answer("laptop", SpatialQuery.Frame(now, emptyList()), listOf(centered), now))
    }

    @Test fun lostObjectImmediatelyStopsBeingReportedAsVisible() {
        val history = listOf(centered.copy(time = 1_000L))
        val answer = SpatialQuery.answer("laptop", SpatialQuery.Frame(1_200L, emptyList()), history, 1_300L)
        assertTrue(answer.startsWith("I last saw the laptop just now"))
    }

    @Test fun oldFrameAndExpiredOrUnrelatedSightingsAreIgnored() {
        val laptopFrame = SpatialQuery.Frame(0, listOf(centered))
        val history = listOf(centered, centered.copy(label = "laptop bag", time = SpatialQuery.TTL_MS))
        val answer = SpatialQuery.answer("laptop", laptopFrame, history, SpatialQuery.TTL_MS + 1)
        assertFalse(answer.contains("I can see"))
        assertTrue(answer.contains("last ten minutes"))
    }

    @Test fun distinctObjectsInTheSameFrameAreReportedTogether() {
        val current = SpatialQuery.Frame(10, listOf(centered.copy(zone = "left"), centered.copy(zone = "right")))
        assertEquals("I can see 2 matches to your left and to your right.",
            SpatialQuery.answer("laptops", current, emptyList(), 10))
    }
}
