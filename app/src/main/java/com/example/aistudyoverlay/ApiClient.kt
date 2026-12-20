package com.example.aistudyoverlay

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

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
    val primaryThinking: String,
    val fallbackThinking: String,
    val reason: String
)

object ApiClient {

    // In-memory cooldown map: stops hammering rate-limited/429/503 models (fixes 30-60s hangs!)
    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

    private const val ACCURACY_TEXT_PROMPT =
        "Bạn là chuyên gia giải đề thi chính xác cao. Hãy tự suy luận và kiểm tra kỹ TỪNG câu hỏi, " +
        "TỪNG đáp án A/B/C/D, từ phủ định (không, chưa, ngoại trừ, sai, NOT, EXCEPT, LEAST), " +
        "và ngữ cảnh/công thức trước khi chốt. " +
        "Đầu ra: CHỈ ghi đáp án cuối cùng dạng 'Câu 1: B' (mỗi câu 1 dòng, nếu là Đúng/Sai ghi từng ý a/b/c/d). " +
        "KHÔNG giải thích, KHÔNG dùng ** hoặc $."

    private const val ACCURACY_IMAGE_PROMPT =
        "Bạn là chuyên gia đọc ảnh đề thi và giải chính xác cao. Hãy đọc kỹ từng chữ, dấu tiếng Việt, " +
        "ký hiệu toán học, từng phương án A/B/C/D và từ phủ định (không, chưa, ngoại trừ, NOT, EXCEPT). " +
        "Tự kiểm tra lại đáp án trước khi trả lời. " +
        "Giải TẤT CẢ các câu hỏi đang hiển thị trong ảnh. " +
        "Đầu ra: CHỈ ghi đáp án cuối cùng dạng 'Câu 1: B' (mỗi câu 1 dòng). " +
        "KHÔNG giải thích, KHÔNG dùng ** hoặc $."

    private val trapKeywords = listOf(
        "không phải", "không đúng", "ngoại trừ", "chưa đúng", "phát biểu sai", "câu sai",
        "except", "not true", "incorrect", "least likely", "false", "not ", "never", "trừ "
    )

    private val hardKeywords = listOf(
        "tính ", "giá trị", "nghiệm", "phương trình", "đạo hàm", "tích phân", "xác suất",
        "mol", "phản ứng", "vận tốc", "gia tốc", "điện trở", "nhiễm sắc thể",
        "idiom", "synonym", "antonym", "closest in meaning", "opposite in meaning",
        "calculate", "solve", "equation", "derivative", "integral", "error", "underlined"
    )

    private val mathChars = Regex("[=^√∫∑π≤≥±×÷%]|\\d+\\s*[+\\-*/]\\s*\\d+")

    fun askText(question: String, cfg: GeminiConfig): ApiResult {
        val q = question.trim()
        if (q.isEmpty()) return ApiResult(false, "Chưa có câu hỏi để giải.", "")
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val plan = if (cfg.model == "auto") {
            chooseTextRoute(q)
        } else {
            val rest = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite")
                .filter { it != cfg.model }
            RoutePlan(listOf(cfg.model) + rest, cfg.thinkingLevel, upgradeThinking(cfg.thinkingLevel), "")
        }
        return callGemini(plan, "$ACCURACY_TEXT_PROMPT\n\n$q", null, cfg.apiKey)
    }

    fun askImage(jpegBytes: ByteArray, cfg: GeminiConfig): ApiResult {
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val plan = if (cfg.model == "auto") {
            chooseImageRoute(jpegBytes.size)
        } else {
            val rest = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite")
                .filter { it != cfg.model }
            RoutePlan(listOf(cfg.model) + rest, cfg.thinkingLevel, upgradeThinking(cfg.thinkingLevel), "")
        }
        return callGemini(plan, ACCURACY_IMAGE_PROMPT, jpegBytes, cfg.apiKey)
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
                    primaryThinking = "MEDIUM",
                    fallbackThinking = "HIGH",
                    reason = if (hasTrap) "Bẫy" else if (hasMath) "Toán" else "Khó"
                )
            }
            else -> {
                RoutePlan(
                    models = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite"),
                    primaryThinking = "LOW",
                    fallbackThinking = "MEDIUM",
                    reason = "Chuẩn"
                )
            }
        }
    }

    private fun chooseImageRoute(jpegSizeBytes: Int): RoutePlan {
        // Accuracy-first for screenshots: never start with 3.5L unless 3.6/3.8 are cooling down
        return if (jpegSizeBytes >= 120_000) {
            RoutePlan(
                models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                primaryThinking = "MEDIUM",
                fallbackThinking = "HIGH",
                reason = "Ảnh kỹ"
            )
        } else {
            RoutePlan(
                models = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite"),
                primaryThinking = "MEDIUM",
                fallbackThinking = "HIGH",
                reason = "Ảnh chuẩn"
            )
        }
    }

    private fun upgradeThinking(level: String): String {
        return when (level) {
            "MINIMAL" -> "MEDIUM"
            "LOW" -> "MEDIUM"
            else -> "HIGH"
        }
    }

    private fun isCoolingDown(model: String): Boolean {
        val until = modelCooldownUntil[model] ?: return false
        return System.currentTimeMillis() < until
    }

    private fun setCooldown(model: String, seconds: Long) {
        modelCooldownUntil[model] = System.currentTimeMillis() + seconds * 1000L
    }

    private fun callGemini(
        plan: RoutePlan,
        prompt: String,
        jpegBytes: ByteArray?,
        apiKey: String
    ): ApiResult {
        val activeModels = plan.models.filterNot { isCoolingDown(it) }
        val candidatesToTry = if (activeModels.isNotEmpty()) activeModels else plan.models
        val skippedStrong = plan.models.firstOrNull() != candidatesToTry.firstOrNull()

        var lastErr = "Lỗi không xác định"
        for ((idx, model) in candidatesToTry.withIndex()) {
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

                // Use stronger reasoning on fallback model (e.g., 3.5-flash-lite gets MEDIUM/HIGH so accuracy stays high)
                val effectiveLevel = when {
                    model == "gemini-3.5-flash-lite" && idx > 0 -> plan.fallbackThinking
                    model == "gemini-3.5-flash-lite" && skippedStrong -> plan.fallbackThinking
                    else -> plan.primaryThinking
                }

                val maxTokens = when (effectiveLevel) {
                    "HIGH" -> 3072
                    "MEDIUM" -> 2048
                    else -> 1024
                }

                val levelForApi = when {
                    model == "gemini-3.5-flash-lite" && effectiveLevel == "MINIMAL" -> "MINIMAL"
                    effectiveLevel == "MINIMAL" -> "LOW"
                    else -> effectiveLevel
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
                                val label = when {
                                    skippedStrong && model == "gemini-3.5-flash-lite" -> "3.5L•Hết 3.6/3.8"
                                    plan.reason.isNotEmpty() -> "$shortName/${plan.reason}"
                                    else -> shortName
                                }
                                return ApiResult(true, cleaned, label)
                            }
                        }
                    }
                    lastErr = "$model không trả về đáp án"
                } else {
                    if (code == 429) setCooldown(model, 90)
                    else if (code == 404) setCooldown(model, 300)
                    else if (code in 500..599) setCooldown(model, 30)
                    lastErr = "HTTP $code: ${extractErr(respText)}"
                }
            } catch (e: Exception) {
                // Network timeout -> short cooldown so next tap doesn't stall for 30-60s
                setCooldown(model, 20)
                lastErr = e.message ?: "Lỗi mạng"
            }
        }
        return ApiResult(false, lastErr, "")
    }

    private fun postJson(urlStr: String, body: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 12000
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
