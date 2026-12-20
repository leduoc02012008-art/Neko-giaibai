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
    val maxTokens: Int,
    val readTimeoutMs: Int,
    val reason: String
)

object ApiClient {

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

    private const val QUIZ_PROMPT =
        "Bạn là trợ lý giải đề thi tiếng Anh/các môn nhanh và chính xác. " +
        "Kiểm tra kỹ từ phủ định (không, chưa, ngoại trừ, NOT, EXCEPT) và ngữ pháp/từ vựng. " +
        "Nếu là câu trắc nghiệm hoặc Đúng/Sai: CHỈ ghi đáp án dạng 'Câu 1: B' (không giải thích). " +
        "Nếu là yêu cầu mở (viết văn, dịch, tóm tắt, cờ vua, hỏi đáp tự do): trả lời đúng trọng tâm, ngắn gọn, rõ ràng. " +
        "Không dùng ** hoặc $."

    private const val ESSAY_PROMPT =
        "Bạn là trợ lý viết văn tiếng Việt/tiếng Anh mạch lạc, tự nhiên, đúng trọng tâm đề bài. " +
        "Viết ngay nội dung hoàn chỉnh (bài văn, đoạn văn, nghị luận, thư/email hoặc phân tích theo đúng yêu cầu), " +
        "không mở đầu rườm rà, không dùng ký tự ** hoặc $."

    private const val CHESS_PROMPT =
        "Bạn là trợ lý cờ vua. Phân tích thế cờ (từ ký hiệu/FEN hoặc ảnh bàn cờ), xác định bên tới lượt nếu có, " +
        "gợi ý nước đi tốt nhất theo ký hiệu chuẩn (vd: Nf3, O-O, Qxd7#) và giải thích cực ngắn 1 dòng lý do. " +
        "Không dùng ** hoặc $."

    private const val IMAGE_UNIVERSAL_PROMPT =
        "Đọc kỹ ảnh và xử lý nhanh, chính xác theo đúng loại nội dung:\n" +
        "- Nếu là câu trắc nghiệm / Đúng-Sai / đề tiếng Anh: giải TẤT CẢ câu đang hiện, kiểm tra kỹ phủ định/bẫy, CHỈ ghi đáp án ngắn dạng 'Câu 1: B'.\n" +
        "- Nếu là bàn cờ vua: gợi ý nước đi tốt nhất (ký hiệu chuẩn) + 1 dòng lý do ngắn.\n" +
        "- Nếu là đề viết văn / tự luận / câu hỏi mở: trả lời đầy đủ, mạch lạc, đúng trọng tâm.\n" +
        "Không dùng ký tự ** hoặc $."

    private val essayKeywords = listOf(
        "viết văn", "bài văn", "đoạn văn", "nghị luận", "cảm nhận", "phân tích tác phẩm",
        "viết thư", "viết email", "tóm tắt", "dàn ý", "mở bài", "kết bài",
        "write an essay", "write a paragraph", "essay", "letter", "email", "summarize"
    )

    private val chessKeywords = listOf(
        "cờ vua", "chess", "nước đi", "chiếu hết", "checkmate", "trắng đi", "đen đi",
        "tốt nhất", "bàn cờ", "fen:", "xe ", "tượng ", "mã ", "hậu "
    )

    private val trapKeywords = listOf(
        "không phải", "không đúng", "ngoại trừ", "chưa đúng", "phát biểu sai", "câu sai",
        "except", "not true", "incorrect", "least likely", "false", "not ", "never", "trừ "
    )

    private val mathChars = Regex("[=^√∫∑π≤≥±×÷%]|\\d+\\s*[+\\-*/]\\s*\\d+")

    fun askText(question: String, cfg: GeminiConfig): ApiResult {
        val q = question.trim()
        if (q.isEmpty()) return ApiResult(false, "Chưa có nội dung để giải.", "")
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val lower = q.lowercase()
        val isEssay = essayKeywords.any { lower.contains(it) }
        val isChess = chessKeywords.any { lower.contains(it) }

        val prompt = when {
            isEssay -> "$ESSAY_PROMPT\n\nĐề bài:\n$q"
            isChess -> "$CHESS_PROMPT\n\nThế cờ / câu hỏi:\n$q"
            else -> "$QUIZ_PROMPT\n\n$q"
        }

        val plan = if (cfg.model == "auto") {
            chooseTextRoute(q, isEssay, isChess)
        } else {
            val rest = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite")
                .filter { it != cfg.model }
            val maxTok = if (isEssay) 2560 else 1024
            val timeout = if (isEssay) 22000 else 14000
            RoutePlan(listOf(cfg.model) + rest, cfg.thinkingLevel, "MEDIUM", maxTok, timeout, "")
        }

        return callGemini(plan, prompt, null, cfg.apiKey)
    }

    fun askImage(jpegBytes: ByteArray, cfg: GeminiConfig): ApiResult {
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")

        val plan = if (cfg.model == "auto") {
            chooseImageRoute(jpegBytes.size)
        } else {
            val rest = listOf("gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite")
                .filter { it != cfg.model }
            RoutePlan(listOf(cfg.model) + rest, cfg.thinkingLevel, "MEDIUM", 1536, 16000, "")
        }

        return callGemini(plan, IMAGE_UNIVERSAL_PROMPT, jpegBytes, cfg.apiKey)
    }

    private fun chooseTextRoute(text: String, isEssay: Boolean, isChess: Boolean): RoutePlan {
        val lower = text.lowercase()
        val hasTrap = trapKeywords.any { lower.contains(it) }
        val hasMath = mathChars.containsMatchIn(text)
        val qCount = Regex("(?i)(câu\\s*\\d+|question\\s*\\d+|\\b\\d+[.)]\\s)").findAll(text).count()

        return when {
            isChess -> RoutePlan(
                models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                primaryThinking = "MEDIUM",
                fallbackThinking = "HIGH",
                maxTokens = 768,
                readTimeoutMs = 15000,
                reason = "Cờ vua"
            )
            isEssay -> RoutePlan(
                models = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.8-flash"),
                primaryThinking = "LOW",
                fallbackThinking = "LOW",
                maxTokens = 2560,
                readTimeoutMs = 22000,
                reason = "Viết văn"
            )
            hasTrap || hasMath || qCount >= 3 -> RoutePlan(
                models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                primaryThinking = "MEDIUM",
                fallbackThinking = "HIGH",
                maxTokens = 1024,
                readTimeoutMs = 14000,
                reason = if (hasTrap) "Bẫy" else if (hasMath) "Toán" else "Đề dài"
            )
            else -> RoutePlan(
                // Fast & accurate default for English & quick quizzes
                models = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.8-flash"),
                primaryThinking = "LOW",
                fallbackThinking = "MEDIUM",
                maxTokens = 640,
                readTimeoutMs = 10000,
                reason = "Nhanh"
            )
        }
    }

    private fun chooseImageRoute(jpegSizeBytes: Int): RoutePlan {
        // Dense screenshots (tables, chess boards, essays, multiple questions) use 3.8; standard screens use fast 3.6
        return if (jpegSizeBytes >= 115_000) {
            RoutePlan(
                models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"),
                primaryThinking = "LOW",
                fallbackThinking = "MEDIUM",
                maxTokens = 1536,
                readTimeoutMs = 16000,
                reason = "Ảnh kỹ"
            )
        } else {
            RoutePlan(
                models = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.8-flash"),
                primaryThinking = "LOW",
                fallbackThinking = "MEDIUM",
                maxTokens = 1024,
                readTimeoutMs = 12000,
                reason = "Ảnh nhanh"
            )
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
        val active = plan.models.filterNot { isCoolingDown(it) }
        val candidatesToTry = if (active.isNotEmpty()) active else plan.models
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

                val effectiveLevel = when {
                    model == "gemini-3.5-flash-lite" && (idx > 0 || skippedStrong) -> plan.fallbackThinking
                    else -> plan.primaryThinking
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
                            .put("maxOutputTokens", plan.maxTokens)
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", levelForApi))
                    )

                val (code, respText) = postJson(url, body.toString(), plan.readTimeoutMs)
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
                    lastErr = "$model không trả về nội dung"
                } else {
                    if (code == 429) setCooldown(model, 90)
                    else if (code == 404) setCooldown(model, 300)
                    else if (code in 500..599) setCooldown(model, 30)
                    lastErr = "HTTP $code: ${extractErr(respText)}"
                }
            } catch (e: Exception) {
                setCooldown(model, 20)
                lastErr = e.message ?: "Lỗi mạng"
            }
        }
        return ApiResult(false, lastErr, "")
    }

    private fun postJson(urlStr: String, body: String, readTimeoutMs: Int): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = readTimeoutMs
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
