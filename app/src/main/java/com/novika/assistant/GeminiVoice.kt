package com.novika.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import android.util.Base64

/** Gemini-র বিল্ট-ইন ভয়েস (বাংলা সাপোর্ট করে)। একবার বানিয়ে ফাইলে রাখা হয় — পরে অফলাইনেও বাজে। */
object GeminiVoice {
    val VOICES = listOf(
        "Zephyr" to "উজ্জ্বল", "Puck" to "প্রাণবন্ত", "Charon" to "তথ্যবহুল", "Kore" to "দৃঢ়", "Fenrir" to "উত্তেজিত",
        "Leda" to "তরুণ", "Orus" to "দৃঢ়", "Aoede" to "হালকা", "Callirrhoe" to "স্বচ্ছন্দ", "Autonoe" to "উজ্জ্বল",
        "Enceladus" to "নিঃশ্বাসভরা", "Iapetus" to "পরিষ্কার", "Umbriel" to "মিশুক", "Algieba" to "মসৃণ", "Despina" to "মসৃণ",
        "Erinome" to "পরিষ্কার", "Algenib" to "ভারী", "Rasalgethi" to "তথ্যবহুল", "Laomedeia" to "প্রাণবন্ত", "Achernar" to "নরম",
        "Alnilam" to "দৃঢ়", "Schedar" to "সমান", "Gacrux" to "পরিণত", "Pulcherrima" to "স্পষ্ট", "Achird" to "বন্ধুসুলভ",
        "Zubenelgenubi" to "ক্যাজুয়াল", "Vindemiatrix" to "কোমল", "Sadachbia" to "চটপটে", "Sadaltager" to "জ্ঞানী", "Sulafat" to "উষ্ণ"
    )

    private val MODELS = listOf("gemini-2.5-flash-preview-tts", "gemini-3.8-flash-tts", "gemini-2.5-flash-tts")

    fun key(ctx: Context): String? = Providers.load(ctx).firstOrNull { it.type == "gemini" && it.key.isNotBlank() }?.key

    private fun dir(ctx: Context) = File(ctx.filesDir, "tts").apply { mkdirs() }

    fun cacheFile(ctx: Context, text: String, voice: String): File =
        File(dir(ctx), "g_" + (voice + "|" + text).hashCode().toUInt().toString(16) + ".wav")

    /** ক্যাশে থাকলে সেটা, নইলে নেট থেকে বানায় (ব্লকিং — ব্যাকগ্রাউন্ড থ্রেডে ডাকুন) */
    fun get(ctx: Context, text: String, voice: String): File? {
        val f = cacheFile(ctx, text, voice)
        if (f.exists() && f.length() > 1000) return f
        val k = key(ctx) ?: run { Diag.log("gemini-tts", "Gemini key নেই"); return null }
        val bytes = synth(k, text, voice) ?: return null
        f.writeBytes(bytes)
        return f
    }

    private fun synth(key: String, text: String, voice: String): ByteArray? {
        for (model in MODELS) {
            for (form in 0..1) {
                try {
                    val vc = if (form == 0) JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))
                    else JSONObject().put("voice", voice)
                    val body = JSONObject()
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "পরিষ্কার ও স্বাভাবিকভাবে বাংলায় বলুন: $text")))))
                        .put("generationConfig", JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put("speechConfig", JSONObject().put("voiceConfig", vc)))
                    val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
                    c.requestMethod = "POST"
                    c.connectTimeout = 10000
                    c.readTimeout = 40000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setRequestProperty("x-goog-api-key", key)
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                    val code = c.responseCode
                    if (code == 429) { Diag.log("gemini-tts", "লিমিট (429)"); return null }
                    if (code !in 200..299) {
                        Diag.log("gemini-tts", "$model/$form → HTTP $code")
                        continue
                    }
                    val resp = JSONObject(c.inputStream.bufferedReader().readText())
                    val part = resp.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                    val inl = part.getJSONObject("inlineData")
                    val raw = Base64.decode(inl.getString("data"), Base64.DEFAULT)
                    if (raw.size < 1000) continue
                    Diag.log("gemini-tts", "ঠিক: $model, ${raw.size} বাইট")
                    return if (raw.size > 4 && raw[0] == 'R'.code.toByte() && raw[1] == 'I'.code.toByte()) raw else wav(raw)
                } catch (e: Exception) {
                    Diag.log("gemini-tts", "$model/$form ত্রুটি: ${e.message}")
                }
            }
        }
        return null
    }

    /** হেডারহীন 24kHz/16bit/mono PCM-কে WAV বানায় */
    fun wav(pcm: ByteArray, rate: Int = 24000): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun le(v: Int, n: Int) { for (i in 0 until n) out.write((v shr (8 * i)) and 0xFF) }
        out.write("RIFF".toByteArray()); le(36 + pcm.size, 4); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le(16, 4); le(1, 2); le(1, 2); le(rate, 4); le(rate * 2, 4); le(2, 2); le(16, 2)
        out.write("data".toByteArray()); le(pcm.size, 4); out.write(pcm)
        return out.toByteArray()
    }

    /** রিমাইন্ডার সেভের সময় আগেভাগে অডিও বানিয়ে রাখে */
    fun precache(ctx: Context, text: String) {
        val p = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)
        if (p.getString("rem_mode", "tts") != "gemini") return
        val v = p.getString("rem_gemini", "Kore") ?: "Kore"
        Thread { runCatching { get(ctx.applicationContext, "রিমাইন্ডার। $text", v) } }.start()
    }
}
