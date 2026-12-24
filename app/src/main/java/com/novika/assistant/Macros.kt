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
        "scroll" -> if (s.a == "up") "⬆ স্ক্রল ওপরে" else "⬇ স্ক্রল নিচে"
        "wait" -> "⏳ ${s.n} সেকেন্ড অপেক্ষা"
        "type" -> "⌨ লেখো: ${s.a}"
        "say" -> "🔊 বলো: ${s.a}"
        "back" -> "⬅ পেছনে"
        "home" -> "🏠 হোম"
        "enter" -> "↵ এন্টার"
        "search" -> "🔎 সার্চ: ${s.a}"
        else -> s.t
    }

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
