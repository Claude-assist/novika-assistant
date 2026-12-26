package com.novika.assistant

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** GitHub-এর সর্বশেষ build দেখে নতুন ভার্সন আছে কি না জানায় (ডাউনলোড লিংক ব্রাউজারে খোলে)। */
object Updater {
    data class Rel(val build: Int, val url: String)

    fun current(ctx: Context): Int = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
    }.getOrDefault(1)

    /** নেটওয়ার্ক কাজ — ব্যাকগ্রাউন্ড থ্রেড থেকে ডাকুন */
    fun latest(): Rel? = runCatching {
        val c = URL("https://api.github.com/repos/Claude-assist/novika-assistant/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "novika-app")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val o = JSONObject(body)
        val tag = o.getString("tag_name")
        val n = tag.substringAfter("build-").toIntOrNull() ?: return null
        val assets = o.getJSONArray("assets")
        val url = if (assets.length() > 0) assets.getJSONObject(0).getString("browser_download_url") else o.getString("html_url")
        Rel(n, url)
    }.getOrNull()
}
