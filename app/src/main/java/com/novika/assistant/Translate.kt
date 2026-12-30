package com.novika.assistant

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** বাংলা কথা স্ক্রিনের লেখার সাথে না মিললে ইংরেজিতে অনুবাদ করে আবার মেলানোর জন্য (ইন্টারনেট লাগে)। */
object Translate {
    private val cache = HashMap<String, String>()

    fun hasBangla(s: String) = s.any { it in '\u0980'..'\u09FF' }

    fun toEnglish(text: String): String? = to(text, "en")

    fun toBangla(text: String): String? = to(text, "bn")

    fun to(text: String, lang: String): String? {
        val key = "$lang|$text"
        cache[key]?.let { return it }
        return runCatching {
            val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t&q=" +
                URLEncoder.encode(text, "UTF-8"))
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 8000
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val seg = JSONArray(body).getJSONArray(0)
            val sb = StringBuilder()
            for (i in 0 until seg.length()) sb.append(seg.getJSONArray(i).optString(0))
            sb.toString().trim().takeIf { it.isNotEmpty() }?.also { cache[key] = it }
        }.getOrNull()
    }
}
