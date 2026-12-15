package com.vsense.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

data class Det(val label: String, val score: Float, val box: RectF) {
    val zone: String get() = if (box.centerX() < 1f / 3) "left" else if (box.centerX() > 2f / 3) "right" else "ahead"
    val elevation: String get() = if (box.centerY() < 1f / 3) "upper" else if (box.centerY() > 2f / 3) "lower" else "middle"
    /** Apparent size, NOT distance or collision risk. */
    val nearness: Float get() = (box.width() * box.height() * 3f).coerceIn(0f, 1f)
    val nearWord: String get() = when { nearness > 0.6f -> "large in view"; nearness > 0.2f -> "medium in view"; else -> "small in view" }
}

/** YOLOv8n COCO float32 TFLite. The existing EfficientDet file is intentionally not reused. */
object Detector {
    private const val URL_MODEL = "https://raw.githubusercontent.com/Kartikey-varshney206/Vsence/main/app/src/main/assets/yolov8n.tflite"
    private const val EXPECTED_SIZE = 12874911L
    private const val GIT_BLOB_SHA = "2af1309ece00d0e47c819db37b642da4c51da205"
    private var engine: Interpreter? = null
    private var input: ByteBuffer? = null
    private var output: ByteBuffer? = null
    private var pixels = IntArray(0)
    private var side = 640
    private var channelsFirst = true
    private var anchors = 8400
    @Volatile var status = "YOLOv8n not loaded"
    @Volatile var inferenceMs = 0L
    private val names = ("person|bicycle|car|motorcycle|airplane|bus|train|truck|boat|traffic light|fire hydrant|stop sign|parking meter|bench|bird|cat|dog|horse|sheep|cow|elephant|bear|zebra|giraffe|backpack|umbrella|handbag|tie|suitcase|frisbee|skis|snowboard|sports ball|kite|baseball bat|baseball glove|skateboard|surfboard|tennis racket|bottle|wine glass|cup|fork|knife|spoon|bowl|banana|apple|sandwich|orange|broccoli|carrot|hot dog|pizza|donut|cake|chair|couch|potted plant|bed|dining table|toilet|tv|laptop|mouse|remote|keyboard|cell phone|microwave|oven|toaster|sink|refrigerator|book|clock|vase|scissors|teddy bear|hair drier|toothbrush").split('|')
    fun modelFile(ctx: Context) = File(ctx.filesDir, "yolov8n.tflite")
    fun hasModel(ctx: Context) = modelFile(ctx).let { it.exists() && it.length() == EXPECTED_SIZE } ||
        runCatching { ctx.assets.list("")?.contains("yolov8n.tflite") == true }.getOrDefault(false)
    private fun verify(file: File): Boolean {
        if (file.length() != EXPECTED_SIZE) return false
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${file.length()}\u0000".toByteArray(Charsets.UTF_8))
        file.inputStream().use { stream -> val b = ByteArray(65536); while (true) { val n = stream.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) } == GIT_BLOB_SHA
    }
    @Synchronized fun download(ctx: Context): Boolean {
        val tmp = File(ctx.filesDir, "yolov8n.download")
        return try {
            status = "Downloading YOLOv8n (12.9 MB)…"
            val c = URL(URL_MODEL).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
            try {
                check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
                c.inputStream.use { i -> tmp.outputStream().use { o ->
                    val b = ByteArray(65536); var total = 0L
                    while (true) { val n = i.read(b); if (n < 0) break; total += n; check(total <= EXPECTED_SIZE) { "Model larger than expected" }; o.write(b, 0, n) }
                } }
            } finally { c.disconnect() }
            check(verify(tmp)) { "Model integrity check failed. Nothing activated." }
            check(tmp.renameTo(modelFile(ctx))) { "Could not install downloaded model" }
            status = "YOLOv8n downloaded; validating runtime…"
            ensure(ctx) != null
        } catch (e: Exception) { tmp.delete(); status = "YOLOv8n unavailable: ${e.message}"; false }
    }
    @Synchronized private fun ensure(ctx: Context): Interpreter? {
        engine?.let { return it }
        if (!hasModel(ctx)) return null
        var candidate: Interpreter? = null
        return try {
            if (!modelFile(ctx).exists()) ctx.assets.open("yolov8n.tflite").use { i -> modelFile(ctx).outputStream().use { o -> i.copyTo(o) } }
            check(verify(modelFile(ctx))) { "Model checksum mismatch" }
            val bytes = modelFile(ctx).readBytes()
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
            val e = Interpreter(model, Interpreter.Options().apply { setNumThreads(3) })
            candidate = e
            val i = e.getInputTensor(0); val s = i.shape()
            check(i.dataType() == DataType.FLOAT32 && s.size == 4 && s[0] == 1 && s[3] == 3 && s[1] == s[2]) { "Expected float32 [1,H,H,3] input" }
            side = s[1]; check(side in 160..1280)
            val o = e.getOutputTensor(0); val shape = o.shape()
            check(o.dataType() == DataType.FLOAT32 && shape.size == 3 && shape[0] == 1 && (shape[1] == 84 || shape[2] == 84)) { "Expected float32 raw COCO [1,84,N] or [1,N,84] output" }
            channelsFirst = shape[1] == 84; anchors = if (channelsFirst) shape[2] else shape[1]
            input = ByteBuffer.allocateDirect(i.numBytes()).order(ByteOrder.nativeOrder())
            output = ByteBuffer.allocateDirect(o.numBytes()).order(ByteOrder.nativeOrder())
            pixels = IntArray(side * side)
            engine = e; status = "YOLOv8n ready · on-device CPU"
            e
        } catch (e: Exception) { candidate?.close(); status = "YOLOv8n initialization failed: ${e.message}"; null }
    }
    @Synchronized fun detect(ctx: Context, bmp: Bitmap): List<Det> {
        val e = ensure(ctx) ?: return emptyList()
        return try {
            val started = System.nanoTime()
            val scale = min(side.toFloat() / bmp.width, side.toFloat() / bmp.height)
            val rw = (bmp.width * scale).roundToInt(); val rh = (bmp.height * scale).roundToInt()
            val dx = (side - rw) / 2f; val dy = (side - rh) / 2f
            val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            Canvas(square).apply { drawColor(Color.rgb(114, 114, 114)); drawBitmap(bmp, null, RectF(dx, dy, dx + rw, dy + rh), Paint(Paint.FILTER_BITMAP_FLAG)) }
            square.getPixels(pixels, 0, side, 0, 0, side, side); square.recycle()
            val ib = input!!; ib.rewind()
            for (p in pixels) { ib.putFloat(((p shr 16) and 255) / 255f); ib.putFloat(((p shr 8) and 255) / 255f); ib.putFloat((p and 255) / 255f) }
            ib.rewind(); val ob = output!!; ob.rewind(); e.run(ib, ob); ob.rewind()
            val values = ob.asFloatBuffer()
            fun value(c: Int, n: Int) = values.get(if (channelsFirst) c * anchors + n else n * 84 + c)
            val result = ArrayList<Det>()
            for (n in 0 until anchors) {
                var cls = 0; var score = 0f
                for (c in 0 until 80) { val p = value(c + 4, n); if (p > score) { score = p; cls = c } }
                if (score < 0.40f || !score.isFinite()) continue
                var x = value(0, n); var y = value(1, n); var w = value(2, n); var h = value(3, n)
                if (!x.isFinite() || !y.isFinite() || w <= 0f || h <= 0f || !w.isFinite() || !h.isFinite()) continue
                if (max(max(x, y), max(w, h)) <= 2f) { x *= side; y *= side; w *= side; h *= side }
                val box = RectF(((x - w / 2 - dx) / rw).coerceIn(0f, 1f), ((y - h / 2 - dy) / rh).coerceIn(0f, 1f),
                    ((x + w / 2 - dx) / rw).coerceIn(0f, 1f), ((y + h / 2 - dy) / rh).coerceIn(0f, 1f))
                if (box.width() > 0f && box.height() > 0f) result.add(Det(names[cls], score, box))
            }
            val kept = ArrayList<Det>()
            for (d in result.sortedByDescending { it.score }.take(300)) {
                if (kept.none { it.label == d.label && overlap(it.box, d.box) > 0.45f }) kept.add(d)
                if (kept.size >= 25) break
            }
            inferenceMs = (System.nanoTime() - started) / 1_000_000
            status = "YOLOv8n · ${inferenceMs} ms · ${kept.size} objects"
            kept
        } catch (ex: Exception) { status = "YOLOv8n inference failed: ${ex.message}"; emptyList() }
    }
}

private fun overlap(a: RectF, b: RectF): Float {
    val area = max(0f, min(a.right, b.right) - max(a.left, b.left)) * max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    return area / (a.width() * a.height() + b.width() * b.height() - area).coerceAtLeast(0.00001f)
}

/** Multiple view-relative object tracks. Does not pretend that camera motion is world localization. */
object SpatialMemory {
    data class Mem(val id: Long, val label: String, val zone: String, val near: String, val time: Long, val confidence: Float, val box: RectF, val context: String)
    private val items = LinkedHashMap<Long, Mem>()
    private var nextId = 1L
    const val TTL_MS = 10 * 60 * 1000L
    @Synchronized fun update(dets: List<Det>, now: Long = System.currentTimeMillis()) {
        prune(now)
        val used = HashSet<Long>(); val scene = dets.map { it.label }.distinct().take(6).joinToString(", ")
        for (d in dets) {
            val old = items.values.filter { it.id !in used && it.label == d.label && now - it.time < 3000 && overlap(it.box, d.box) > 0.25f }.maxByOrNull { overlap(it.box, d.box) }
            val id = old?.id ?: nextId++
            items[id] = Mem(id, d.label, "${d.elevation} ${d.zone}", d.nearWord, now, d.score, RectF(d.box), scene); used.add(id)
        }
        while (items.size > 100) items.remove(items.keys.first())
    }
    private fun prune(now: Long) { items.entries.removeAll { now - it.value.time !in 0..TTL_MS } }
    @Synchronized fun all(now: Long = System.currentTimeMillis()): List<Mem> { prune(now); return items.values.sortedByDescending { it.time } }
    @Synchronized fun where(label: String, now: Long = System.currentTimeMillis()): String {
        prune(now)
        val q = label.trim().lowercase().removeSuffix("s")
        if (q.isBlank()) return "Which object are you looking for?"
        val matches = items.values.filter { it.label.lowercase().contains(q) || q.contains(it.label.lowercase()) }.sortedByDescending { it.time }
        val m = matches.firstOrNull() ?: return "I have not seen a $label in the last ten minutes."
        val sec = (now - m.time) / 1000
        val ago = if (sec < 60) "$sec seconds" else "${sec / 60} minutes"
        return "${if (matches.count { now - it.time < 3000 } > 1) "Several ${m.label}s seen. Latest" else m.label.replaceFirstChar { it.uppercase() }}: ${m.zone} in the camera view, $ago ago. It or the camera may have moved."
    }
    @Synchronized fun clear() { items.clear() }
}

/** Equal-power stereo bearing, pitch from elevation, level from apparent area; not measured depth. */
object SpatialAudio {
    private val busy = AtomicBoolean(false)
    fun cue(zoneCenterX: Float, nearness: Float, elevation: Float = 0.5f) {
        if (!busy.compareAndSet(false, true)) return
        Thread {
            var track: AudioTrack? = null
            try {
                val sr = 22050; val n = (sr * 0.16).toInt(); val angle = zoneCenterX.coerceIn(0f, 1f) * PI / 2
                val gl = cos(angle); val gr = sin(angle); val freq = 400.0 + (1 - elevation.coerceIn(0f, 1f)) * 450
                val amp = 0.12 + 0.25 * nearness.coerceIn(0f, 1f); val data = ShortArray(n * 2)
                for (i in 0 until n) { val s = sin(2 * PI * freq * i / sr) * sin(PI * i / n) * amp * Short.MAX_VALUE
                    data[2 * i] = (s * gl).toInt().toShort(); data[2 * i + 1] = (s * gr).toInt().toShort() }
                track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(data.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
                track.write(data, 0, data.size); track.play(); Thread.sleep(230)
            } catch (_: Exception) {} finally { track?.release(); busy.set(false) }
        }.start()
    }
}

/** Only the latest small JPEG lives in RAM, cleared on logout. No continuous image upload. */
object FrameKeeper {
    data class Frame(val jpeg: ByteArray, val sceneJpeg: ByteArray, val time: Long, val tooDark: Boolean,
                     val faceEnrollment: Boolean = false)

    @Volatile private var latest: Frame? = null
    val time: Long get() = latest?.takeUnless { it.faceEnrollment }?.time ?: 0L

    fun offer(bmp: Bitmap, capturedAt: Long = System.currentTimeMillis(), faceEnrollment: Boolean = false) {
        val jpeg = if (faceEnrollment) ByteArray(0) else compress(bmp)
        val sceneJpeg = compress(bmp, maxBytes = 140_000, maxWidth = 768, initialQuality = 80)
        latest = Frame(jpeg, sceneJpeg, capturedAt, isVeryDark(bmp), faceEnrollment)
    }

    fun recent(maxAgeMs: Long): Frame? = latest?.takeIf {
        !it.faceEnrollment && it.jpeg.isNotEmpty() && System.currentTimeMillis() - it.time in 0L until maxAgeMs
    }

    fun recentFaceEnrollment(maxAgeMs: Long): Frame? = latest?.takeIf {
        it.faceEnrollment && it.sceneJpeg.isNotEmpty() && System.currentTimeMillis() - it.time in 0L until maxAgeMs
    }

    private fun isVeryDark(bitmap: Bitmap): Boolean {
        // Only flag near-black frames. Leave dim scenes with visible detail to the vision model.
        for (row in 1..5) for (column in 1..5) {
            val pixel = bitmap.getPixel((bitmap.width - 1) * column / 6, (bitmap.height - 1) * row / 6)
            val brightestChannel = maxOf(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255)
            if (brightestChannel >= 24) return false
        }
        return true
    }
    fun compress(bmp: Bitmap, maxBytes: Int = 16000, maxWidth: Int = 480, initialQuality: Int = 65): ByteArray {
        var w = min(maxWidth, bmp.width); var q = initialQuality
        while (true) {
            val h = (w * bmp.height.toFloat() / bmp.width).toInt().coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(bmp, w, h, true)
            val bytes = ByteArrayOutputStream().use { out -> small.compress(Bitmap.CompressFormat.JPEG, q, out); out.toByteArray() }
            if (small !== bmp) small.recycle()
            if (bytes.size <= maxBytes) return bytes
            if (w <= 64 && q <= 15) return ByteArray(0)
            if (q > 25) q -= 10 else w = (w * 0.75).toInt().coerceAtLeast(64)
        }
    }
    fun asB64(): String? = latest?.takeUnless { it.faceEnrollment }?.jpeg?.takeIf { it.isNotEmpty() }
        ?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
    fun clear() { latest = null }
}
