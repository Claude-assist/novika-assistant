package com.novika.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** সময়মতো ভয়েসে পড়ে শোনানো রিমাইন্ডার (AlarmManager.setAlarmClock — ডজ মোডেও ঠিক সময়ে বাজে) */
object Reminders {
    data class R(val id: Long, val text: String, val at: Long, val daily: Boolean)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<R> {
        val out = ArrayList<R>()
        runCatching {
            val arr = JSONArray(prefs(ctx).getString("reminders", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(R(o.getLong("id"), o.getString("text"), o.getLong("at"), o.optBoolean("daily")))
            }
        }
        return out
    }

    fun save(ctx: Context, list: List<R>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("daily", it.daily)) }
        prefs(ctx).edit().putString("reminders", arr.toString()).apply()
    }

    private fun firePi(ctx: Context, r: R): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, (r.id % 1_000_000).toInt(),
            Intent(ctx, ReminderReceiver::class.java).putExtra("id", r.id).putExtra("text", r.text),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun schedule(ctx: Context, r: R) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val ok = runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(r.at, show), firePi(ctx, r)) }.isSuccess
        Diag.init(ctx)
        Diag.log("reminder", "সেট: \"${r.text}\" " + java.text.SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(java.util.Date(r.at)) + if (ok) " ✓" else " ✗ অ্যালার্ম সেট হয়নি")
    }

    fun cancel(ctx: Context, r: R) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching { am.cancel(firePi(ctx, r)) }
    }

    fun add(ctx: Context, text: String, at: Long, daily: Boolean) {
        val r = R(System.currentTimeMillis(), text, at, daily)
        val l = load(ctx)
        l.add(r)
        save(ctx, l)
        schedule(ctx, r)
        GeminiVoice.precache(ctx, text)
    }

    fun remove(ctx: Context, id: Long) {
        val l = load(ctx)
        l.firstOrNull { it.id == id }?.let { cancel(ctx, it) }
        save(ctx, l.filter { it.id != id })
    }

    /** বাজার পর: দৈনিক হলে পরের দিনের জন্য, নইলে তালিকা থেকে বাদ */
    fun afterFire(ctx: Context, id: Long) {
        val l = load(ctx)
        val r = l.firstOrNull { it.id == id } ?: return
        val rest = l.filter { it.id != id }.toMutableList()
        if (r.daily) {
            var at = r.at
            while (at <= System.currentTimeMillis()) at += 24L * 3600 * 1000
            val n = r.copy(at = at)
            rest.add(n)
            schedule(ctx, n)
        }
        save(ctx, rest)
    }

    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        val out = ArrayList<R>()
        for (r in load(ctx)) {
            var at = r.at
            if (at <= now) {
                if (!r.daily) continue
                while (at <= now) at += 24L * 3600 * 1000
            }
            val n = r.copy(at = at)
            out.add(n)
            schedule(ctx, n)
        }
        save(ctx, out)
    }
}

/** নিজস্ব TTS দিয়ে অ্যালার্ম-ভলিউমে পড়ে শোনায়; বাংলা ভয়েস না থাকলে ডিফল্ট ভাষায় চেষ্টা করে */
object Speaker {
    class Handle {
        @Volatile var tts: TextToSpeech? = null
        @Volatile var cancelled = false
        @Volatile var player: android.media.MediaPlayer? = null
        @Volatile var inner: Handle? = null
        fun stop() {
            cancelled = true
            runCatching { inner?.stop() }
            runCatching { tts?.stop(); tts?.shutdown() }
            runCatching { player?.stop(); player?.release() }
            player = null
        }
    }

    fun repeatPref(ctx: Context): Int = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).getInt("rem_repeat", 3).coerceIn(1, 10)

    fun banglaOk(e: TextToSpeech): Boolean {
        for (loc in listOf(Locale("bn", "BD"), Locale("bn", "IN"), Locale("bn"))) {
            if (e.setLanguage(loc) >= TextToSpeech.LANG_AVAILABLE) return true
        }
        return false
    }

    /** ব্যবহারকারীর বাছা শব্দ: ভয়েস (TTS) / নিজের অডিও ফাইল বা রেকর্ড / শুধু বিপ */
    fun speak(ctx: Context, text: String, repeat: Int = 3, done: (() -> Unit)? = null): Handle {
        val p = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)
        val mode = p.getString("rem_mode", "tts") ?: "tts"
        if (mode == "gemini") {
            val v = p.getString("rem_gemini", "Kore") ?: "Kore"
            val full = "রিমাইন্ডার। $text"
            val h = Handle()
            Thread {
                // ক্যাশ না থাকলে নেট থেকে চেষ্টা; না পারলে ফোনের ভয়েসে ফিরে যাই
                val f = runCatching { GeminiVoice.get(ctx.applicationContext, full, v) }.getOrNull()
                if (h.cancelled) return@Thread
                if (f != null) {
                    h.inner = playSound(ctx, "file", f.absolutePath, repeat, done) { speakTts(ctx, text, repeat, done) }
                        ?: speakTts(ctx, text, repeat, done)
                } else {
                    Diag.log("reminder", "Gemini ভয়েস পাওয়া যায়নি — ফোনের ভয়েসে বাজালাম")
                    h.inner = speakTts(ctx, text, repeat, done)
                }
            }.start()
            return h
        }
        if (mode == "file") {
            val f = p.getString("rem_file", "") ?: ""
            if (java.io.File(f).exists()) {
                val h = playSound(ctx, mode, f, repeat, done) { speakTts(ctx, text, repeat, done) }
                if (h != null) return h
            }
        }
        return speakTts(ctx, text, repeat, done)
    }

    private fun playSound(ctx: Context, mode: String, file: String, times: Int, done: (() -> Unit)?, fallback: () -> Unit): Handle? {
        val h = Handle()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val uri = if (mode == "file") android.net.Uri.fromFile(java.io.File(file))
        else android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
            ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
        if (uri == null) return null
        var left = if (mode == "file") times else 1
        fun start() {
            val mp = android.media.MediaPlayer()
            h.player = mp
            try {
                mp.setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                mp.setDataSource(ctx, uri)
                mp.setOnCompletionListener {
                    runCatching { it.release() }
                    h.player = null
                    left--
                    if (left > 0 && !h.cancelled) start() else done?.invoke()
                }
                mp.setOnErrorListener { m, _, _ -> runCatching { m.release() }; h.player = null; done?.invoke(); true }
                mp.prepare()
                mp.start()
            } catch (e: Exception) {
                runCatching { mp.release() }
                h.player = null
                Diag.log("reminder", "শব্দ বাজানো যায়নি: ${e.message} — ভয়েসে ফিরলাম")
                fallback()
            }
        }
        start()
        if (mode == "beep") main.postDelayed({ if (!h.cancelled) { h.stop(); done?.invoke() } }, 7000)
        return h
    }

    private fun speakTts(ctx: Context, text: String, repeat: Int, done: (() -> Unit)?): Handle {
        val h = Handle()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var t: TextToSpeech? = null
        t = TextToSpeech(ctx.applicationContext) { st ->
            val e = t
            if (st != TextToSpeech.SUCCESS || e == null || h.cancelled) {
                runCatching { e?.shutdown() }
                done?.invoke()
                return@TextToSpeech
            }
            h.tts = e
            if (!banglaOk(e)) e.setLanguage(Locale.getDefault())
            runCatching {
                val pr = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)
                val vn = pr.getString("rem_voice", "") ?: ""
                if (vn.isNotEmpty()) e.voices?.firstOrNull { it.name == vn }?.let { e.voice = it }
                e.setSpeechRate(pr.getInt("rem_rate", 100) / 100f)
                e.setPitch(pr.getInt("rem_pitch", 100) / 100f)
            }
            runCatching {
                e.setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
            }
            e.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onError(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "r${repeat - 1}") {
                        runCatching { e.shutdown() }
                        done?.invoke()
                    }
                }
            })
            for (i in 0 until repeat) {
                e.speak(if (i == 0) "রিমাইন্ডার। $text" else text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "r$i")
            }
        }
        main.postDelayed({ runCatching { t?.shutdown() } }, 90_000)
        return h
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("id", 0L)
        val text = intent.getStringExtra("text") ?: return
        Diag.init(ctx)
        Diag.log("reminder", "অ্যালার্ম এলো: $text")
        val pending = goAsync()
        fire(ctx, id, text) { runCatching { pending.finish() } }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { pending.finish() } }, 9000)
    }

    companion object {
        /** অ্যালার্ম আর সার্ভিসের ব্যাকআপ-চেক দুটোই এটা ডাকে; একবারই বাজে */
        fun fire(ctx: Context, id: Long, text: String, done: (() -> Unit)? = null) {
            val r = Reminders.load(ctx).firstOrNull { it.id == id }
            if (r == null || r.at > System.currentTimeMillis() + 60_000) {
                Diag.log("reminder", "আগেই বেজেছে, বাদ দিলাম")
                done?.invoke(); return
            }
            Reminders.afterFire(ctx, id)
            notify(ctx, id, text)
            val svc = NovikaService.instance
            if (svc != null) {
                svc.remind(text)   // সার্ভিস চালু: বক্স + শব্দ + ভয়েস
                done?.invoke(); return
            }
            Speaker.speak(ctx, text, Speaker.repeatPref(ctx)) { done?.invoke() }
        }

        private fun notify(ctx: Context, id: Long, text: String) {
            runCatching {
                val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
                nm.createNotificationChannel(
                    android.app.NotificationChannel("reminders", "Reminders", android.app.NotificationManager.IMPORTANCE_HIGH)
                        .apply { enableVibration(true) }
                )
                val pi = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val n = android.app.Notification.Builder(ctx, "reminders")
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("⏰ Novika Reminder")
                    .setContentText(text)
                    .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
                nm.notify((id % 100000).toInt(), n)
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Reminders.rescheduleAll(ctx)
        Quiet.tick(ctx)
    }
}
