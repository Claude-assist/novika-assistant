package com.novika.assistant

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import java.io.File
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

    /** APK অ্যাপের ভেতরেই নামায়; ব্যাকগ্রাউন্ড থ্রেডে ডাকুন */
    fun download(ctx: Context, url: String, onProgress: (Int) -> Unit): File? = runCatching {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "novika.apk")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "novika-app")
        val total = c.contentLengthLong
        c.inputStream.use { i ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                var read = 0L
                var last = -1
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    read += n
                    if (total > 0) { val p = (read * 100 / total).toInt(); if (p != last) { last = p; onProgress(p) } }
                }
            }
        }
        if (out.length() < 100_000) null else out
    }.getOrNull()

    /** PackageInstaller দিয়ে ইনস্টল; শেষে ফোন একবার নিশ্চিত করতে বলে */
    fun install(ctx: Context, apk: File): Boolean = runCatching {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apk.length())
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { i -> s.openWrite("novika.apk", 0, apk.length()).use { o -> i.copyTo(o); s.fsync(o) } }
            val pend = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(pend.intentSender)
        }
        true
    }.getOrDefault(false)
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Diag.init(ctx)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val i = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                i?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(i) }
            }
            PackageInstaller.STATUS_SUCCESS -> Diag.log("update", "ইনস্টল সফল")
            else -> {
                val m = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "ইনস্টল হয়নি"
                Diag.log("update", "ইনস্টল ব্যর্থ: $m")
                Toast.makeText(ctx, "আপডেট ইনস্টল হয়নি: $m", Toast.LENGTH_LONG).show()
            }
        }
    }
}
