package com.example.aistudyoverlay

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class ApiConfig(
    val provider: String,       // "gemini", "groq", "openrouter", "mistral"
    val geminiKey: String,
    val groqKey: String,
    val openRouterKey: String,
    val mistralKey: String,
    val geminiModel: String,    // "auto", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"
    val thinkingLevel: String   // "LOW", "MEDIUM", "HIGH"
)

data class ApiResult(
    val ok: Boolean,
    val text: String,
    val usedLabel: String
)

object ApiClient {

    private const val TEXT_PROMPT =
        "Bạn là trợ lý giải bài tập. Hãy giải TẤT CẢ các câu hỏi trong nội dung bên dưới (trắc nghiệm, Đúng/Sai, tiếng Việt hoặc tiếng Anh). " +
        "CHỈ ghi đáp án ngắn gọn theo dạng 'Câu 1: B', KHÔNG giải thích dài dòng, KHÔNG dùng ký tự ** hoặc $. " +
        "Nếu có câu hỏi bẫy hoặc phủ định (không phải, ngoại trừ...), hãy đọc kỹ trước khi chốt đáp án."

    private const val IMAGE_PROMPT =
        "Hãy đọc kỹ ảnh chụp màn hình và giải TẤT CẢ các câu hỏi đang hiển thị (trắc nghiệm, Đúng/Sai, tiếng Việt hoặc tiếng Anh). " +
        "CHỈ ghi đáp án ngắn gọn theo dạng 'Câu 1: B', KHÔNG giải thích dài dòng, KHÔNG dùng ký tự ** hoặc $. " +
        "Đọc kỹ các từ phủ định (không, chưa, ngoại trừ) để tránh bẫy."

    fun askText(question: String, cfg: ApiConfig): ApiResult {
        val cleanQ = question.trim()
        if (cleanQ.isEmpty()) {
            return ApiResult(false, "Không có nội dung câu hỏi để giải.", "")
        }

        val order = buildTextProviderOrder(cfg.provider)
        val errors = mutableListOf<String>()

        for (p in order) {
            when (p) {
                "gemini" -> {
                    if (cfg.geminiKey.isBlank()) continue
                    val res = callGemini(cfg.geminiKey, cfg.geminiModel, cfg.thinkingLevel, "$TEXT_PROMPT\n\nNội dung:\n$cleanQ", null)
                    if (res.ok) return res
                    errors.add("Gemini: ${res.text}")
                }
                "groq" -> {
                    if (cfg.groqKey.isBlank()) continue
                    val res = callOpenAiCompat(
                        endpoint = "https://api.groq.com/openai/v1/chat/completions",
                        apiKey = cfg.groqKey,
                        model = "openai/gpt-oss-120b",
                        prompt = "$TEXT_PROMPT\n\nNội dung:\n$cleanQ",
                        jpegBytes = null,
                        label = "Groq"
                    )
                    if (res.ok) return res
                    errors.add("Groq: ${res.text}")
                }
                "openrouter" -> {
                    if (cfg.openRouterKey.isBlank()) continue
                    val res = callOpenAiCompat(
                        endpoint = "https://openrouter.ai/api/v1/chat/completions",
                        apiKey = cfg.openRouterKey,
                        model = "openrouter/free",
                        prompt = "$TEXT_PROMPT\n\nNội dung:\n$cleanQ",
                        jpegBytes = null,
                        label = "OpenRouter"
                    )
                    if (res.ok) return res
                    errors.add("OpenRouter: ${res.text}")
                }
                "mistral" -> {
                    if (cfg.mistralKey.isBlank()) continue
                    val res = callOpenAiCompat(
                        endpoint = "https://api.mistral.ai/v1/chat/completions",
                        apiKey = cfg.mistralKey,
                        model = "mistral-small-latest",
                        prompt = "$TEXT_PROMPT\n\nNội dung:\n$cleanQ",
                        jpegBytes = null,
                        label = "Mistral"
                    )
                    if (res.ok) return res
                    errors.add("Mistral: ${res.text}")
                }
            }
        }

        if (errors.isEmpty()) {
            return ApiResult(false, "Chưa nhập API Key nào. Mở app AI Study Overlay để dán key rồi bấm Lưu.", "")
        }
        return ApiResult(false, errors.joinToString("\n"), "")
    }

    fun askImage(jpegBytes: ByteArray, cfg: ApiConfig): ApiResult {
        val errors = mutableListOf<String>()

        if (cfg.geminiKey.isNotBlank()) {
            val res = callGemini(cfg.geminiKey, cfg.geminiModel, cfg.thinkingLevel, IMAGE_PROMPT, jpegBytes)
            if (res.ok) return res
            errors.add("Gemini Vision: ${res.text}")
        }

        if (cfg.openRouterKey.isNotBlank()) {
            val res = callOpenAiCompat(
                endpoint = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = cfg.openRouterKey,
                model = "openrouter/free",
                prompt = IMAGE_PROMPT,
                jpegBytes = jpegBytes,
                label = "OpenRouter"
            )
            if (res.ok) return res
            errors.add("OpenRouter: ${res.text}")
        }

        if (errors.isEmpty()) {
            return ApiResult(false, "Quét ảnh cần Gemini API Key hoặc OpenRouter API Key. Mở app chính để nhập key nhé.", "")
        }
        return ApiResult(false, errors.joinToString("\n"), "")
    }

    private fun buildTextProviderOrder(preferred: String): List<String> {
        val all = listOf("gemini", "groq", "openrouter", "mistral")
        return listOf(preferred) + all.filter { it != preferred }
    }

    private fun callGemini(
        apiKey: String,
        selectedModel: String,
        thinkingLevel: String,
        prompt: String,
        jpegBytes: ByteArray?
    ): ApiResult {
        val models = when (selectedModel) {
            "auto" -> listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
            else -> listOf(selectedModel) + listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
                .filter { it != selectedModel }
        }

        var lastErr = "Lỗi không xác định"
        for (model in models) {
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val parts = JSONArray()
                parts.put(JSONObject().put("text", prompt))
                if (jpegBytes != null) {
                    val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                    parts.put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", b64)
                        )
                    )
                }

                val maxTokens = if (jpegBytes != null) {
                    when (thinkingLevel) {
                        "HIGH" -> 4096
                        "MEDIUM" -> 2048
                        else -> 1024
                    }
                } else {
                    when (thinkingLevel) {
                        "HIGH" -> 2048
                        "MEDIUM" -> 1024
                        else -> 512
                    }
                }

                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("maxOutputTokens", maxTokens)
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel))
                    )

                val (code, respText) = postJson(url, body.toString(), null)
                if (code in 200..299) {
                    val json = JSONObject(respText)
                    val candidates = json.optJSONArray("candidates")
                    if (candidates != null && candidates.length() > 0) {
                        val respParts = candidates.getJSONObject(0)
                            .optJSONObject("content")
                            ?.optJSONArray("parts")
                        if (respParts != null) {
                            val sb = StringBuilder()
                            for (i in 0 until respParts.length()) {
                                val p = respParts.getJSONObject(i)
                                if (!p.optBoolean("thought", false)) {
                                    sb.append(p.optString("text", ""))
                                }
                            }
                            val cleaned = cleanAnswer(sb.toString())
                            if (cleaned.isNotEmpty()) {
                                return ApiResult(true, cleaned, model.replace("gemini-", ""))
                            }
                        }
                    }
                    lastErr = "$model không trả về văn bản"
                } else {
                    lastErr = "HTTP $code (${extractErrorMsg(respText)})"
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Lỗi mạng"
            }
        }
        return ApiResult(false, lastErr, "")
    }

    private fun callOpenAiCompat(
        endpoint: String,
        apiKey: String,
        model: String,
        prompt: String,
        jpegBytes: ByteArray?,
        label: String
    ): ApiResult {
        return try {
            val contentValue: Any = if (jpegBytes != null) {
                val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                JSONArray()
                    .put(JSONObject().put("type", "text").put("text", prompt))
                    .put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put("url", "data:image/jpeg;base64,$b64")
                            )
                    )
            } else {
                prompt
            }

            val body = JSONObject()
                .put("model", model)
                .put(
                    "messages",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", contentValue)
                    )
                )
                .put("max_tokens", if (jpegBytes != null) 2048 else 1024)

            val headers = mapOf("Authorization" to "Bearer $apiKey")
            val (code, respText) = postJson(endpoint, body.toString(), headers)
            if (code in 200..299) {
                val json = JSONObject(respText)
                val choices = json.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val text = choices.getJSONObject(0)
                        .optJSONObject("message")
                        ?.optString("content", "") ?: ""
                    val cleaned = cleanAnswer(text)
                    if (cleaned.isNotEmpty()) {
                        return ApiResult(true, cleaned, label)
                    }
                }
                ApiResult(false, "Không có phản hồi từ $label", "")
            } else {
                ApiResult(false, "HTTP $code (${extractErrorMsg(respText)})", "")
            }
        } catch (e: Exception) {
            ApiResult(false, e.message ?: "Lỗi mạng", "")
        }
    }

    private fun postJson(
        urlStr: String,
        body: String,
        extraHeaders: Map<String, String>?
    ): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            extraHeaders?.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = if (stream != null) {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        } else {
            ""
        }
        conn.disconnect()
        return code to text
    }

    private fun extractErrorMsg(respText: String): String {
        return try {
            val obj = JSONObject(respText)
            val err = obj.optJSONObject("error")
            err?.optString("message")?.take(100) ?: respText.take(100)
        } catch (_: Exception) {
            respText.take(100)
        }
    }

    private fun cleanAnswer(raw: String): String {
        return raw
            .replace("**", "")
            .replace("$", "")
            .trim()
    }
}
