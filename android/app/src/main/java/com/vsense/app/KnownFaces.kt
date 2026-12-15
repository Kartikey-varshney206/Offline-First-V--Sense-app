package com.vsense.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

internal object KnownFaces {
    private const val SIZE = 112
    private const val DIMENSIONS = 128
    private const val MAX_PEOPLE = 20
    private const val MAX_SAMPLES = 5
    const val MIN_SAMPLES = 2

    data class Entry(val name: String, val samples: List<FloatArray>)
    class CaptureProblem(message: String) : Exception(message)

    private val detector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .build())
    }
    private val inferenceLock = Any()
    private var recognizer: Interpreter? = null

    @Synchronized fun entries(profile: String): List<Entry> {
        val data = JSONArray(Store.faceProfiles(profile))
        return List(data.length()) { index ->
            val person = data.getJSONObject(index)
            val vectors = person.getJSONArray("samples")
            Entry(person.getString("name"), List(vectors.length()) { sample ->
                val vector = vectors.getJSONArray(sample)
                FloatArray(vector.length()) { vector.getDouble(it).toFloat() }
            })
        }
    }

    @Synchronized fun add(profile: String, name: String, samples: List<FloatArray>) {
        require(name.trim().length in 1..50 && samples.size >= MIN_SAMPLES)
        val people = entries(profile).toMutableList()
        val existing = people.indexOfFirst { it.name.equals(name.trim(), ignoreCase = true) }
        if (existing >= 0) {
            val person = people[existing]
            require(samples.all { fresh -> person.samples.count { similarity(fresh, it) >= 0.50f } >= MIN_SAMPLES }) {
                "The new samples do not match the saved person. No changes were saved."
            }
            people[existing] = person.copy(samples = (person.samples + samples).takeLast(MAX_SAMPLES))
        } else {
            require(people.size < MAX_PEOPLE) { "Remove a saved person before adding another." }
            people += Entry(name.trim(), samples.takeLast(MAX_SAMPLES))
        }
        save(profile, people)
    }

    @Synchronized fun remove(profile: String, name: String) {
        save(profile, entries(profile).filterNot { it.name == name })
    }

    private fun save(profile: String, people: List<Entry>) {
        val data = JSONArray(people.map { person ->
            JSONObject().put("name", person.name).put("samples", JSONArray(person.samples.map { sample ->
                JSONArray(sample.map(Float::toDouble))
            }))
        })
        check(Store.saveFaceProfiles(profile, data.toString())) { "Could not save the face profiles." }
    }

    // Require two supporting samples and a clear lead over the next enrolled person.
    fun match(query: FloatArray, people: List<Entry>): String? {
        val ranked = people.mapNotNull { person ->
            val supporting = person.samples.map { similarity(query, it) }.sortedDescending()
            supporting.getOrNull(1)?.let { person.name to it }
        }.sortedByDescending { it.second }
        val best = ranked.firstOrNull() ?: return null
        val runnerUp = ranked.getOrNull(1)
        return best.first.takeIf { best.second >= 0.50f && (runnerUp == null || best.second - runnerUp.second >= 0.10f) }
    }

    fun similarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != DIMENSIONS || b.size != DIMENSIONS) return -1f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(-1f, 1f)
    }

    fun embedding(context: Context, frame: FrameKeeper.Frame): FloatArray {
        if (frame.tooDark) throw CaptureProblem("The image is too dark. Try brighter lighting.")
        val image = BitmapFactory.decodeByteArray(frame.sceneJpeg, 0, frame.sceneJpeg.size)
            ?: throw CaptureProblem("The camera image could not be read.")
        val detection = detector.process(InputImage.fromBitmap(image, 0))
        try {
            val faces = Tasks.await(detection, 8, TimeUnit.SECONDS)
            if (faces.size != 1) throw CaptureProblem(if (faces.isEmpty()) "I couldn't find a face."
                else "I see more than one face. Aim at one person.")
            val face = faces.single()
            if (face.boundingBox.width() < 90 || face.boundingBox.height() < 90 || abs(face.headEulerAngleY) > 25 ||
                abs(face.headEulerAngleX) > 25) throw CaptureProblem("Ask the person to face the camera and move closer.")
            val aligned = align(image, face)
            try {
                return synchronized(inferenceLock) { infer(context.applicationContext, aligned) }
            } finally {
                aligned.recycle()
            }
        } finally {
            if (detection.isComplete) image.recycle() else detection.addOnCompleteListener { image.recycle() }
        }
    }

    private fun align(image: Bitmap, face: Face): Bitmap {
        fun point(id: Int) = face.getLandmark(id)?.position
            ?: throw CaptureProblem("I couldn't see the person's eyes, nose and mouth clearly.")
        val eyes = listOf(point(FaceLandmark.LEFT_EYE), point(FaceLandmark.RIGHT_EYE)).sortedBy { it.x }
        val mouth = listOf(point(FaceLandmark.MOUTH_LEFT), point(FaceLandmark.MOUTH_RIGHT)).sortedBy { it.x }
        val source = eyes + point(FaceLandmark.NOSE_BASE) + mouth
        // The upstream 112 px MobileFaceNet alignment template, in image order.
        val target = listOf(PointF(38.2946f, 51.6963f), PointF(73.5318f, 51.5014f), PointF(56.0252f, 71.7366f),
            PointF(41.5493f, 92.3655f), PointF(70.7299f, 92.2041f))
        val sx = source.map { it.x }.average().toFloat()
        val sy = source.map { it.y }.average().toFloat()
        val tx = target.map { it.x }.average().toFloat()
        val ty = target.map { it.y }.average().toFloat()
        var length = 0f
        var dot = 0f
        var cross = 0f
        for (i in source.indices) {
            val x = source[i].x - sx
            val y = source[i].y - sy
            val u = target[i].x - tx
            val v = target[i].y - ty
            length += x * x + y * y
            dot += x * u + y * v
            cross += x * v - y * u
        }
        if (length < 1f) throw CaptureProblem("I couldn't align the face. Try another view.")
        val a = dot / length
        val b = cross / length
        val matrix = Matrix().apply { setValues(floatArrayOf(a, -b, tx - a * sx + b * sy,
            b, a, ty - b * sx - a * sy, 0f, 0f, 1f)) }
        return Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(image, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }

    private fun infer(context: Context, crop: Bitmap): FloatArray {
        val model = recognizer ?: context.assets.open("faces/mobilefacenet.tflite").use { file ->
            val bytes = file.readBytes()
            val modelBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            modelBuffer.put(bytes).rewind()
            Interpreter(modelBuffer, Interpreter.Options().setNumThreads(2)).also { candidate ->
                val expected = intArrayOf(1, 3, SIZE, SIZE)
                if (candidate.inputTensorCount != 2 || (0..1).any {
                    !candidate.getInputTensor(it).shape().contentEquals(expected) || candidate.getInputTensor(it).dataType() != DataType.FLOAT32
                } || !candidate.getOutputTensor(0).shape().contentEquals(intArrayOf(2, DIMENSIONS))) {
                    candidate.close()
                    error("Unexpected MobileFaceNet tensor shape")
                }
                recognizer = candidate
            }
        }
        val pixels = IntArray(SIZE * SIZE)
        crop.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        val rgb = ByteBuffer.allocateDirect(3 * pixels.size * 4).order(ByteOrder.nativeOrder())
        for (shift in intArrayOf(16, 8, 0)) {
            for (pixel in pixels) rgb.putFloat((pixel ushr shift and 255) / 255f)
        }
        rgb.rewind()
        val output = Array(2) { FloatArray(DIMENSIONS) }
        model.runForMultipleInputsOutputs(arrayOf(rgb, rgb.duplicate().order(ByteOrder.nativeOrder())), mutableMapOf<Int, Any>(0 to output))
        val embedding = output[0]
        val norm = sqrt(embedding.sumOf { (it * it).toDouble() }).toFloat()
        check(norm.isFinite() && norm > 1e-5f) { "MobileFaceNet returned an invalid embedding." }
        return FloatArray(DIMENSIONS) { embedding[it] / norm }
    }
}

internal class KnownFaceAnnouncements {
    private var candidate: String? = null
    private var consecutive = 0
    private var absent = 0
    private var announced: String? = null

    fun observe(name: String?, canSpeak: Boolean): String? {
        if (name == null) {
            candidate = null
            consecutive = 0
            if (++absent >= 3) announced = null
            return null
        }
        absent = 0
        if (candidate != name) {
            candidate = name
            consecutive = 0
        }
        if (consecutive < 2) consecutive++
        if (!canSpeak || consecutive < 2 || announced == name) return null
        announced = name
        return name
    }
}
