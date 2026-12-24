package com.example.phoneagent

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LlmException(
    msg: String,
    val retryable: Boolean = false,
    val retryAfterMs: Long? = null,
    val httpCode: Int? = null,
) : Exception(msg)

object Llm {
    private val PHONE_TOOL_INDEX = """
PHONE AGENT PHONE-CONTROL TOOLS (include these capabilities in every model request):
click, long_click, type, scroll, swipe, back, home, recents, notifications, quick_settings, wait,
open_app, call, set_alarm, set_timer, create_event, open_url, web_search, maps, open_settings,
open_gallery, open_camera, share_file, remember, forget, ask_user, done, fail,
flashlight, volume, whatsapp_reply.
For phone-control tasks, call the phone_action function. Do not put action objects in plain-text message content. Use open_app with the app's visible name or package name. Never claim an action happened without its actual tool result.
""".trimIndent()
    private val PHONE_ACTION_TYPES = listOf("click","long_click","tap_xy","type","scroll","swipe","back","home","recents","notifications","quick_settings","wait","open_app","call","set_alarm","set_timer","create_event","open_url","web_search","maps","open_settings","open_gallery","open_camera","share_file","remember","forget","ask_user","done","fail","flashlight","volume","whatsapp_reply")
    private fun actionProperties(): JSONObject {
        val o = JSONObject().put("type", JSONObject().put("type", "string").put("enum", JSONArray(PHONE_ACTION_TYPES)))
        fun add(kind: String, names: String) = names.split(" ").forEach { o.put(it, JSONObject().put("type", kind)) }
        add("string", "text name summary question reason number direction label title start end location notes url query stream contact message app panel")
        add("integer", "id x y x1 y1 x2 y2 hour minute")
        add("number", "seconds level delta")
        add("boolean", "submit append enabled navigate")
        o.put("days", JSONObject().put("type", "array").put("items", JSONObject().put("type", "integer")))
        o.getJSONObject("id").put("description", "Required for click and long_click: the [id] from the current screen")
        o.getJSONObject("name").put("description", "Required for open_app")
        o.getJSONObject("summary").put("description", "Required for done: the full reply to show the user")
        return o
    }

    private fun phoneActionSchema(): JSONObject = JSONObject()
        .put("type", "object")
        .put("properties", actionProperties())
        .put("required", JSONArray().put("type"))
        .put("additionalProperties", true)

    private fun openAiTools(): JSONArray = JSONArray().put(
        JSONObject().put("type", "function").put("function",
            JSONObject().put("name", "phone_action")
                .put("description", "Perform exactly one Android phone action requested by the user. Choose a supported action type and include its arguments.")
                .put("parameters", phoneActionSchema())
        )
    )

    private fun anthropicTools(): JSONArray = JSONArray().put(
        JSONObject().put("name", "phone_action")
            .put("description", "Perform exactly one Android phone action requested by the user. Choose a supported action type and include its arguments.")
            .put("input_schema", phoneActionSchema())
    )

    private fun normalizeToolAction(args: JSONObject): String =
        JSONObject().put("action", args).toString()

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
    private val JSON_TYPE = "application/json".toMediaType()
    private val RETRY_CODES = setOf(408, 429, 500, 502, 503, 524, 529)
    private val RETRY_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)

    private fun backupModel(): String? {
        val host = Store.baseUrl.trim().toHttpUrlOrNull()?.host.orEmpty()
        return when {
            host.contains("openrouter.ai", true) && Store.model.trim() != "google/gemini-2.5-flash:free" -> "google/gemini-2.5-flash:free"
            host == "generativelanguage.googleapis.com" && Store.model.trim() != "gemini-2.5-flash" -> "gemini-2.5-flash"
            else -> null
        }
    }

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

    /**
     * Retries only the current model step. No phone action is executed until this
     * method returns a complete response, so transport retries cannot replay actions.
     */
    suspend fun complete(
        system: String,
        user: String,
        imageB64: String? = null,
        jsonMode: Boolean = false,
    ): String {
        val style = Store.personality
        val length = when (Store.replyLength) { 0 -> "brief"; 2 -> "detailed"; else -> "balanced" }
        val configuredSystem = "You are ${Store.assistantName}. Use a $style tone and $length replies. Understand simple English, typos and broken English. Preserve task continuity across short follow-up answers.\n\n" + system
        val requestSystem = configuredSystem
        UrlGuard.check(Store.baseUrl)?.let { throw LlmException(it) }
        val host = Store.baseUrl.trim().toHttpUrlOrNull()?.host.orEmpty()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2"
        if (!local && !isOnline()) throw LlmException("No internet connection. Connect to Wi-Fi or mobile data and try again.")
        return withTimeoutOrNull(150_000L) {
            var retry = 0
            while (true) {
                try {
                    return@withTimeoutOrNull once(requestSystem, user, imageB64, jsonMode)
                } catch (e: LlmException) {
                    if (e.httpCode == 503 || e.httpCode == 529) {
                        if (retry < RETRY_DELAYS_MS.size) {
                            val wait = e.retryAfterMs ?: RETRY_DELAYS_MS[retry]
                            Diag.log("AI busy; retry ${retry + 1}/3 in ${wait}ms")
                            delay(wait.coerceAtLeast(250L))
                            retry++
                            continue
                        }
                        val backup = backupModel()
                        if (backup != null) {
                            Diag.log("Primary model unavailable; trying backup model=$backup")
                            try {
                                return@withTimeoutOrNull once(requestSystem, user, imageB64, jsonMode, backup)
                            } catch (backupError: Exception) {
                                Diag.log("Backup model failed: ${backupError.javaClass.simpleName}")
                            }
                        }
                        throw LlmException("The AI is busy, try again shortly.")
                    }
                    if (!e.retryable || retry >= RETRY_DELAYS_MS.size) throw e
                    val wait = e.retryAfterMs ?: RETRY_DELAYS_MS[retry]
                    Diag.log("Transient AI HTTP failure; retry ${retry + 1}/3 in ${wait}ms")
                    delay(wait.coerceAtLeast(250L))
                    retry++
                }
            }
            @Suppress("UNREACHABLE_CODE")
            ""
        } ?: throw LlmException("The AI is busy, try again shortly.")
    }

    private fun retryAfterMs(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        value.trim().toLongOrNull()?.let { return (it * 1000L).coerceAtLeast(0L) }
        return try {
            val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)
            date?.time?.minus(System.currentTimeMillis())?.coerceAtLeast(0L)
        } catch (_: Exception) { null }
    }

    private suspend fun once(system: String, user: String, imageB64: String?, jsonMode: Boolean, modelOverride: String = Store.model.trim()): String {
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
                .put("model", modelOverride)
                .put("max_tokens", 1024)
                .put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            if (jsonMode) {
                body.put("tools", anthropicTools())
                body.put("tool_choice", JSONObject().put("type", "any"))
            }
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
            val openRouterFree = base.contains("openrouter.ai", ignoreCase = true) && modelOverride == "openrouter/free"
            val body = JSONObject()
                .put(
                    if (openRouterFree) "models" else "model",
                    if (openRouterFree) JSONArray()
                        .put("openrouter/free")
                        .put("nvidia/nemotron-3.5-super-vl:free")
                    else modelOverride
                )
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", content))
                )
            // JSON mode is supported by Gemini's OpenAI-compatible endpoint and OpenRouter.
            if (jsonMode) {
                body.put("tools", openAiTools())
                body.put("tool_choice", JSONObject().put("type", "function").put("function", JSONObject().put("name", "phone_action")))
            }
            val b = Request.Builder().url("$base/chat/completions")
            if (Store.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${Store.apiKey.trim()}")
            req = b.post(body.toString().toRequestBody(JSON_TYPE)).build()
        }

        val requestBytes = req.body?.contentLength() ?: -1L
        val imageBytes = imageB64?.let { (it.length * 3L) / 4L } ?: 0L
        val phoneToolsIncluded = jsonMode
        Diag.log("AI request model=${modelOverride} protocol=${Store.protocol} json=${jsonMode} systemPromptIncluded=${system.isNotBlank()} systemChars=${system.length} systemHash=${system.hashCode()} phoneToolsIncluded=${phoneToolsIncluded} image=${imageB64 != null} imageBytes~=${imageBytes} bodyBytes=${requestBytes}")
        val resp = try {
            http.newCall(req).await()
        } catch (e: IOException) {
            val what = if (e is java.net.SocketTimeoutException) "The AI provider took too long to answer" else "Network problem"
            throw LlmException("$what (${e.javaClass.simpleName}).", retryable = true)
        }
        resp.use { r ->
            val txt = withContext(Dispatchers.IO) { r.body?.string().orEmpty() }
            if (!r.isSuccessful) {
                val retryAfter = retryAfterMs(r.header("retry-after"))
                val safeBody = if (Store.apiKey.isBlank()) txt else txt.replace(Store.apiKey.trim(), "***")
                Diag.log("AI HTTP ${r.code} model=${Store.model.trim()} provider=${r.header("x-openrouter-provider") ?: r.header("server") ?: "unknown"} retryAfter=${r.header("retry-after")} errorBody=${safeBody.take(3500)}")
                throw LlmException(errorMessage(r.code, txt), retryable = r.code in RETRY_CODES, retryAfterMs = retryAfter, httpCode = r.code)
            }
            try {
                val j = JSONObject(txt)
                if (anthropic) {
                    val arr = j.getJSONArray("content")
                    val sb = StringBuilder()
                    for (i in 0 until arr.length()) {
                        val b = arr.getJSONObject(i)
                        when (b.optString("type")) {
                            "tool_use" -> if (b.optString("name") == "phone_action") {
                                Diag.log("Anthropic function call received: phone_action")
                                val args = b.optJSONObject("input") ?: JSONObject()
                                if (args.optString("type").isBlank()) throw LlmException("The phone_action function call did not include an action type.", retryable = true)
                                return normalizeToolAction(args)
                            }
                            "text" -> sb.append(b.optString("text"))
                        }
                    }
                    if (sb.isEmpty()) { Diag.log("AI returned empty Anthropic reply; retrying"); throw LlmException("The model returned an empty reply.", retryable = true) }
                    if (jsonMode) throw LlmException("The model did not call the required phone_action function.", retryable = true)
                    return sb.toString()
                }
                Diag.log("AI response requestedModel=${Store.model.trim()} actualModel=${j.optString("model", "unknown")} usage=${j.optJSONObject("usage")?.toString()?.take(500) ?: "n/a"}")
                val message = j.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                val calls = message.optJSONArray("tool_calls")
                if (jsonMode && calls != null) {
                    for (i in 0 until calls.length()) {
                        val call = calls.optJSONObject(i) ?: continue
                        val fn = call.optJSONObject("function") ?: continue
                        if (fn.optString("name") == "phone_action") {
                            val args = try { JSONObject(fn.optString("arguments")) } catch (_: Exception) { JSONObject() }
                            if (args.optString("type").isBlank()) throw LlmException("The phone_action function call did not include an action type.", retryable = true)
                            Diag.log("OpenAI-compatible function call received: phone_action")
                            return normalizeToolAction(args)
                        }
                    }
                }
                val out = message.optString("content")
                if (out.isBlank()) { Diag.log("AI returned empty OpenAI-compatible reply; retrying"); throw LlmException("The model returned an empty reply.", retryable = true) }
                if (jsonMode) throw LlmException("The model did not call the required phone_action function.", retryable = true)
                return out
            } catch (e: LlmException) {
                throw e
            } catch (e: Exception) {
                throw LlmException("Unexpected reply from the AI provider (${e.javaClass.simpleName}).")
            }
        }
    }

    private fun errorMessage(code: Int, body: String): String =
        providerErrorMessage(code, body, Store.apiKey.trim())
}


/** Provider-aware HTTP errors; a 429 can mean quota exhaustion OR a temporary rate limit. */
internal fun providerErrorMessage(code: Int, body: String, apiKey: String = ""): String {
    val detail = try {
        when (val error = JSONObject(body).opt("error")) {
            is JSONObject -> error.optString("message")
            is String -> error
            else -> ""
        }
    } catch (_: Exception) { "" }
    val evidence = (detail + " " + body).lowercase()
    val hint = when {
        code == 429 && listOf("exceeded your current quota", "exceeded current quota", "quota exceeded", "quota has been exceeded", "quota exhausted", "insufficient_quota").any(evidence::contains) ->
            " The provider says a quota for this API project/model was exceeded. This may be a per-minute, per-day or token limit and does not necessarily mean your paid balance is empty. Check the project's Rate Limits page."
        code == 429 && listOf("payment required", "prepay balance is depleted", "prepaid balance is depleted", "insufficient balance", "billing account is disabled", "spend cap exceeded", "insufficient credits").any(evidence::contains) ->
            " The provider reports a billing, prepayment or spend-cap restriction. Check the provider's billing page; this is different from a temporary per-minute rate limit."
        code == 429 && listOf("rate limit", "rate_limit", "too many requests", "requests per minute", "tokens per minute", "rpm", "tpm").any(evidence::contains) ->
            " The provider's request/token rate limit was reached. This does not necessarily mean the account has no credits; wait briefly or choose another model."
        code == 429 ->
            " The provider returned a quota/rate-limit response. This alone does not prove the account is out of credits; check the project's quota and model limits."
        code == 400 && listOf("tool", "function", "tool_choice").any(evidence::contains) && listOf("unsupported", "not support", "unknown parameter", "invalid").any(evidence::contains) ->
            " This endpoint or model does not support the required function-calling format. Use an OpenAI-compatible endpoint/model with tools support or an Anthropic Messages endpoint with tool use."
        code == 400 -> " The request was rejected; check the model ID and request format."
        code == 401 || code == 403 -> " Check the API key and whether it has access to this model."
        code == 404 -> " Check the model ID and base URL."
        code == 413 -> " The request was too large."
        code == 529 || code == 503 -> " The provider is temporarily overloaded."
        else -> ""
    }
    var message = detail.ifBlank { body.take(160) }
    if (apiKey.length > 6) message = message.replace(apiKey, "***")
    return "AI provider error $code: $message.$hint"
}