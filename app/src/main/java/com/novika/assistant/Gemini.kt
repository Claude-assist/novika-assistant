package com.novika.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Gemini REST API (কোনো SDK ছাড়া)। */
object Gemini {

    class ApiError(val code: Int, val body: String) : Exception("HTTP $code")

    private val MODELS = listOf("gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-2.5-flash")

    @Volatile private var model: String? = null
    @Volatile private var useThinkingConfig = true

    private fun post(key: String, m: String, body: JSONObject): JSONObject {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 90_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiError(code, text)
            return JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    private fun isModelMissing(e: ApiError) =
        e.code == 404 || (e.code == 400 && e.body.contains("not found", ignoreCase = true))

    /** মডেলের উত্তর (role=model এর content) ফেরত দেয়। thoughtSignature সহ হুবহু রাখতে হবে। */
    fun generate(key: String, system: String, contents: JSONArray, tools: JSONArray): JSONObject {
        var lastError: ApiError? = null
        val candidates = model?.let { listOf(it) } ?: MODELS
        for (m in candidates) {
            var attempt = 0
            while (true) {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", contents)
                    .put("tools", tools)
                    .put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "ANY")))
                if (useThinkingConfig && m.startsWith("gemini-3")) {
                    body.put("generationConfig", JSONObject()
                        .put("thinkingConfig", JSONObject().put("thinkingLevel", "low")))
                }
                try {
                    val r = post(key, m, body)
                    model = m
                    return extract(r)
                } catch (e: ApiError) {
                    if (e.code == 400 && useThinkingConfig && e.body.contains("thinking", ignoreCase = true)) {
                        useThinkingConfig = false
                        continue
                    }
                    if (model == null && isModelMissing(e)) {
                        lastError = e
                        break
                    }
                    if ((e.code == 429 || e.code >= 500) && attempt < 3) {
                        attempt++
                        Thread.sleep(4000L * attempt)
                        continue
                    }
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("কোনো Gemini মডেল পাওয়া যায়নি")
    }

    private fun extract(r: JSONObject): JSONObject {
        val content = r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
        if (content == null || content.optJSONArray("parts") == null) {
            throw IllegalStateException("মডেল কোনো উত্তর দেয়নি")
        }
        if (!content.has("role")) content.put("role", "model")
        return content
    }
}
