package com.novika.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * প্রোভাইডার-নিরপেক্ষ ইতিহাস (Step) থেকে প্রতিবার সংশ্লিষ্ট ফরম্যাট বানানো হয়,
 * তাই কাজের মাঝখানে প্রোভাইডার বদলালেও ইতিহাস হারায় না।
 */
object Llm {

    class ApiError(val code: Int, val body: String) : Exception("HTTP $code")

    class Step(val id: String, val name: String, val args: JSONObject, val sig: String?) {
        var result: String = ""
        var screen: String? = null
    }

    class Decision(val name: String, val args: JSONObject, val sig: String?, val text: String)

    private const val DUMMY_SIGNATURE = "context_engineering_is_the_way_to_go"
    private val GEMINI_FALLBACKS = listOf("gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-2.5-flash")

    private val geminiResolved = HashMap<String, String>()
    @Volatile private var thinkingConfigOk = true
    private val toolChoiceAutoOnly = HashSet<String>()

    fun decide(p: Provider, system: String, userText: String, steps: List<Step>, tools: JSONArray): Decision =
        if (p.type == "gemini") gemini(p, system, userText, steps, tools)
        else openai(p, system, userText, steps, tools)

    private fun postJson(url: String, headers: Map<String, String>, body: JSONObject): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 90_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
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

    // ---------------- Gemini ----------------

    private fun geminiTools(tools: JSONArray): JSONArray {
        val decls = JSONArray()
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            val d = JSONObject().put("name", t.getString("name")).put("description", t.getString("description"))
            val params = t.getJSONObject("parameters")
            if (params.getJSONObject("properties").length() > 0) d.put("parameters", params)
            decls.put(d)
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", decls))
    }

    private fun gemini(p: Provider, system: String, userText: String, steps: List<Step>, tools: JSONArray): Decision {
        val resolved = geminiResolved[p.id]
        val models = if (resolved != null) listOf(resolved) else (listOf(p.model) + GEMINI_FALLBACKS).distinct()
        var last: ApiError? = null
        for (m in models) {
            val contents = JSONArray()
            contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText))))
            for (s in steps) {
                val callPart = JSONObject().put("functionCall", JSONObject().put("name", s.name).put("args", s.args))
                if (m.startsWith("gemini-3")) callPart.put("thoughtSignature", s.sig ?: DUMMY_SIGNATURE)
                contents.put(JSONObject().put("role", "model").put("parts", JSONArray().put(callPart)))
                val resp = JSONObject().put("result", s.result)
                s.screen?.let { resp.put("screen", it) }
                contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(
                    JSONObject().put("functionResponse", JSONObject().put("name", s.name).put("response", resp)))))
            }
            while (true) {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", contents)
                    .put("tools", geminiTools(tools))
                    .put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "ANY")))
                if (thinkingConfigOk && m.startsWith("gemini-3")) {
                    body.put("generationConfig", JSONObject()
                        .put("thinkingConfig", JSONObject().put("thinkingLevel", "low")))
                }
                try {
                    val r = postJson(
                        "https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent",
                        mapOf("x-goog-api-key" to p.key), body
                    )
                    geminiResolved[p.id] = m
                    return parseGemini(r)
                } catch (e: ApiError) {
                    if (e.code == 400 && thinkingConfigOk && e.body.contains("thinking", true)) {
                        thinkingConfigOk = false
                        continue
                    }
                    val missing = e.code == 404 || (e.code == 400 && e.body.contains("not found", true))
                    if (resolved == null && missing) { last = e; break }
                    throw e
                }
            }
        }
        throw last ?: IllegalStateException("কোনো Gemini মডেল পাওয়া যায়নি")
    }

    private fun parseGemini(r: JSONObject): Decision {
        val parts = r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw IllegalStateException("মডেল কোনো উত্তর দেয়নি")
        var name = ""
        var args = JSONObject()
        var sig: String? = null
        val text = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            val call = part.optJSONObject("functionCall")
            if (call != null && name.isEmpty()) {
                name = call.optString("name")
                args = call.optJSONObject("args") ?: JSONObject()
                sig = part.optString("thoughtSignature").takeIf { it.isNotEmpty() }
            } else if (!part.optBoolean("thought", false)) {
                part.optString("text").takeIf { it.isNotBlank() }?.let { text.append(it) }
            }
        }
        return Decision(name, args, sig, text.toString())
    }

    // ---------------- OpenAI-সামঞ্জস্যপূর্ণ (Groq, Cerebras, OpenRouter, Mistral, কাস্টম) ----------------

    private fun openaiTools(tools: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            out.put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", t.getString("name")).put("description", t.getString("description"))
                .put("parameters", t.getJSONObject("parameters"))))
        }
        return out
    }

    private fun openai(p: Provider, system: String, userText: String, steps: List<Step>, tools: JSONArray): Decision {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        msgs.put(JSONObject().put("role", "user").put("content", userText))
        for (s in steps) {
            msgs.put(JSONObject().put("role", "assistant").put("content", "").put("tool_calls", JSONArray().put(
                JSONObject().put("id", s.id).put("type", "function").put("function",
                    JSONObject().put("name", s.name).put("arguments", s.args.toString())))))
            msgs.put(JSONObject().put("role", "tool").put("tool_call_id", s.id)
                .put("content", s.result + (s.screen?.let { "\n\nনতুন স্ক্রিন:\n$it" } ?: "")))
        }
        val url = p.baseUrl.trimEnd('/') + "/chat/completions"
        val headers = mapOf("Authorization" to "Bearer ${p.key}")
        var choice = if (p.id in toolChoiceAutoOnly) "auto" else "required"
        while (true) {
            val body = JSONObject().put("model", p.model).put("messages", msgs)
                .put("tools", openaiTools(tools)).put("tool_choice", choice).put("temperature", 0.2)
            try {
                return parseOpenAi(postJson(url, headers, body))
            } catch (e: ApiError) {
                if (e.code == 400 && choice == "required") {
                    choice = "auto"
                    toolChoiceAutoOnly.add(p.id)
                    continue
                }
                throw e
            }
        }
    }

    private fun parseOpenAi(r: JSONObject): Decision {
        val msg = r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw IllegalStateException("মডেল কোনো উত্তর দেয়নি")
        val call = msg.optJSONArray("tool_calls")?.optJSONObject(0)?.optJSONObject("function")
        if (call != null) {
            val raw = call.optString("arguments", "{}")
            val args = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            return Decision(call.optString("name"), args, null, "")
        }
        return Decision("", JSONObject(), null, msg.optString("content", ""))
    }
}
