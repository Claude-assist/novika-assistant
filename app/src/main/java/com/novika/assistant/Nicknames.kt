package com.novika.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import org.json.JSONArray
import org.json.JSONObject

/**
 * ডাকনাম: কন্টাক্ট থেকে একজনকে বেছে তাকে "Cat", "ক্যাট", "মা" ইত্যাদি নাম দেওয়া যায়।
 * ভয়েসে ওই নাম বললে সরাসরি সেই কন্টাক্টের নম্বরে কল/মেসেজ যায় — চ্যাট খোঁজার ঝামেলা থাকে না।
 */
object Nicknames {
    data class N(val nick: String, val name: String, val number: String)
    data class Contact(val name: String, val number: String, val names: List<String> = listOf(name))

    private const val KEY = "nicks"

    fun load(ctx: Context): MutableList<N> {
        val out = ArrayList<N>()
        runCatching {
            val arr = JSONArray(ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).getString(KEY, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(N(o.getString("nick"), o.getString("name"), o.getString("number")))
            }
        }
        return out
    }

    fun save(ctx: Context, list: List<N>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("nick", it.nick).put("name", it.name).put("number", it.number)) }
        ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** একই ডাকনাম আবার দিলে আগেরটা বদলে যায় */
    fun add(ctx: Context, nick: String, name: String, number: String) {
        val list = load(ctx)
        list.removeAll { Engine.norm(it.nick) == Engine.norm(nick) }
        list.add(N(nick.trim(), name, number))
        save(ctx, list)
    }

    fun remove(ctx: Context, index: Int) {
        val list = load(ctx)
        if (index in list.indices) { list.removeAt(index); save(ctx, list) }
    }

    /** 0..100 — বলা নাম আর ডাকনামের মিল */
    fun score(nick: String, said: String): Int {
        val a = Engine.norm(nick)
        val b = Engine.norm(said)
        if (a.isEmpty() || b.isEmpty()) return 0
        if (a == b) return 100
        if (a.replace(" ", "") == b.replace(" ", "")) return 98
        val sa = Engine.skeleton(nick)
        val sb = Engine.skeleton(said)
        if (sa.length >= 2 && sa == sb) return 90
        if (sa.length >= 4 && sb.length >= 4 && Engine.lev(sa, sb) <= 1) return 72
        // "ক্যাটকে" / "catকে" — বিভক্তি বাদ দিয়ে
        for (f in Engine.forms(b.replace(" ", ""))) {
            if (f != b && (f == a || (Engine.skeleton(f).let { it.length >= 2 && it == sa }))) return 88
        }
        return 0
    }

    fun find(list: List<N>, who: String): N? {
        var best: N? = null
        var bs = 0
        for (n in list) {
            val s = score(n.nick, who)
            if (s > bs) { bs = s; best = n }
        }
        return if (bs >= 70) best else null
    }

    fun find(ctx: Context, who: String): N? = find(load(ctx), who)

    /** +8801712345678 / 01712-345678 → 1712345678 (শেষ ১০ সংখ্যা) — একই নম্বর চেনার জন্য */
    fun normNum(number: String): String {
        val d = number.filter { it.isDigit() }
        return if (d.length > 10) d.takeLast(10) else d
    }

    /** একই নম্বরের সব ডাকনাম একসাথে */
    fun groups(list: List<N>): List<List<N>> {
        val m = LinkedHashMap<String, MutableList<N>>()
        for (n in list) m.getOrPut(normNum(n.number)) { ArrayList() }.add(n)
        return m.values.toList()
    }

    fun byNumber(list: List<N>, number: String): List<N> = list.filter { normNum(it.number) == normNum(number) }

    fun rename(ctx: Context, old: String, new: String) {
        val list = load(ctx)
        val i = list.indexOfFirst { it.nick == old }
        if (i < 0 || new.isBlank()) return
        val o = list[i]
        list.removeAll { Engine.norm(it.nick) == Engine.norm(new) && it.nick != old }
        val j = list.indexOfFirst { it.nick == old }
        if (j >= 0) list[j] = o.copy(nick = new.trim())
        save(ctx, list)
    }

    fun removeNick(ctx: Context, nick: String) {
        save(ctx, load(ctx).filter { it.nick != nick })
    }

    /** ফোনের সব কন্টাক্ট (নাম+নম্বর), নাম অনুযায়ী সাজানো */
    fun contacts(ctx: Context): List<Contact> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val out = ArrayList<Contact>()
        runCatching {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val num = c.getString(1) ?: continue
                    out.add(Contact(name, num))
                }
            }
        }
        // একই নম্বর ভিন্ন নামে সেভ থাকলে একটাই এন্ট্রি, নামগুলো পাশাপাশি
        val byNum = LinkedHashMap<String, MutableList<Contact>>()
        for (c in out) byNum.getOrPut(normNum(c.number)) { ArrayList() }.add(c)
        return byNum.values.map { g ->
            val names = g.map { it.name }.distinct()
            Contact(names.joinToString(" / "), g.first().number, names)
        }
    }
}
