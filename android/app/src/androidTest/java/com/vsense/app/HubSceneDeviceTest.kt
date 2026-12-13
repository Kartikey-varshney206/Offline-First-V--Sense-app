package com.vsense.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.app.Instrumentation
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HubSceneDeviceTest {
    @Test fun pairedHubAcceptsOneSyntheticSceneImage() {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("hub_endpoint").orEmpty()
        val fingerprint = args.getString("hub_fingerprint").orEmpty()
        val invitation = args.getString("hub_invitation").orEmpty()
        val expectedSource = args.getString("hub_scene_source") ?: "LOCAL_HUB"
        assumeTrue("Pass a fresh Hub invitation and endpoint for this explicit device test.",
            endpoint.isNotBlank() && fingerprint.isNotBlank() && invitation.isNotBlank())
        require(expectedSource == "LOCAL_HUB" || expectedSource == "CLOUD_VIA_HUB")
        val offlineOnly = expectedSource == "LOCAL_HUB"

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { Store.init(instrumentation.targetContext) }
        val previousTestIds = args.getString("hub_prior_test_devices").orEmpty().split(',')
        if (Store.hubConfig?.deviceId in previousTestIds) {
            assertTrue("Could not remove the previous synthetic pairing.", HubClient.disconnect())
        }
        assertTrue("Use an unpaired pilot installation.", Store.hubConfig == null)

        val fixture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            fixture.eraseColor(Color.BLACK)
            FrameKeeper.offer(fixture)
            assertTrue(checkNotNull(FrameKeeper.recent(10_000)).tooDark)
            fixture.eraseColor(Color.BLUE)
            FrameKeeper.offer(fixture)
            val frame = checkNotNull(FrameKeeper.recent(10_000))
            assertTrue(!frame.tooDark)

            val paired = HubClient.pair(endpoint, fingerprint, invitation, "Synthetic Android scene check")
            assertTrue(paired.detail, paired.ok)
            val capabilities = HubClient.capabilities()
            assertTrue(capabilities.detail, capabilities.snapshot?.capabilities.orEmpty().any {
                it.task == "scene_description" && it.source == expectedSource
            })

            if (args.getString("hub_speak") == "true") {
                speakAndReplay(instrumentation, offlineOnly, fixture)
            } else {
                val scene = HubClient.infer("scene_description", PromptPolicy.SCENE, frame.jpeg, offlineOnly)
                assertTrue(scene.detail, scene.ok)
                assertEquals(expectedSource, scene.source)
                assertTrue(scene.text.isNotBlank())
                if (offlineOnly) assertTrue(scene.text.contains("Detection-only"))
            }
        } finally {
            fixture.recycle()
            FrameKeeper.clear()
            assertTrue("Could not remove the synthetic pairing.", HubClient.disconnect())
        }
    }

    private fun speakAndReplay(instrumentation: Instrumentation, offlineOnly: Boolean, fixture: Bitmap) {
        val context = instrumentation.targetContext
        val previousUser = Store.currentUser
        val previousOfflineOnly = Store.offlineOnly
        instrumentation.runOnMainSync {
            Assistant.reset(context)
            Tts.init(context)
            Store.currentUser = User("scene_fixture", "Scene fixture", Role.BLIND, "")
            Store.offlineOnly = offlineOnly
        }
        try {
            assertTrue("An offline English TTS voice must be available.", waitFor(7_000) { Tts.available })
            FrameKeeper.offer(fixture)
            val before = Tts.completedCount
            instrumentation.runOnMainSync { Assistant.describe(context, PromptPolicy.SCENE) }
            assertTrue("The scene utterance did not finish.", waitFor(35_000) { Tts.completedCount > before })
            instrumentation.runOnMainSync {
                assertEquals("HUB", Assistant.mode)
                assertTrue("A scene answer must be replayable.", Assistant.canReplayScene)
                assertEquals(offlineOnly, Assistant.reply.contains("Detection-only"))
                Assistant.replayScene()
            }
            assertTrue("Replay did not finish a second utterance.", waitFor(25_000) { Tts.completedCount > before + 1 })
        } finally {
            instrumentation.runOnMainSync {
                Assistant.reset(context)
                Store.currentUser = previousUser
                Store.offlineOnly = previousOfflineOnly
            }
        }
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        return condition()
    }
}
