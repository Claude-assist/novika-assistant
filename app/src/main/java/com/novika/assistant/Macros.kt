package com.novika.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** নিজের বানানো অ্যাকশন (Macro): ট্রিগার বাক্য + ধাপের তালিকা */
object Macros {
    data class Step(val t: String, val a: String = "", val b: String = "", val n: Int = 0, val x: Int = 0, val y: Int = 0)
    data class Macro(val id: Long, val name: String, val trigger: String, val steps: List<Step>)

    fun describe(s: Step): String = when (s.t) {
        "app" -> "📱 অ্যাপ খোলো: ${s.b.ifBlank { s.a }}"
        "chat" -> "💬 ${if (s.a == "messenger") "Messenger" else "WhatsApp"} চ্যাট খোলো: ${s.b}"
        "click" -> "👆 ক্লিক: ${s.a.ifBlank { "(${s.x}, ${s.y})" }}"
        "tap" -> "👆 এলিমেন্ট ট্যাপ: ${s.a.ifBlank { "(নামহীন)" }}"
        "scroll" -> if (s.a == "up") "⬆ স্ক্রল ওপরে" else "⬇ স্ক্রল নিচে"
        "wait" -> "⏳ ${s.n} সেকেন্ড অপেক্ষা"
        "type" -> "⌨ লেখো: ${s.a}"
        "say" -> "🔊 বলো: ${s.a}"
        "back" -> "⬅ পেছনে"
        "home" -> "🏠 হোম"
        "enter" -> "↵ এন্টার"
        "search" -> "🔎 সার্চ: ${s.a}"
        "gesture" -> {
            val pts = gesturePoints(s.a)
            if (pts.isEmpty()) "✋ টাচ" else {
                val f = pts.first(); val l = pts.last()
                val dist = Math.hypot((l.first - f.first).toDouble(), (l.second - f.second).toDouble())
                val delay = s.b.toLongOrNull() ?: 0L
                val core = if (dist < 30 && s.n < 500) "👆 ট্যাপ (${f.first.toInt()}, ${f.second.toInt()})"
                else if (dist < 30) "👆 লং-প্রেস (${f.first.toInt()}, ${f.second.toInt()}) ${s.n}ms"
                else "✋ সোয়াইপ (${f.first.toInt()}, ${f.second.toInt()}) → (${l.first.toInt()}, ${l.second.toInt()}) ${s.n}ms"
                core + " · ⏱ ${delay}ms পরে"
            }
        }
        else -> s.t
    }

    /** "x:y:t|x:y:t" → বিন্দুর তালিকা */
    fun gesturePoints(a: String): List<Triple<Float, Float, Long>> =
        a.split("|").mapNotNull {
            val p = it.split(":")
            if (p.size < 3) null else Triple(p[0].toFloatOrNull() ?: return@mapNotNull null, p[1].toFloatOrNull() ?: return@mapNotNull null, p[2].toLongOrNull() ?: 0L)
        }

    fun encodePoints(pts: List<Triple<Float, Float, Long>>): String =
        pts.joinToString("|") { "${it.first.toInt()}:${it.second.toInt()}:${it.third}" }

    fun stepToJson(s: Step): JSONObject = JSONObject().put("t", s.t).put("a", s.a).put("b", s.b).put("n", s.n).put("x", s.x).put("y", s.y)

    fun stepFromJson(o: JSONObject) = Step(o.optString("t"), o.optString("a"), o.optString("b"), o.optInt("n"), o.optInt("x"), o.optInt("y"))

    fun stepsToJson(list: List<Step>): String = JSONArray().also { arr -> list.forEach { arr.put(stepToJson(it)) } }.toString()

    fun stepsFromJson(s: String?): List<Step> {
        val out = ArrayList<Step>()
        runCatching {
            val arr = JSONArray(s ?: "[]")
            for (i in 0 until arr.length()) out.add(stepFromJson(arr.getJSONObject(i)))
        }
        return out
    }

    fun toJson(m: Macro): JSONObject =
        JSONObject().put("id", m.id).put("name", m.name).put("trigger", m.trigger).put("steps", JSONArray(stepsToJson(m.steps)))

    fun fromJson(o: JSONObject): Macro =
        Macro(o.optLong("id"), o.optString("name"), o.optString("trigger"), stepsFromJson(o.optJSONArray("steps")?.toString()))

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<Macro> {
        val out = ArrayList<Macro>()
        runCatching {
            val arr = JSONArray(prefs(ctx).getString("macros", "[]"))
            for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
        }
        return out
    }

    fun save(ctx: Context, list: List<Macro>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs(ctx).edit().putString("macros", arr.toString()).apply()
    }

    /** সেরা মিল (≥৫০% শব্দ) — স্কোরসহ */
    fun match(ctx: Context, alts: List<String>): Pair<Macro, Double>? {
        var best: Macro? = null
        var bs = 0.0
        for (m in load(ctx)) {
            if (m.trigger.isBlank() || m.steps.isEmpty()) continue
            for (said in alts) {
                val s = QA.score(m.trigger, said)
                if (s > bs) { bs = s; best = m }
            }
        }
        return if (best != null && bs >= 0.5) best to bs else null
    }
}
