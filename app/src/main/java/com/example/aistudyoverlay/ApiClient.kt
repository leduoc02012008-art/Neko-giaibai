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
    val model: String,          // "auto", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite"
    val thinkingLevel: String   // "LOW", "MEDIUM", "HIGH"
)

data class ApiResult(
    val ok: Boolean,
    val text: String,
    val usedLabel: String
)

object ApiClient {

    private const val TEXT_PROMPT =
        "Giải TẤT CẢ các câu hỏi trong nội dung bên dưới (trắc nghiệm, Đúng/Sai, tiếng Việt hoặc tiếng Anh). " +
        "CHỈ ghi đáp án ngắn gọn theo dạng 'Câu 1: B', KHÔNG giải thích, KHÔNG dùng ký tự ** hoặc $. " +
        "Đọc kỹ từ phủ định (không, chưa, ngoại trừ) để tránh bẫy."

    private const val IMAGE_PROMPT =
        "Đọc kỹ ảnh màn hình và giải TẤT CẢ các câu hỏi đang hiển thị (trắc nghiệm, Đúng/Sai, tiếng Việt hoặc tiếng Anh). " +
        "CHỈ ghi đáp án ngắn gọn theo dạng 'Câu 1: B', KHÔNG giải thích, KHÔNG dùng ký tự ** hoặc $. " +
        "Đọc kỹ từ phủ định (không, chưa, ngoại trừ) để tránh bẫy."

    fun askText(question: String, cfg: GeminiConfig): ApiResult {
        val q = question.trim()
        if (q.isEmpty()) return ApiResult(false, "Chưa có câu hỏi để giải.", "")
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")
        return callGemini(cfg, "$TEXT_PROMPT\n\nNội dung:\n$q", null)
    }

    fun askImage(jpegBytes: ByteArray, cfg: GeminiConfig): ApiResult {
        if (cfg.apiKey.isBlank()) return ApiResult(false, "Chưa nhập Gemini API Key. Mở app để dán key và bấm Lưu.", "")
        return callGemini(cfg, IMAGE_PROMPT, jpegBytes)
    }

    private fun callGemini(cfg: GeminiConfig, prompt: String, jpegBytes: ByteArray?): ApiResult {
        val allModels = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
        val models = when (cfg.model) {
            "auto" -> allModels
            else -> listOf(cfg.model) + allModels.filter { it != cfg.model }
        }

        var lastErr = "Lỗi không xác định"
        for (model in models) {
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${cfg.apiKey}"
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
                    when (cfg.thinkingLevel) {
                        "HIGH" -> 4096
                        "MEDIUM" -> 2048
                        else -> 1024
                    }
                } else {
                    when (cfg.thinkingLevel) {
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
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", cfg.thinkingLevel))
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
                                return ApiResult(true, cleaned, model.replace("gemini-", ""))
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
            connectTimeout = 20000
            readTimeout = 60000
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
            JSONObject(respText).optJSONObject("error")?.optString("message")?.take(100)
                ?: respText.take(100)
        } catch (_: Exception) {
            respText.take(100)
        }
    }
}
