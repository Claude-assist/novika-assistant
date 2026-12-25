package com.novika.assistant

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ডায়াগনস্টিক লগ: কী শুনল, কী বুঝল, কোন ধাপে কী হলো — সব লেখা থাকে।
 * ☰ → লগ পেজে দেখা ও কপি করা যায়। পাসওয়ার্ড/স্ক্রিনের লেখা এখানে রাখা হয় না।
 */
object Diag {
    private const val MAX_LINES = 400
    private val lines = ArrayList<String>()
    @Volatile private var file: File? = null
    private val fmt get() = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US)

    @Synchronized
    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.applicationContext.filesDir, "novika.log")
        file = f
        runCatching { if (f.exists()) lines.addAll(f.readLines().takeLast(MAX_LINES)) }
        if (Thread.getDefaultUncaughtExceptionHandler() !is CrashLogger) {
            Thread.setDefaultUncaughtExceptionHandler(CrashLogger(Thread.getDefaultUncaughtExceptionHandler()))
        }
    }

    private class CrashLogger(val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                log("CRASH", "${e.javaClass.simpleName}: ${e.message}\n" + e.stackTrace.take(6).joinToString("\n") { "    at $it" })
            }
            next?.uncaughtException(t, e)
        }
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] ${msg.replace("\r", "").take(600)}"
        lines.add(line)
        while (lines.size > MAX_LINES) lines.removeAt(0)
        runCatching { file?.appendText(line + "\n") }
        if ((file?.length() ?: 0L) > 200_000L) runCatching { file?.writeText(lines.joinToString("\n") + "\n") }
    }

    @Synchronized
    fun text(): String = if (lines.isEmpty()) "লগ খালি।" else lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        runCatching { file?.writeText("") }
    }
}
