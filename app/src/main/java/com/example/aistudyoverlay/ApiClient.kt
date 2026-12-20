package com.example.aistudyoverlay

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class GeminiConfig(
    val apiKey: String,
    val model: String,          // "auto", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash"
    val thinkingLevel: String   // "MINIMAL", "LOW", "MEDIUM", "HIGH"
)

data class ApiResult(
    val ok: Boolean,
    val text: String,
    val usedLabel: String
)

private data class RoutePlan(
    val models: List<String>,
    val thinkingLevel: String,
    val reason: String
)

object ApiClient {

    private const val TEXT_PROMPT =
        "Giải TẤT CẢ câu hỏi bên dưới (trắc nghiệm, Đúng/Sai, Việt/Anh). " +
        "Đọc kỹ từ phủ định (không, chưa, ngoại trừ) để tránh bẫy. " +
        "CHỈ ghi đáp án dạng 'Câu 1: B', KHÔNG giải thích, KHÔNG ** hay $."

    private const val IMAGE_PROMPT =
        "Đọc kỹ ảnh và giải TẤT CẢ câu hỏi đang hiện (trắc nghiệm, Đúng/Sai, Việt/Anh). " +
        "Đọc kỹ từ phủ định (không, chưa, ngoại trừ) để tránh bẫy. " +
        "CHỈ ghi đáp án dạng 'Câu 1: B', KHÔNG giải thích, KHÔNG ** hay $."

    private val trapKeywords = listOf(
        "không phải", "không đúng", "ngoại trừ", "chưa đúng", "phát biểu sai", "câu sai",
        "except", "not true", "incorrect", "least likely", "false", "not ", "never"
    )

    private val hardKeywords = listOf(
        "tính ", "giá trị", "nghiệm", "phương trình", "đạo hàm", "tích phân", "xác suất",
        "mol", "phản ứng", "vận tốc", "gia tốc", "điện trở", "nhiễm sắc thể",
        "idiom", "synonym", "antonym", "closest in meaning", "opposite in meaning",
        "calculate", "solve", "equation", "derivative", "integral"
    )

    private val mathChars = Regex("[=^√∫∑π≤≥±×÷%]|\\d+\\s*[+\\-*/]\\s*\\d+")

    fun askText(question: String, cfg: GeminiConfig): ApiResult {
        val q = question.trim()
        if (q.isEmpty()) return ApiResult(false, "Chưa có câu hỏi để giải.", "")
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val plan = if (cfg.model == "auto") {
            chooseTextRoute(q)
        } else {
            val fallback = listOf("gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash")
                .filter { it != cfg.model }
            RoutePlan(listOf(cfg.model) + fallback, cfg.thinkingLevel, "")
        }
        return callGemini(plan, "$TEXT_PROMPT\n$q", null, cfg.apiKey)
    }

    fun askImage(jpegBytes: ByteArray, cfg: GeminiConfig): ApiResult {
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val plan = if (cfg.model == "auto") {
            chooseImageRoute(jpegBytes.size)
        } else {
            val fallback = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite")
                .filter { it != cfg.model }
            RoutePlan(listOf(cfg.model) + fallback, cfg.thinkingLevel, "")
        }
        return callGemini(plan, IMAGE_PROMPT, jpegBytes, cfg.apiKey)
    }

    private fun chooseTextRoute(text: String): RoutePlan {
        val lower = text.lowercase()
        val hasTrap = trapKeywords.any { lower.contains(it) }
        val hasHardTopic = hardKeywords.any { lower.contains(it) }
        val hasMath = mathChars.containsMatchIn(text)
        val questionCount = Regex("(?i)(câu\\s*\\d+|question\\s*\\d+|\\b\\d+[.)]\\s)").findAll(text).count()

        return when {
            hasTrap || hasHardTopic || hasMath || questionCount >= 3 -> {
                RoutePlan(
                    models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                    thinkingLevel = if (hasMath || hasTrap) "MEDIUM" else "LOW",
                    reason = if (hasTrap) "Bẫy" else if (hasMath) "Toán" else "Khó"
                )
            }
            text.length >= 220 || questionCount == 2 -> {
                RoutePlan(
                    models = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite"),
                    thinkingLevel = "LOW",
                    reason = "Vừa"
                )
            }
            else -> {
                RoutePlan(
                    models = listOf("gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash"),
                    thinkingLevel = "LOW",
                    reason = "Nhanh"
                )
            }
        }
    }

    private fun chooseImageRoute(jpegSizeBytes: Int): RoutePlan {
        // Dense multi-question / diagram / small-font screenshots compress larger than simple single-question screens
        return if (jpegSizeBytes >= 95_000) {
            RoutePlan(
                models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                thinkingLevel = "LOW",
                reason = "Ảnh dày"
            )
        } else {
            RoutePlan(
                models = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite"),
                thinkingLevel = "LOW",
                reason = "Ảnh gọn"
            )
        }
    }

    private fun callGemini(
        plan: RoutePlan,
        prompt: String,
        jpegBytes: ByteArray?,
        apiKey: String
    ): ApiResult {
        var lastErr = "Lỗi không xác định"
        for (model in plan.models) {
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val parts = JSONArray().put(JSONObject().put("text", prompt))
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
                    when (plan.thinkingLevel) {
                        "HIGH" -> 2048
                        "MEDIUM" -> 1024
                        else -> 640
                    }
                } else {
                    when (plan.thinkingLevel) {
                        "HIGH" -> 1536
                        "MEDIUM" -> 768
                        else -> 384
                    }
                }

                val levelForApi = when {
                    model == "gemini-3.5-flash-lite" && plan.thinkingLevel == "MINIMAL" -> "MINIMAL"
                    plan.thinkingLevel == "MINIMAL" -> "LOW"
                    else -> plan.thinkingLevel
                }

                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("maxOutputTokens", maxTokens)
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", levelForApi))
                    )

                val (code, respText) = postJson(url, body.toString())
                if (code in 200..299) {
                    val candidates = JSONObject(respText).optJSONArray("candidates")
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
                            val cleaned = sb.toString().replace("**", "").replace("$", "").trim()
                            if (cleaned.isNotEmpty()) {
                                val shortName = when (model) {
                                    "gemini-3.5-flash-lite" -> "3.5L"
                                    "gemini-3.6-flash" -> "3.6"
                                    "gemini-3.8-flash" -> "3.8"
                                    else -> model.replace("gemini-", "")
                                }
                                val label = if (plan.reason.isNotEmpty()) {
                                    "Auto→$shortName/${plan.reason}"
                                } else {
                                    shortName
                                }
                                return ApiResult(true, cleaned, label)
                            }
                        }
                    }
                    lastErr = "$model không trả về đáp án"
                } else {
                    lastErr = "HTTP $code: ${extractErr(respText)}"
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Lỗi mạng"
            }
        }
        return ApiResult(false, lastErr, "")
    }

    private fun postJson(urlStr: String, body: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 18000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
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

    private fun extractErr(respText: String): String {
        return try {
            JSONObject(respText).optJSONObject("error")?.optString("message")?.take(90)
                ?: respText.take(90)
        } catch (_: Exception) {
            respText.take(90)
        }
    }
}
