package com.vsense.app

import org.junit.Assert.*
import org.junit.Test

class RevisionTest {
    private fun alert(kind: String = "MESSAGE") = Alert("1", "aarav", kind, "Hello", 1000, 12.9, 77.6, 900, "frame", 800, "QUEUED", "LOCAL")
    @Test fun removesLocationAndFrameWithoutPermission() {
        val a = SharePolicy.sanitize(alert(), Link("aarav", "priya", canLocation = false, canFrame = false))!!
        assertNull(a.lat); assertNull(a.lng); assertNull(a.locTime); assertNull(a.frameB64)
    }
    @Test fun revokedLinkNeverReceivesAnything() { assertNull(SharePolicy.sanitize(alert("SOS"), Link("aarav", "priya", active = false))) }
    @Test fun activityRequiresSeparatePermission() {
        assertNull(SharePolicy.sanitize(alert("ACTIVITY"), Link("aarav", "priya")))
        assertNotNull(SharePolicy.sanitize(alert("ACTIVITY"), Link("aarav", "priya", canActivity = true, canMessages = false)))
    }
    @Test fun locationDoesNotRequireMessageConsent() { assertNotNull(SharePolicy.sanitize(alert("AUTO_LOCATION"), Link("aarav", "priya", canMessages = false))) }
    @Test fun snapshotsOnlyOnSos() { assertNull(SharePolicy.sanitize(alert("ACTIVITY"), Link("aarav", "priya", canActivity = true))!!.frameB64) }
    @Test fun noSpoofedBlindIdentity() { assertNull(SharePolicy.sanitize(alert(), Link("meera", "priya"))) }
    @Test fun realMapsCoordinates() { assertTrue(MapsLinks.destination(12.9, 77.6).contains("destination=12.9000000,77.6000000")) }
    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidCoordinate() { MapsLinks.destination(Double.NaN, 20.0) }
    @Test fun gapsAreNotInactivity() {
        val stats = ActivityMath.summarize(listOf(SpeedSample(1000, 1f), SpeedSample(11000, 1f), SpeedSample(120000, 0f)), 120000)
        assertEquals(10L, stats.observedSeconds); assertEquals(10.0, stats.distanceM, 0.001)
    }
    @Test fun expiryAndNegativeSpeedIgnored() {
        val stats = ActivityMath.summarize(listOf(SpeedSample(0, 1f), SpeedSample(4_000_000, -1f)), 4_000_000)
        assertEquals(0L, stats.observedSeconds); assertEquals(0, stats.count)
    }
    @Test fun conciseOutputIsBounded() { assertTrue(PromptPolicy.concise((1..100).joinToString(" ") { "word" }, 35).split(' ').size <= 35) }
    @Test fun aliasesAndWakeBoundary() {
        val p = IntentParser("hey v-sense, v-sense, hey rubix, rubix")
        assertTrue(p.hasWakeOnly("Hey V Sense!"))
        assertNull(p.stripWake("rubixology describe", true))
        assertTrue(p.parse("Hey Rubix flip camera", true) is FlipCameraIntent)
        assertTrue(p.parse("Rubix stop sharing", true) is StopSharingIntent)
    }
    @Test fun providerNeedsApiPath() { assertEquals("https://api.example.com/v1", ProviderConfig.normalize("https://api.example.com/v1/")) }
    @Test(expected = IllegalArgumentException::class) fun rejectsWebsiteHomepage() { ProviderConfig.normalize("https://example.com") }
    @Test(expected = IllegalArgumentException::class) fun rejectsInsecureRemoteKeyTransport() { ProviderConfig.normalize("http://api.example.com/v1") }
    @Test fun localHubAllowed() { assertEquals("http://192.168.1.5:8080/v1", ProviderConfig.normalize("http://192.168.1.5:8080/v1")) }
    @Test(expected = IllegalArgumentException::class) fun rejectsPrivateLookingPublicHostname() { ProviderConfig.normalize("http://192.168.example.com/v1") }
    @Test(expected = IllegalArgumentException::class) fun rejectsPrivateLooking172Hostname() { ProviderConfig.normalize("http://172.16.example.com/v1") }
    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidPrivateIpv4() { ProviderConfig.normalize("http://10.999.0.1/v1") }
    @Test fun loopbackHubAllowed() { assertEquals("http://127.0.0.1:8080/v1", ProviderConfig.normalize("http://127.0.0.1:8080/v1")) }
}
