package com.torrenthub.aio.data

import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.util.Formatters
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Panggilan chat AI umum (satu system prompt + satu pesan) untuk fitur AI Hub. */
object AiChatClient {
    private const val OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions"
    private const val TIMEOUT_SEC = 120L

    enum class Provider(val id: String) { GEMINI("gemini"), OPENAI("openai") }

    data class Config(
        val provider: Provider,
        val keys: List<String>,
        val model: String,
        val endpoint: String,
        val relaxSafety: Boolean
    )

    class AiException(message: String, val httpCode: Int = 0) : Exception(message)

    private val REFUSAL_RE = Regex(
        "敏感内容|内容安全|违规|无法回答|无法处理|抱歉|content[_ ]?filter|safety|policy|diblokir|blocked|" +
            "cannot respond|cannot assist|can't assist|unable to fulfill|inappropriate|nsfw|explicit|refus|moderated|respons kosong",
        RegexOption.IGNORE_CASE
    )

    fun isRefusal(message: String?): Boolean = REFUSAL_RE.containsMatchIn(message.orEmpty())

    /** Gagal yang tidak akan sembuh dengan mengulang request yang sama. */
    fun isFatal(e: Throwable): Boolean = e is AiException && e.httpCode in listOf(401, 402, 403)

    /** Mencoba tiap API key bergantian bila ditolak, kena kuota, atau server sibuk. */
    suspend fun complete(cfg: Config, system: String, user: String, jsonMode: Boolean, temperature: Double): String {
        val keys = if (cfg.provider == Provider.GEMINI) {
            // Model non-Google (mis. deepseek/…) hanya bisa lewat key OpenRouter
            val needsOpenRouter = cfg.model.contains("/") && !cfg.model.startsWith("google/", ignoreCase = true)
            if (needsOpenRouter) cfg.keys.filter { GeminiEngine.isOpenRouterKey(it) } else cfg.keys
        } else {
            cfg.keys
        }
        if (keys.isEmpty()) throw AiException("Belum ada API key yang cocok / No matching API key (${cfg.model})", 401)

        var last: AiException? = null
        for (key in keys) {
            try {
                return when {
                    cfg.provider == Provider.OPENAI -> {
                        val ep = cfg.endpoint.trim().trimEnd('/').ifBlank { GeminiEngine.DEFAULT_OPENAI_ENDPOINT }
                        val url = if (ep.endsWith("/chat/completions")) ep else "$ep/chat/completions"
                        callChat(url, key, cfg.model, system, user, temperature)
                    }
                    GeminiEngine.isOpenRouterKey(key) -> callChat(
                        OPENROUTER_URL,
                        key,
                        GeminiEngine.resolveModelForProvider(cfg.model, useOpenRouter = true),
                        system,
                        user,
                        temperature
                    )
                    else -> callGoogle(cfg, key, system, user, jsonMode, temperature)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiException) {
                last = e
                if (e.httpCode !in listOf(401, 402, 403, 429) && e.httpCode < 500) throw e
            } catch (e: Exception) {
                last = AiException(e.message ?: e.javaClass.simpleName)
            }
        }
        throw last ?: AiException("AI error")
    }

    private suspend fun callChat(
        url: String,
        key: String,
        model: String,
        system: String,
        user: String,
        temperature: Double
    ): String {
        val body = JSONObject()
            .put("model", model)
            .put("temperature", temperature)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user))
            )
        val headers = buildMap {
            if (key.isNotBlank()) put("Authorization", "Bearer $key")
            if (url.contains("openrouter.ai", ignoreCase = true)) put("X-Title", "TorrentHub AIO")
        }
        val (code, text) = HttpClient.sendJson("POST", url, body.toString(), headers, TIMEOUT_SEC)
        if (code !in 200..299) throw AiException(HttpClient.buildErrorDetail(code, text), code)
        val root = JSONObject(text)
        root.optJSONObject("error")?.let { throw AiException(it.optString("message", "API error")) }
        val choice = root.optJSONArray("choices")?.optJSONObject(0)
        val content = choice?.optJSONObject("message")?.optString("content").orEmpty()
        if (content.isBlank()) throw AiException("Respons kosong (${choice?.optString("finish_reason").orEmpty()})")
        return content
    }

    private suspend fun callGoogle(
        cfg: Config,
        key: String,
        system: String,
        user: String,
        jsonMode: Boolean,
        temperature: Double
    ): String {
        val model = GeminiEngine.resolveModelForProvider(cfg.model, useOpenRouter = false)
        val genCfg = JSONObject()
        if (jsonMode) genCfg.put("responseMimeType", "application/json")
        if (model.startsWith("gemini-2", true) || model.startsWith("gemini-1", true)) genCfg.put("temperature", temperature)
        fun textParts(text: String) = JSONArray().put(JSONObject().put("text", text))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", textParts(system)))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", textParts(user))))
            .put("generationConfig", genCfg)
        if (cfg.relaxSafety) {
            val safety = JSONArray()
            listOf("HARASSMENT", "HATE_SPEECH", "SEXUALLY_EXPLICIT", "DANGEROUS_CONTENT").forEach {
                safety.put(JSONObject().put("category", "HARM_CATEGORY_$it").put("threshold", "BLOCK_NONE"))
            }
            body.put("safetySettings", safety)
        }
        val base = cfg.endpoint.trim().trimEnd('/').ifBlank { GeminiEngine.DEFAULT_GEMINI_ENDPOINT }
        val (code, text) = HttpClient.sendJson(
            "POST",
            "$base/models/${Formatters.urlEncode(model)}:generateContent",
            body.toString(),
            mapOf("x-goog-api-key" to key),
            TIMEOUT_SEC
        )
        if (code !in 200..299) throw AiException(HttpClient.buildErrorDetail(code, text), code)
        val root = JSONObject(text)
        val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
        if (blockReason.isNotBlank()) throw AiException("Blocked by Google: $blockReason")
        val cand = root.optJSONArray("candidates")?.optJSONObject(0)
        val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
        val out = buildString {
            if (parts != null) for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty())
        }
        if (out.isBlank()) throw AiException("Respons kosong / blocked (${cand?.optString("finishReason").orEmpty()})")
        return out
    }

    /** Ambil array objek dari jawaban AI: array langsung, atau di dalam salah satu [keys]. */
    fun parseObjectList(raw: String, vararg keys: String): List<JSONObject> {
        val cleaned = raw.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("```(?:json)?", RegexOption.IGNORE_CASE), "")
            .trim()
        val firstArr = cleaned.indexOf('[')
        val firstObj = cleaned.indexOf('{')
        val arr: JSONArray? = try {
            if (firstObj >= 0 && (firstArr < 0 || firstObj < firstArr)) {
                val obj = JSONObject(cleaned.substring(firstObj, cleaned.lastIndexOf('}') + 1))
                keys.firstNotNullOfOrNull { obj.optJSONArray(it) }
            } else {
                JSONArray(cleaned.substring(firstArr, cleaned.lastIndexOf(']') + 1))
            }
        } catch (_: Exception) {
            throw AiException("Jawaban AI bukan JSON valid / Invalid JSON: ${cleaned.take(120)}")
        }
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }
}
