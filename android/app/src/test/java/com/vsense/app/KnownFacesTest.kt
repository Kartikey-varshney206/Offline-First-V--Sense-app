package com.vsense.app

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnownFacesTest {
    private val query = sample(1f)

    private fun sample(similarity: Float) = FloatArray(128).also {
        it[0] = similarity
        it[1] = sqrt(1f - similarity * similarity)
    }

    private fun person(name: String, vararg similarities: Float) =
        KnownFaces.Entry(name, similarities.map(::sample))

    @Test fun twoStrongSamplesCanIdentifyAnEnrolledPerson() {
        assertEquals("Alex", KnownFaces.match(query, listOf(person("Alex", .9f, .85f), person("Sam", .6f, .5f))))
    }

    @Test fun oneStrongSampleDoesNotOverrideAWeakSecondSample() {
        assertNull(KnownFaces.match(query, listOf(person("Alex", .95f, .2f))))
        assertNull(KnownFaces.match(query, listOf(person("Alex", .95f))))
    }

    @Test fun closeCandidatesAreReportedAsUnknown() {
        assertNull(KnownFaces.match(query, listOf(person("Alex", .9f, .83f), person("Sam", .9f, .79f))))
    }

    @Test fun automaticAnnouncementWaitsForConfirmationAndDoesNotRepeatUntilThePersonLeaves() {
        val tracker = KnownFaceAnnouncements()
        assertNull(tracker.observe("Kartikey", true))
        assertNull(tracker.observe("Kartikey", false))
        assertEquals("Kartikey", tracker.observe("Kartikey", true))
        assertNull(tracker.observe("Kartikey", true))
        assertNull(tracker.observe(null, true))
        assertNull(tracker.observe("Kartikey", true))
        assertNull(tracker.observe("Kartikey", true))
        repeat(3) { assertNull(tracker.observe(null, true)) }
        assertNull(tracker.observe("Kartikey", true))
        assertEquals("Kartikey", tracker.observe("Kartikey", true))
    }

    @Test fun automaticAnnouncementIgnoresAOneFrameIdentitySwitch() {
        val tracker = KnownFaceAnnouncements()
        assertNull(tracker.observe("Alex", true))
        assertEquals("Alex", tracker.observe("Alex", true))
        assertNull(tracker.observe("Sam", true))
        assertNull(tracker.observe("Alex", true))
        assertNull(tracker.observe("Sam", true))
        assertEquals("Sam", tracker.observe("Sam", true))
    }
}
