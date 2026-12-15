package com.vsense.app

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Provider-specific encrypted credentials; HTTPS on internet endpoints, no redirect/key forwarding. */
object AiClient {
    const val DEFAULT_BASE = "https://integrate.api.nvidia.com/v1"
    const val NVIDIA_VISION_MODEL = "nvidia/nemotron-3.5-super-vl-120b-a12b"
    private const val GROQ_BASE = "https://api.groq.com/openai/v1"
    const val GROQ_VISION_MODEL = "qwen/qwen3.8-27b"
    data class Result(val ok: Boolean, val text: String)
    data class DirectAnswer(val result: Result, val provider: String)
    private fun post(base: String, key: String, body: JSONObject, timeoutMs: Int, network: Network? = null): Result {
        var connection: HttpURLConnection? = null
        return try {
            val normalized = ProviderConfig.normalize(base)
            val url = URL("$normalized/chat/completions")
            val c = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection; connection = c
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs; c.doOutput = true
            if (network != null) c.connectTimeout = minOf(timeoutMs, 4_000)
            c.setRequestProperty("Content-Type", "application/json")
            if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (network != null && code !in 200..299) return Result(false, "Provider HTTP $code")
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { reader ->
                val buffer = CharArray(1_048_576); var total = 0
                while (total < buffer.size) { val n = reader.read(buffer, total, buffer.size - total); if (n < 0) break; total += n }
                String(buffer, 0, total)
            } ?: ""
            if (code !in 200..299) Result(false, "HTTP $code: ${txt.take(240)}") else {
                val message = JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                val content = (message.opt("content") as? String).orEmpty().trim()
                if (content.isBlank()) Result(false, "Provider returned no text; this model may require a different API or token budget.") else Result(true, content)
            }
        } catch (e: Exception) {
            if (network != null) Result(false, "Provider connection failed")
            else Result(false, "${e.javaClass.simpleName}: ${(e.message ?: "request failed").take(160)}")
        }
        finally { connection?.disconnect() }
    }
    fun test(e: ModelEntry, key: String): Result {
        val jpeg = if (e.acceptsImages) {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
            val data = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it); it.toByteArray() }; bitmap.recycle(); data
        } else null
        return ask(e, key, if (jpeg == null) "Reply with the word ok." else "What single color is this image? Reply in one word.", jpeg, 15000)
    }
    fun ask(e: ModelEntry, key: String, prompt: String, jpeg: ByteArray?, timeoutMs: Int = 12000): Result {
        if (Store.offlineOnly) return Result(false, "Offline-only blocks legacy provider calls, including model tests. Use the paired local Hub or deliberately enable online mode.")
        if (jpeg != null && !e.acceptsImages) return Result(false, "This entry has not been configured/tested for image input. Re-add it with Image-capable enabled.")
        val budget = when (e.slot) { "scene_description", "vqa" -> 100; "ocr" -> 240; else -> 110 }
        return post(e.baseUrl, key, requestBody(e.modelName, prompt, jpeg, budget), timeoutMs)
    }

    internal fun askDirect(ctx: Context, profile: String, task: String, prompt: String, jpeg: ByteArray?): DirectAnswer? {
        if (Store.offlineOnly || Store.currentUser?.id != profile) return null
        val network = Orchestrator.validatedNetwork(ctx) ?: return null
        val nvidia = Store.phoneNvidiaKey(profile)?.takeIf { it.isNotBlank() }?.let { key ->
            val body = requestBody(NVIDIA_VISION_MODEL, prompt, jpeg, if (task == "ocr") 512 else 192)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            DirectAnswer(post(DEFAULT_BASE, key, body, timeoutMs = 8_000, network = network), "NVIDIA")
        }
        if (nvidia?.result?.ok == true || task != "scene_description" || jpeg == null) return nvidia
        if (Store.offlineOnly || Store.currentUser?.id != profile) return null
        val key = Store.phoneGroqKey()?.takeIf { it.isNotBlank() } ?: return nvidia
        val body = requestBody(GROQ_VISION_MODEL, prompt, jpeg, 512)
        return DirectAnswer(post(GROQ_BASE, key, body, timeoutMs = 8_000, network = network), "Groq")
    }

    private fun requestBody(model: String, prompt: String, jpeg: ByteArray?, budget: Int): JSONObject {
        val content: Any = if (jpeg == null) prompt else JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))))
        return JSONObject().put("model", model).put("max_tokens", budget).put("stream", false)
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", PromptPolicy.SYSTEM))
                .put(JSONObject().put("role", "user").put("content", content)))
    }
}

enum class Where { HUB, CLOUD, LOCAL, NONE }
data class Outcome(val where: Where, val text: String, val detail: String)
object Orchestrator {
    fun internetUp(ctx: Context): Boolean = validatedNetwork(ctx) != null

    internal fun validatedNetwork(ctx: Context): Network? {
        if (Store.forceInternetOff) return null
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        return network.takeIf { caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
    }
    fun readyEntries(slot: String, location: String) = Store.models.filter { it.slot == slot && it.location == location && it.active && it.status == "READY" }
    fun plan(ctx: Context, slot: String): Pair<Where, String> = when {
        !Store.forceHubOff && Store.hubConfig != null -> Where.HUB to "Paired Hub capability will be health-checked"
        !Store.offlineOnly && !Store.forceHubOff && readyEntries(slot, "HUB").isNotEmpty() -> Where.HUB to "Legacy Hub entry configured; actual request checks availability"
        !Store.offlineOnly && internetUp(ctx) && readyEntries(slot, "CLOUD").isNotEmpty() -> Where.CLOUD to "Cloud fallback configured"
        else -> Where.LOCAL to "On-phone fallback where supported; no general local language model installed"
    }
    fun run(ctx: Context, slot: String, prompt: String, jpeg: ByteArray?, local: () -> String?): Outcome {
        val tried = mutableListOf<String>()
        val started = System.nanoTime()
        fun budgetLeft() = (System.nanoTime() - started) / 1_000_000 < 25000
        if (!Store.forceHubOff && Store.hubConfig != null) {
            val r = HubClient.infer(slot, prompt, jpeg, Store.offlineOnly)
            if (r.ok) return done(pairedHubOutcome(slot, r, local), slot)
            tried.add("Paired Hub: ${r.detail}")
        }
        // Only the paired Hub can process a camera image off the phone.
        if (jpeg == null && !Store.offlineOnly && !Store.forceHubOff) for (e in readyEntries(slot, "HUB").take(2)) {
            if (!budgetLeft()) break
            val r = AiClient.ask(e, Store.apiKey(e.id), prompt, jpeg)
            if (r.ok) return done(Outcome(Where.HUB, r.text, "Hub endpoint replied: ${e.modelName}"), slot)
            tried.add("Hub ${e.modelName}: ${r.text}")
        }
        if (jpeg == null && !Store.offlineOnly && internetUp(ctx)) for (e in readyEntries(slot, "CLOUD").take(2)) {
            if (!budgetLeft()) break
            val r = AiClient.ask(e, Store.apiKey(e.id), prompt, jpeg)
            if (r.ok) return done(Outcome(Where.CLOUD, r.text, "Cloud endpoint replied: ${e.modelName}"), slot)
            tried.add("Cloud ${e.modelName}: ${r.text}")
        }
        val fallback = local()
        return done(if (fallback != null) Outcome(Where.LOCAL, fallback, "Limited local fallback. ${tried.joinToString("; ")}")
            else Outcome(Where.NONE, "", "No configured processor succeeded. ${tried.joinToString("; ")}"), slot)
    }

    internal fun pairedHubOutcome(task: String, result: HubClient.InferenceOutcome, local: () -> String?): Outcome {
        if (task == "scene_description" && result.source == "LOCAL_HUB" && result.emptyDetections) {
            local()?.let { return Outcome(Where.LOCAL, it, "The phone detected objects in the frame sent to the Hub.") }
            return Outcome(Where.HUB, "Laptop Hub: ${result.text}", "The Hub detector found no objects in the submitted frame.")
        }
        return Outcome(Where.HUB, result.text, "Paired Hub capability replied (${result.source}).")
    }

    private fun done(out: Outcome, slot: String): Outcome {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Store.aiLog.add(0, "${Store.fmt(System.currentTimeMillis())} [$slot] ${out.where}: ${out.detail.take(160)}")
            while (Store.aiLog.size > 100) Store.aiLog.removeAt(Store.aiLog.lastIndex)
        }
        return out
    }
}
