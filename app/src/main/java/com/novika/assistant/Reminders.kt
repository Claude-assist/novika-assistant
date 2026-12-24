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
        runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(r.at, show), firePi(ctx, r)) }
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

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("id", 0L)
        val text = intent.getStringExtra("text") ?: return
        Reminders.afterFire(ctx, id)
        val svc = NovikaService.instance
        if (svc != null) {
            svc.remind(text)
            return
        }
        // সার্ভিস চালু না থাকলে নিজেই পড়ে শোনায়
        val pending = goAsync()
        var tts: TextToSpeech? = null
        tts = TextToSpeech(ctx.applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.language = Locale("bn", "BD")
                tts?.speak("রিমাইন্ডার। $text", TextToSpeech.QUEUE_FLUSH, null, "rem")
                tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "rem2")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tts?.shutdown(); pending.finish() }, 8000)
            } else pending.finish()
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Reminders.rescheduleAll(ctx)
    }
}
