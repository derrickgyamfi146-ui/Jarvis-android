package com.example.phoneagent

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LlmException(
    msg: String,
    val retryable: Boolean = false,
    val retryAfterMs: Long? = null,
) : Exception(msg)

object Llm {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()
    private val JSON_TYPE = "application/json".toMediaType()
    private val RETRY_CODES = setOf(408, 409, 425, 429, 500, 502, 503, 504, 529)

    fun isOnline(): Boolean = try {
        val cm = Store.appContext.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Exception) { true }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { c ->
        c.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                if (c.isActive) c.resume(response) else response.close()
            }
        })
    }

    /** One stateless request with automatic retries on timeouts, rate limits and server overload. */
    suspend fun complete(system: String, user: String, imageB64: String? = null): String {
        UrlGuard.check(Store.baseUrl)?.let { throw LlmException(it) }
        val host = Store.baseUrl.trim().toHttpUrlOrNull()?.host.orEmpty()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2"
        if (!local && !isOnline()) throw LlmException("No internet connection. Connect to Wi-Fi or mobile data and say “continue”.")
        var attempt = 0
        while (true) {
            attempt++
            try {
                return once(system, user, imageB64)
            } catch (e: LlmException) {
                if (!e.retryable || attempt >= 4) throw e
                val wait = e.retryAfterMs ?: (1500L shl (attempt - 1))
                Diag.log("AI request failed (${e.message?.take(80)}); retry $attempt in ${wait}ms")
                delay(wait.coerceIn(500L, 30_000L))
            }
        }
    }

    private suspend fun once(system: String, user: String, imageB64: String?): String {
        val base = Store.baseUrl.trim().trimEnd('/')
        val anthropic = Store.protocol == Protocol.ANTHROPIC
        val req: Request
        if (anthropic) {
            val content = JSONArray()
            if (imageB64 != null) {
                content.put(
                    JSONObject().put("type", "image").put(
                        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", imageB64)
                    )
                )
            }
            content.put(JSONObject().put("type", "text").put("text", user))
            val body = JSONObject()
                .put("model", Store.model.trim())
                .put("max_tokens", 1024)
                .put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            req = Request.Builder()
                .url("$base/v1/messages")
                .header("x-api-key", Store.apiKey.trim())
                .header("anthropic-version", "2023-06-01")
                .post(body.toString().toRequestBody(JSON_TYPE))
                .build()
        } else {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", user))
            if (imageB64 != null) {
                content.put(
                    JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64"))
                )
            }
            val body = JSONObject()
                .put("model", Store.model.trim())
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", content))
                )
            val b = Request.Builder().url("$base/chat/completions")
            if (Store.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${Store.apiKey.trim()}")
            req = b.post(body.toString().toRequestBody(JSON_TYPE)).build()
        }

        val resp = try {
            http.newCall(req).await()
        } catch (e: IOException) {
            val what = if (e is java.net.SocketTimeoutException) "The AI provider took too long to answer" else "Network problem"
            throw LlmException("$what (${e.javaClass.simpleName}).", retryable = true)
        }
        resp.use { r ->
            val txt = withContext(Dispatchers.IO) { r.body?.string().orEmpty() }
            if (!r.isSuccessful) {
                val retryAfter = r.header("retry-after")?.toDoubleOrNull()?.let { (it * 1000).toLong() }
                throw LlmException(errorMessage(r.code, txt), retryable = r.code in RETRY_CODES, retryAfterMs = retryAfter)
            }
            try {
                val j = JSONObject(txt)
                if (anthropic) {
                    val arr = j.getJSONArray("content")
                    val sb = StringBuilder()
                    for (i in 0 until arr.length()) {
                        val b = arr.getJSONObject(i)
                        if (b.optString("type") == "text") sb.append(b.optString("text"))
                    }
                    if (sb.isEmpty()) throw LlmException("The model returned an empty reply.", retryable = true)
                    return sb.toString()
                }
                val out = j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
                if (out.isBlank()) throw LlmException("The model returned an empty reply.", retryable = true)
                return out
            } catch (e: LlmException) {
                throw e
            } catch (e: Exception) {
                throw LlmException("Unexpected reply from the AI provider (${e.javaClass.simpleName}).")
            }
        }
    }

    private fun errorMessage(code: Int, body: String): String {
        val detail = try {
            when (val e = JSONObject(body).opt("error")) {
                is JSONObject -> e.optString("message")
                is String -> e
                else -> ""
            }
        } catch (_: Exception) { "" }
        val hint = when (code) {
            400 -> " The request was rejected; check the model ID."
            401, 403 -> " Check your API key and that it has access to this model."
            404 -> " Check the model ID and base URL."
            413 -> " The request was too large."
            429 -> " Rate limited or out of credit."
            529, 503 -> " The provider is overloaded."
            else -> ""
        }
        var msg = detail.ifBlank { body.take(160) }
        val key = Store.apiKey.trim()
        if (key.length > 6) msg = msg.replace(key, "***")
        return "AI provider error $code: $msg.$hint"
    }
}
