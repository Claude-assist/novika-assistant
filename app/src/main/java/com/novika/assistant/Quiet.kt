package com.novika.assistant

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * নীরব সময় (Quiet Schedule): নির্দিষ্ট সময়ে ভলিউম ০%, Do Not Disturb, চোখের আরাম ও ডিম;
 * সময় শেষে আগের অবস্থা ফিরিয়ে দেয়।
 */
object Quiet {
    data class S(
        val id: Long,
        val name: String,
        val start: Int,          // দিনের শুরু থেকে মিনিট
        val end: Int,
        val days: Int,           // বিট ০=রবি … ৬=শনি
        val enabled: Boolean,
        val vol: Boolean,        // সব ভলিউম ০%
        val dnd: Boolean,
        val eye: Boolean,        // গরম রঙের চোখের আরাম
        val dim: Int             // ডিম % (০ = বন্ধ)
    )

    const val ALL_DAYS = 0x7F
    private val STREAMS = intArrayOf(
        AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_ALARM,
        AudioManager.STREAM_MUSIC, AudioManager.STREAM_SYSTEM
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<S> {
        val out = ArrayList<S>()
        runCatching {
            val a = JSONArray(prefs(ctx).getString("quiet", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(S(o.getLong("id"), o.optString("name"), o.getInt("start"), o.getInt("end"), o.optInt("days", ALL_DAYS),
                    o.optBoolean("enabled", true), o.optBoolean("vol", true), o.optBoolean("dnd", true), o.optBoolean("eye", true), o.optInt("dim", 30)))
            }
        }
        return out
    }

    fun save(ctx: Context, list: List<S>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("start", it.start).put("end", it.end).put("days", it.days)
                .put("enabled", it.enabled).put("vol", it.vol).put("dnd", it.dnd).put("eye", it.eye).put("dim", it.dim))
        }
        prefs(ctx).edit().putString("quiet", a.toString()).apply()
        tick(ctx)
    }

    fun upsert(ctx: Context, s: S) {
        val l = load(ctx)
        val i = l.indexOfFirst { it.id == s.id }
        if (i >= 0) l[i] = s else l.add(s)
        save(ctx, l)
    }

    fun remove(ctx: Context, id: Long) = save(ctx, load(ctx).filter { it.id != id })

    fun hm(min: Int): String {
        val h = min / 60
        val m = min % 60
        val ap = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return String.format(Locale.US, "%d:%02d %s", h12, m, ap)
    }

    private val DAY_NAMES = listOf("রবি", "সোম", "মঙ্গল", "বুধ", "বৃহ", "শুক্র", "শনি")
    fun daysText(d: Int): String = if (d and ALL_DAYS == ALL_DAYS) "প্রতিদিন" else (0..6).filter { (d shr it) and 1 == 1 }.joinToString(", ") { DAY_NAMES[it] }

    fun activeAt(s: S, t: Long): Boolean {
        if (!s.enabled || s.start == s.end) return false
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val d = c.get(Calendar.DAY_OF_WEEK) - 1
        fun on(day: Int) = ((s.days shr day) and 1) == 1
        return if (s.start < s.end) on(d) && m >= s.start && m < s.end
        else (on(d) && m >= s.start) || (on((d + 6) % 7) && m < s.end)
    }

    // ---------- অবস্থা ----------

    private fun activeId(ctx: Context) = prefs(ctx).getLong("quiet_active", 0L)
    private fun isManual(ctx: Context) = prefs(ctx).getBoolean("quiet_manual", false)
    fun isApplied(ctx: Context) = activeId(ctx) != 0L

    fun policyOk(ctx: Context): Boolean =
        runCatching { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted }.getOrDefault(false)

    /** সময় অনুযায়ী প্রয়োগ বা ফেরত; অ্যালার্ম, সার্ভিসের পোল, বুট ও অ্যাপ খোলায় ডাকা হয় */
    @Synchronized
    fun tick(ctx: Context) {
        runCatching {
            Diag.init(ctx)
            val manual = isManual(ctx)
            val now = System.currentTimeMillis() + 2000
            val list = load(ctx)
            val act = list.firstOrNull { activeAt(it, now) }
            val cur = activeId(ctx)
            if (manual && cur != 0L) { scheduleNext(ctx); return }
            if (act != null) {
                if (cur == 0L) apply(ctx, act, false) else keepOverlay(ctx, act)
                if (cur != act.id) prefs(ctx).edit().putLong("quiet_active", act.id).apply()
            } else if (cur != 0L) {
                restore(ctx)
            }
            scheduleNext(ctx)
        }.onFailure { Diag.log("quiet", "ERROR ${it.message}") }
    }

    private fun keepOverlay(ctx: Context, s: S) {
        NovikaService.instance?.eyeCare(s.eye, s.dim)
    }

    /** এখনই চালু (টেস্ট/হাতে) — নিজে বন্ধ না করলে চলতে থাকে */
    fun startNow(ctx: Context, s: S) {
        if (isApplied(ctx)) restore(ctx)
        apply(ctx, s, true)
    }

    fun stopNow(ctx: Context) {
        if (isApplied(ctx)) restore(ctx)
        prefs(ctx).edit().putBoolean("quiet_manual", false).apply()
        tick(ctx)
    }

    private fun apply(ctx: Context, s: S, manual: Boolean) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val snap = JSONObject()
        runCatching {
            snap.put("ringer", am.ringerMode)
            snap.put("filter", if (policyOk(ctx)) nm.currentInterruptionFilter else 0)
            val v = JSONObject()
            STREAMS.forEach { v.put(it.toString(), am.getStreamVolume(it)) }
            snap.put("vol", v)
        }
        prefs(ctx).edit().putString("quiet_snap", snap.toString()).putLong("quiet_active", s.id).putBoolean("quiet_manual", manual).apply()
        Diag.log("quiet", "চালু: ${s.name} ${hm(s.start)}–${hm(s.end)}")
        if (s.vol) {
            STREAMS.forEach { runCatching { am.setStreamVolume(it, 0, 0) } }
        }
        if (s.dnd) {
            if (policyOk(ctx)) {
                runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE) }
            }
            runCatching { am.ringerMode = AudioManager.RINGER_MODE_SILENT }
        }
        NovikaService.instance?.eyeCare(s.eye, s.dim)
        NovikaService.instance?.flash("🌙 নীরব সময় চালু: ${s.name}")
    }

    private fun restore(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val snap = runCatching { JSONObject(prefs(ctx).getString("quiet_snap", "{}")) }.getOrDefault(JSONObject())
        Diag.log("quiet", "বন্ধ: আগের অবস্থা ফেরত")
        // আগে DND, তারপর রিংগার মোড, শেষে ভলিউম — নইলে ভলিউম বসে না
        val f = snap.optInt("filter", 0)
        if (f != 0 && policyOk(ctx)) runCatching { nm.setInterruptionFilter(f) }
        else if (policyOk(ctx)) runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
        if (snap.has("ringer")) runCatching { am.ringerMode = snap.getInt("ringer") }
        val v = snap.optJSONObject("vol")
        if (v != null) STREAMS.forEach { st -> if (v.has(st.toString())) runCatching { am.setStreamVolume(st, v.getInt(st.toString()), 0) } }
        NovikaService.instance?.eyeCare(false, 0)
        NovikaService.instance?.flash("☀ নীরব সময় শেষ — আগের অবস্থায় ফিরলো")
        prefs(ctx).edit().putLong("quiet_active", 0L).putBoolean("quiet_manual", false).remove("quiet_snap").apply()
    }

    // ---------- সীমানা-অ্যালার্ম ----------

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 7001, Intent(ctx, QuietReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun nextBoundary(list: List<S>, from: Long): Long {
        var best = Long.MAX_VALUE
        for (s in list) {
            if (!s.enabled || s.start == s.end) continue
            for (off in 0..8) {
                for (m in intArrayOf(s.start, s.end)) {
                    val c = Calendar.getInstance().apply {
                        timeInMillis = from
                        add(Calendar.DAY_OF_YEAR, off)
                        set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60)
                        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    if (c.timeInMillis > from + 500 && c.timeInMillis < best) best = c.timeInMillis
                }
            }
        }
        return best
    }

    fun scheduleNext(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching { am.cancel(pi(ctx)) }
        val t = nextBoundary(load(ctx), System.currentTimeMillis())
        if (t == Long.MAX_VALUE) return
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(t, show), pi(ctx)) }
    }
}

class QuietReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Diag.init(ctx)
        Diag.log("quiet", "সীমানা-অ্যালার্ম এলো")
        Quiet.tick(ctx)
    }
}
