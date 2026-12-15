package com.vsense.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class GroqSceneDeviceTest {
    @Test fun provisionAndDescribeSyntheticImage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("groq_scene_check") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val input = File(context.cacheDir, "groq-scene-provision")
        val key = try { input.readText().trim() } finally { input.delete() }
        assertTrue("The Groq credential was missing or invalid.", key.startsWith("gsk_") && key.none(Char::isWhitespace))
        val profile = "synthetic-groq-test"
        instrumentation.runOnMainSync {
            Store.init(context)
            assertTrue("The device could not encrypt the Groq credential.", Store.savePhoneGroqKey(key))
            Store.currentUser = checkNotNull(Store.userById("aarav")).copy(id = profile)
            Store.offlineOnly = false
            Store.forceInternetOff = false
        }
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val image = try {
            bitmap.eraseColor(Color.BLUE)
            ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
        val prompt = "What single color is the image? Reply in one word."
        val answer = AiClient.askDirect(context, profile, "scene_description", prompt, image)
        assertEquals("Groq", answer?.provider)
        assertTrue(answer?.result?.text ?: "Groq did not respond.", answer?.result?.ok == true)
        assertTrue("Groq did not identify the synthetic image.", answer?.result?.text?.contains("blue", ignoreCase = true) == true)
        instrumentation.runOnMainSync { Store.offlineOnly = true }
        assertNull(AiClient.askDirect(context, profile, "scene_description", prompt, image))
    }
}
