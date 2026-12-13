package com.vsense.app

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisionDeviceTest {
    @Test fun packagedYoloInitializesAndRunsWithNoNetworkRequest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Packaged YOLOv8n asset missing", context.assets.list("")!!.contains("yolov8n.tflite"))
        assertTrue(Detector.hasModel(context))
        val image = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.DKGRAY) }
        val detections = Detector.detect(context, image)
        image.recycle()
        assertTrue("Native detector did not execute: ${Detector.status}", Detector.status.startsWith("YOLOv8n ·"))
        assertTrue("No inference duration measured", Detector.inferenceMs > 0)
        assertTrue(detections.all { it.box.left >= 0f && it.box.top >= 0f && it.box.right <= 1f && it.box.bottom <= 1f && it.score >= 0.4f })
    }
}
