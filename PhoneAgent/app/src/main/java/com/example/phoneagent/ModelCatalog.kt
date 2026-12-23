package com.example.phoneagent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ModelOption(
    val id: String,
    val name: String,
    val free: Boolean = false,
    val images: Boolean = false,
)

object ModelCatalog {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun load(): List<ModelOption> = withContext(Dispatchers.IO) {
        val host = Store.baseUrl.trim().lowercase()
        val result = when {
            host.contains("openrouter.ai") -> loadOpenRouter()
            host.contains("generativelanguage.googleapis.com") -> loadGemini()
            host.contains("anthropic.com") -> PRESETS.filter { it.protocol == Protocol.ANTHROPIC }.map { ModelOption(it.model, it.label, false, true) }
            else -> emptyList()
        }
        if (result.isNotEmpty()) Store.saveModelOptions(result)
        result.ifEmpty { Store.savedModelOptions() }
    }

    private fun loadOpenRouter(): List<ModelOption> {
        val url = "https://openrouter.ai/api/v1/models"
        val builder = Request.Builder().url(url).get()
        if (Store.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${Store.apiKey.trim()}")
        http.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val data = JSONObject(response.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
            val models = ArrayList<ModelOption>()
            for (i in 0 until data.length()) {
                val m = data.optJSONObject(i) ?: continue
                val id = m.optString("id").trim()
                val params = m.optJSONArray("supported_parameters") ?: JSONArray()
                val supportsTools = (0 until params.length()).any { params.optString(it).lowercase() in setOf("tools", "tool_choice") }
                if (id.isBlank() || !supportsTools) continue
                val arch = m.optJSONObject("architecture")
                val modalities = arch?.optJSONArray("input_modalities") ?: JSONArray()
                val images = (0 until modalities.length()).any { modalities.optString(it).equals("image", true) }
                val pricing = m.optJSONObject("pricing")
                val free = id.endsWith(":free", true) ||
                    ((pricing?.optString("prompt")?.toDoubleOrNull() ?: -1.0) == 0.0 &&
                     (pricing?.optString("completion")?.toDoubleOrNull() ?: -1.0) == 0.0)
                models.add(ModelOption(id, m.optString("name").ifBlank { id }, free, images))
            }
            return models.sortedWith(compareByDescending<ModelOption> { it.free }.thenBy { it.name.lowercase() })
        }
    }

    private fun loadGemini(): List<ModelOption> {
        val key = Store.apiKey.trim()
        if (key.isBlank()) return emptyList()

        // Gemini's Models API is paginated. Read every page so later models don't disappear
        // merely because they are beyond the default first page.
        val models = linkedMapOf<String, ModelOption>()
        var pageToken: String? = null
        var pageCount = 0
        do {
            val url = buildString {
                append("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100&key=")
                append(java.net.URLEncoder.encode(key, "UTF-8"))
                pageToken?.let {
                    append("&pageToken=")
                    append(java.net.URLEncoder.encode(it, "UTF-8"))
                }
            }
            val payload = http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException("Gemini models.list failed (HTTP ${response.code})")
                JSONObject(response.body?.string().orEmpty())
            }
            val data = payload.optJSONArray("models") ?: JSONArray()
            for (i in 0 until data.length()) {
                val m = data.optJSONObject(i) ?: continue
                val id = m.optString("name").removePrefix("models/").trim()
                val methods = m.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                val canGenerate = (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                val lower = id.lowercase()
                if (id.isBlank() || !canGenerate || !lower.startsWith("gemini") ||
                    listOf("embedding", "aqa", "imagen", "veo", "tts", "audio").any(lower::contains)) continue
                val images = lower.contains("flash") || lower.contains("pro") || lower.contains("vision")
                models[id] = ModelOption(id, m.optString("displayName").ifBlank { id }, false, images)
            }
            pageToken = payload.optString("nextPageToken").takeIf { it.isNotBlank() }
            pageCount++
        } while (pageToken != null && pageCount < 20)

        return models.values.sortedBy { it.name.lowercase() }
    }
}
