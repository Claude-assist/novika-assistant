package com.novika.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** নিজের প্রশ্ন-উত্তর ডাটাবেজ। ≥৫০% শব্দ মিললে উত্তর দেয়। */
object QA {
    data class Item(val q: String, val a: String)

    fun load(ctx: Context): MutableList<Item> {
        val out = ArrayList<Item>()
        runCatching {
            val arr = JSONArray(ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).getString("qa", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Item(o.getString("q"), o.getString("a")))
            }
        }
        return out
    }

    fun save(ctx: Context, list: List<Item>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("q", it.q).put("a", it.a)) }
        ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).edit().putString("qa", arr.toString()).apply()
    }

    private fun keys(text: String): List<Set<String>> =
        Engine.tokens(text).map { tok ->
            val set = Engine.forms(tok).toMutableSet()
            val sk = Engine.skeleton(tok)
            if (sk.length >= 3) set.add("sk:$sk")
            set.toSet()
        }

    /** 0.0..1.0 — মিলে যাওয়া শব্দ ÷ দুই বাক্যের বড়টির শব্দসংখ্যা */
    fun score(stored: String, said: String): Double {
        val a = keys(stored)
        val b = keys(said)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val used = BooleanArray(b.size)
        var common = 0
        for (ka in a) {
            val j = b.indices.firstOrNull { !used[it] && b[it].any { x -> x in ka } } ?: continue
            used[j] = true
            common++
        }
        return common.toDouble() / maxOf(a.size, b.size)
    }

    fun match(ctx: Context, alts: List<String>): Item? = matchScore(ctx, alts)?.first

    fun matchScore(ctx: Context, alts: List<String>): Pair<Item, Double>? {
        val list = load(ctx)
        if (list.isEmpty()) return null
        var best: Item? = null
        var bs = 0.0
        for (said in alts) for (it in list) {
            val s = score(it.q, said)
            if (s > bs) { bs = s; best = it }
        }
        return if (best != null && bs >= 0.5) best to bs else null
    }
}
