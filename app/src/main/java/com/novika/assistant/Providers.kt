package com.novika.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** একটি AI প্রোভাইডার (Gemini বা OpenAI-সামঞ্জস্যপূর্ণ যেকোনো: Groq, Cerebras, OpenRouter, Mistral…) */
data class Provider(
    val id: String,
    val name: String,
    val type: String,        // "gemini" | "openai"
    val baseUrl: String,
    val model: String,
    val key: String,
    val enabled: Boolean = true
)

object Providers {

    class Preset(val name: String, val type: String, val baseUrl: String, val model: String)

    val PRESETS = listOf(
        Preset("Gemini", "gemini", "", "gemini-3-flash-preview"),
        Preset("Groq", "openai", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
        Preset("Cerebras", "openai", "https://api.cerebras.ai/v1", "llama-3.3-70b"),
        Preset("OpenRouter", "openai", "https://openrouter.ai/api/v1", "openai/gpt-oss-120b:free"),
        Preset("Mistral", "openai", "https://api.mistral.ai/v1", "mistral-small-latest"),
        Preset("কাস্টম (OpenAI-সামঞ্জস্যপূর্ণ)", "openai", "https://", "")
    )

    private fun prefs(c: Context) = c.getSharedPreferences("novika", Context.MODE_PRIVATE)

    fun newId() = UUID.randomUUID().toString().take(8)

    fun load(c: Context): MutableList<Provider> {
        val p = prefs(c)
        val out = ArrayList<Provider>()
        val raw = p.getString("providers", null)
        if (raw != null) {
            val a = JSONArray(raw)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Provider(
                    o.optString("id", newId()), o.optString("name"), o.optString("type", "openai"),
                    o.optString("baseUrl"), o.optString("model"), o.optString("key"), o.optBoolean("enabled", true)
                ))
            }
        } else {
            // পুরোনো ভার্সনের একক Gemini key থাকলে সেটাই প্রথম প্রোভাইডার
            val old = p.getString("key", "") ?: ""
            if (old.isNotBlank()) out.add(Provider(newId(), "Gemini", "gemini", "", PRESETS[0].model, old))
        }
        return out
    }

    fun save(c: Context, list: List<Provider>) {
        val a = JSONArray()
        for (p in list) a.put(JSONObject()
            .put("id", p.id).put("name", p.name).put("type", p.type).put("baseUrl", p.baseUrl)
            .put("model", p.model).put("key", p.key).put("enabled", p.enabled))
        prefs(c).edit().putString("providers", a.toString()).apply()
    }

    /** চালু ও key আছে, এমন প্রোভাইডার — তালিকার ক্রমই অগ্রাধিকার */
    fun active(c: Context): List<Provider> = load(c).filter { it.enabled && it.key.isNotBlank() }

    private fun day() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    /** আজ এই প্রোভাইডারে কতগুলো অনুরোধ পাঠানো হয়েছে (ফ্রি লিমিট বোঝার জন্য) */
    fun usageToday(c: Context, id: String): Int = prefs(c).getInt("use_${id}_${day()}", 0)

    /** ফ্রি লিমিট (429) পেলে আজকের জন্য চিহ্ন রাখি — অ্যাপে দেখানো হয় */
    fun markLimited(c: Context, id: String) { prefs(c).edit().putLong("lim_$id", System.currentTimeMillis()).apply() }

    fun clearLimited(c: Context, id: String) { if (prefs(c).contains("lim_$id")) prefs(c).edit().remove("lim_$id").apply() }

    /** আজ লিমিট খেয়েছে কি? হ্যাঁ হলে কখন (millis), না হলে 0 */
    fun limitedAt(c: Context, id: String): Long {
        val t = prefs(c).getLong("lim_$id", 0L)
        if (t == 0L) return 0L
        val f = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        return if (f.format(java.util.Date(t)) == day()) t else 0L
    }

    fun bump(c: Context, id: String) {
        val k = "use_${id}_${day()}"
        prefs(c).edit().putInt(k, prefs(c).getInt(k, 0) + 1).apply()
    }
}
