package com.novika.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * অতিরিক্ত অফলাইন কমান্ড (AI/ইন্টারনেট ছাড়া): সেটিংস পেজ, তথ্য, তারিখ, নামাজের সময়, নোট, বাজার তালিকা,
 * কাজের তালিকা, খরচের খাতা, গ্রিড, কল কন্ট্রোল, মোড, ভয়েসে রিমাইন্ডার ইত্যাদি।
 * এখানে শুধু বোঝার অংশ; কাজ করার অংশ NovikaService.runEx-এ।
 */
object Extras {

    private fun ns(vararg w: String): Set<String> = w.map { Engine.norm(it).replace(" ", "") }.toSet()

    private class H(val t: List<String>) {
        val all: Set<String> = t.flatMap { Engine.forms(it) }.toSet()
        fun has(s: Set<String>) = all.any { it in s }
    }

    private fun ex(kind: String, a: String = "", n: Double = 0.0) = Engine.Cmd.Ex(kind, a, n)

    private fun after(said: String, t: List<String>, s: Int): String? {
        if (s >= t.size) return null
        val words = said.trim().split(Regex("\\s+"))
        var count = 0
        for ((i, w) in words.withIndex()) {
            if (count >= s) return words.drop(i).joinToString(" ").trim().trim(':', ',', '-').trim().takeIf { it.isNotBlank() }
            count += Engine.tokens(w).size
        }
        return t.drop(s).joinToString(" ").takeIf { it.isNotBlank() }
    }

    private val SETTINGS_WORDS = ns("সেটিংস", "সেটিং", "settings", "setting")
    private val SETTINGS = listOf(
        "defaultapps" to listOf("ডিফল্টঅ্যাপ", "defaultapp", "ডিফল্টএপ"),
        "wifi" to listOf("ওয়াইফাই", "wifi", "ওয়াইফাই"),
        "bluetooth" to listOf("ব্লুটুথ", "bluetooth", "ব্লুটুথ"),
        "hotspot" to listOf("হটস্পট", "hotspot", "টিথারিং", "tethering"),
        "battery" to listOf("ব্যাটারি", "battery"),
        "storage" to listOf("স্টোরেজ", "storage"),
        "display" to listOf("ডিসপ্লে", "display", "স্ক্রিন", "screen", "ব্রাইটনেস", "brightness"),
        "sound" to listOf("সাউন্ড", "sound", "ভলিউম", "volume", "রিংটোন", "ringtone"),
        "date" to listOf("ডেট", "তারিখ", "সময়", "date", "time"),
        "developer" to listOf("ডেভেলপার", "developer"),
        "location" to listOf("লোকেশন", "location", "জিপিএস", "gps"),
        "nfc" to listOf("এনএফসি", "nfc"),
        "airplane" to listOf("এয়ারপ্লেন", "airplane", "ফ্লাইট", "flight"),
        "accessibility" to listOf("অ্যাক্সেসিবিলিটি", "অ্যাকসেসিবিলিটি", "accessibility", "এক্সেসিবিলিটি"),
        "language" to listOf("ভাষা", "language", "ল্যাঙ্গুয়েজ"),
        "security" to listOf("সিকিউরিটি", "security", "নিরাপত্তা"),
        "privacy" to listOf("প্রাইভেসি", "privacy"),
        "notifications" to listOf("নোটিফিকেশন", "notification"),
        "data" to listOf("ডাটা", "ডেটা", "data", "নেটওয়ার্ক", "network", "সিম", "sim", "মোবাইল"),
        "apps" to listOf("অ্যাপস", "অ্যাপ", "apps", "app", "এপস")
    ).map { (k, ws) -> k to ws.map { Engine.norm(it).replace(" ", "") } }

    private val PRAYER = listOf(
        "sehri" to ns("সেহরি", "সেহরির", "সাহরি", "সাহরির", "sehri", "suhoor", "সেহেরি"),
        "iftar" to ns("ইফতার", "ইফতারের", "iftar", "ইফতারি"),
        "sunrise" to ns("সূর্যোদয়", "সূর্যোদয়ের", "sunrise", "সুর্যোদয়"),
        "sunset" to ns("সূর্যাস্ত", "সূর্যাস্তের", "sunset", "সুর্যাস্ত"),
        "fajr" to ns("ফজর", "ফজরের", "fajr", "ফযর"),
        "dhuhr" to ns("জোহর", "জোহরের", "যোহর", "যোহরের", "জুহর", "dhuhr", "zuhr", "যুহর"),
        "asr" to ns("আসর", "আসরের", "asr"),
        "maghrib" to ns("মাগরিব", "মাগরিবের", "maghrib", "মগরিব"),
        "isha" to ns("এশা", "এশার", "ইশা", "ইশার", "isha", "এশার")
    )
    private val PRAYER_ASK = ns("কখন", "কত", "সময়", "ওয়াক্ত", "ওয়াক্তের", "time", "when", "নামাজ", "নামাজের", "namaz", "salat", "prayer", "বলো", "কটায়", "কয়টায়", "কয়টা", "কটা")

    private val NOTE = ns("নোট", "নোটে", "note", "notes", "নোটগুলো", "নোটস")
    private val READ = ns("পড়ো", "পড়", "পড়ে", "শোনাও", "read", "দেখাও", "show", "list", "শুনাও", "বলো")
    private val DEL = ns("মুছো", "মুছে", "মুছুন", "ডিলিট", "delete", "remove", "মোছো", "মুছি", "clear", "খালি")
    private val ADD = ns("যোগ", "add", "রাখো", "লেখো", "লিখো", "তোলো", "লিখে", "লেখ", "তুলে")
    private val ALL = ns("সব", "all", "সবগুলো", "সবকিছু", "পুরো")
    private val LAST = ns("শেষ", "last", "শেষটা", "শেষের", "latest")
    private val SHOP = ns("বাজার", "বাজারের", "শপিং", "shopping", "কেনাকাটা", "কেনাকাটার", "grocery")
    private val LISTW = ns("তালিকা", "তালিকায়", "লিস্ট", "list", "লিস্টে", "তালিকার")
    private val TODO = ns("টুডু", "todo", "টাস্ক", "task", "tasks")
    private val KAJ = ns("কাজ", "কাজের", "কাজগুলো")
    private val EXP = ns("খরচ", "খরচা", "খরচের", "ব্যয়", "expense", "expenses", "spent", "spend", "kharcha", "খরচটা")
    private val NUMW = ns("নম্বর", "নাম্বার", "নম্বরটা", "number", "নং", "ফোন")

    private val NOTE_VERBS = ns("করো", "কর", "করুন", "লেখো", "লিখো", "রাখো", "take", "add", "save", "make", "down", "a", "this", "that", "যে", "লেখ", "লিখ")
    private val SHOP_STOP = ns("বাজার", "বাজারের", "শপিং", "shopping", "কেনাকাটা", "কেনাকাটার", "grocery", "তালিকা", "তালিকায়", "তালিকার", "লিস্ট", "লিস্টে", "list",
        "যোগ", "add", "করো", "কর", "দাও", "রাখো", "লেখো", "লিখো", "এ", "তে", "to", "the", "a", "এর", "মধ্যে", "in", "into", "আমার", "আমি", "my", "তোলো", "লিখে", "লেখ", "কাজের", "কাজ", "টুডু", "todo", "task", "টাস্ক", "আরও", "নতুন", "দিন")
    private val EXP_STOP = ns("আজ", "আজকে", "টাকা", "টাকার", "taka", "tk", "bdt", "খরচ", "খরচা", "খরচের", "ব্যয়", "expense", "spent", "spend", "হলো", "হল", "করেছি", "করলাম", "করেছি",
        "on", "for", "এ", "তে", "আমি", "আমার", "my", "i", "of", "বাবদ", "লিখো", "লেখো", "যোগ", "add", "kharcha", "হয়েছে", "গেছে", "গেল", "দিয়ে", "দিলাম", "রাখো")

    private fun nums(t: List<String>): List<Int> = t.filter { it.matches(Regex("^\\d{1,9}$")) }.map { it.toInt() }

    /** মূল পার্সার — মেলে না বা নিশ্চিত না হলে null */
    fun parse(t: List<String>, said: String): Engine.Cmd.Ex? {
        if (t.isEmpty()) return null
        val h = H(t)
        val sq = t.joinToString("")
        val ns0 = nums(t)

        // ---- ফোনের সেটিংস পেজ: "ওয়াইফাই সেটিংস"
        if (h.has(SETTINGS_WORDS) && !h.has(ns("কুইক", "quick")) && t.size <= 6) {
            for ((key, ws) in SETTINGS) if (ws.any { sq.contains(it) }) return ex("settings", key)
        }

        // ---- আবার করো
        if (t.size <= 3 && h.has(ns("আবার", "again", "repeat", "পুনরায়")) && (t.size == 1 || h.has(ns("কর", "করো", "do", "it", "বলো", "চালাও")))) return ex("again")

        // ---- মোড (রুটিন)
        if (t.size <= 6) {
            if (h.has(ns("মোড", "mode", "মুড"))) {
                if (h.has(ns("ঘুম", "ঘুমের", "ঘুমানোর", "sleep", "শোবার", "ঘুমাবার", "night"))) return ex("mode", "sleep")
                if (h.has(ns("পড়ার", "পড়া", "study", "reading", "পড়ালেখা", "পড়াশোনার"))) return ex("mode", "study")
                if (h.has(ns("বাইরে", "বাহিরে", "out", "outside", "বাইরের"))) return ex("mode", "out")
                if (h.has(ns("সাধারণ", "স্বাভাবিক"))) return ex("mode", "normal")
            }
            if (h.has(ns("বাইরে", "বাহিরে")) && h.has(ns("যাচ্ছি", "যাব", "যাই", "যাচ্ছি"))) return ex("mode", "out")
        }

        // ---- গ্রিড মোড
        if (t.size <= 4 && h.has(ns("গ্রিড", "grid", "গ্রীড"))) {
            if (h.has(ns("বন্ধ", "ক্লোজ", "close", "off", "হাইড", "hide", "লুকাও", "সরাও"))) return ex("grid_off")
            return ex("grid_on")
        }

        // ---- গ্রিডের ঘরে লং প্রেস / ডাবল ট্যাপ, সোয়াইপ, জুম
        if (t.size <= 4 && ns0.isNotEmpty() && h.has(ns("লং", "long")) && h.has(ns("প্রেস", "press"))) return ex("grid_long", n = ns0[0].toDouble())
        if (t.size <= 4 && ns0.isNotEmpty() && h.has(ns("ডাবল", "double")) && h.has(ns("ট্যাপ", "tap"))) return ex("grid_double", n = ns0[0].toDouble())
        if (t.size <= 3 && h.has(ns("সোয়াইপ", "swipe", "সোয়াইপ"))) {
            if (h.has(ns("বামে", "left", "বাম"))) return ex("swipe", "left")
            if (h.has(ns("ডানে", "right", "ডান"))) return ex("swipe", "right")
        }
        if (t.size <= 3 && h.has(ns("জুম", "zoom"))) {
            if (h.has(ns("আউট", "out"))) return ex("zoom", "out")
            if (h.has(ns("ইন", "in"))) return ex("zoom", "in")
        }

        // ---- কল কন্ট্রোল
        if (t.size <= 5 && h.has(ns("কল", "call", "ফোন", "phone"))) {
            if (h.has(ns("ধরো", "ধর", "ধরুন", "রিসিভ", "receive", "answer", "উঠাও", "তুলো", "accept", "রিসিভ"))) return ex("answer")
            if (h.has(ns("কাটো", "কাট", "কেটে", "কাটুন", "রাখো", "reject", "decline", "end", "cut", "hangup", "রিজেক্ট"))) return ex("endcall")
        }
        if (t.size <= 3 && h.has(ns("স্পিকার", "speaker", "লাউডস্পিকার"))) {
            if (h.has(ns("বন্ধ", "অফ", "off"))) return ex("speaker", "off")
            if (h.has(ns("অন", "চালু", "on", "দাও", "করো"))) return ex("speaker", "on")
        }
        if (t.size <= 4 && h.has(ns("মাইক", "mic", "microphone", "মাইক্রোফোন"))) {
            if (h.has(ns("মিউট", "mute", "বন্ধ", "off"))) return ex("mic", "mute")
            if (h.has(ns("আনমিউট", "unmute", "চালু", "অন", "on"))) return ex("mic", "unmute")
        }

        // ---- ভলিউম শতাংশে
        if (h.has(ns("ভলিউম", "volume", "ভোলিউম", "সাউন্ড"))) {
            if (ns0.isNotEmpty() && t.size <= 5 && ns0[0] in 0..100) return ex("volpct", n = ns0[0].toDouble())
            if (h.has(ns("ফুল", "full", "ম্যাক্স", "max", "সর্বোচ্চ"))) return ex("volpct", n = 100.0)
            if (h.has(ns("শূন্য", "zero", "মিউট", "mute")) && t.size <= 3) return ex("volpct", n = 0.0)
        }

        // ---- নোটিফিকেশন পড়া / উত্তর
        if (h.has(ns("নোটিফিকেশন", "notification", "notifications"))) {
            val readWord = h.has(ns("পড়া", "পড়ে", "পড়ো", "read", "শোনাও"))
            if (readWord && h.has(ns("চালু", "অন", "on", "শুরু"))) return ex("notif_on")
            if (readWord && h.has(ns("বন্ধ", "অফ", "off"))) return ex("notif_off")
            if (readWord) return ex("notif_read")
        }
        if (t.size >= 2 && t[0] in ns("উত্তর", "রিপ্লাই", "reply", "জবাব", "রিপ্লাইকরো")) {
            var s = 1
            if (t[1] in ns("দাও", "দিন", "দেও", "করো", "with", "লেখো", "বলো", "saying")) {
                while (s < t.size && t[s] in ns("দাও", "দিন", "করো", "দেও", "with", "it", "এ", "যে", "that", "লেখো", "বলো", "saying")) s++
                val txt = after(said, t, s)
                if (txt != null) return ex("reply", txt)
            }
        }

        // ---- আপডেট / ভার্সন
        if (t.size <= 5 && h.has(ns("আপডেট", "update", "নতুন"))) {
            if (h.has(ns("চেক", "check", "আছে", "খোঁজো", "দেখো", "দেখ", "খুঁজো", "কি", "কী")) && h.has(ns("আপডেট", "update", "ভার্সন", "version"))) return ex("update")
        }
        if (t.size <= 4 && h.has(ns("ভার্সন", "version", "বিল্ড", "build")) && h.has(ns("কত", "কি", "কী", "what", "কোন", "which", "বলো"))) return ex("version")

        // ---- জরুরি
        if (t.size <= 4 && h.has(ns("এসওএস", "sos", "জরুরি", "emergency", "বিপদ", "বাঁচাও"))) return ex("sos")

        // ---- রিমাইন্ডার (ভয়েসে)
        if (isRemind(said)) return ex("remind", said)

        // ---- নামাজ / সেহরি / ইফতার
        run {
            var key: String? = null
            for ((k, ws) in PRAYER) if (h.has(ws)) { key = k; break }
            if (key != null && h.has(PRAYER_ASK) && t.size <= 8) return ex("prayer", key)
            if (key == null && h.has(ns("নামাজ", "নামাজের", "namaz", "salat", "prayer", "ওয়াক্ত", "ওয়াক্তের", "আজান", "azan")) && t.size <= 6) {
                return ex("prayer", if (h.has(ns("পরের", "next", "এখন", "বাকি", "পরবর্তী"))) "next" else "all")
            }
        }

        // ---- তারিখ (বাংলা + হিজরি সহ)
        if (t.size <= 7 && (h.has(ns("তারিখ", "date", "ডেট", "হিজরি", "hijri")) ||
                (h.has(ns("আজ", "today")) && h.has(ns("বার", "দিন", "day"))) ||
                (h.has(ns("বাংলা", "bangla")) && h.has(ns("মাস", "সন", "তারিখ", "date"))))) return ex("date")

        // ---- স্টোরেজ / চার্জ / নেট
        if (t.size <= 6 && h.has(ns("স্টোরেজ", "storage", "মেমরি", "memory", "জায়গা")) && h.has(ns("কত", "খালি", "free", "বাকি", "কতটা", "space", "আছে"))) return ex("storage")
        if (t.size <= 6 && h.has(ns("চার্জ", "charging", "charge", "চার্জে")) && h.has(ns("হচ্ছে", "আছে", "is", "কি", "কী", "লাগানো", "দেওয়া", "দেয়া")) && !h.has(ns("কত", "শতাংশ", "percent"))) return ex("charging")
        if (t.size <= 6 && h.has(ns("ইন্টারনেট", "internet", "নেট", "net", "ওয়াইফাই", "wifi")) && h.has(ns("আছে", "আছি", "চলছে", "connected", "working", "সংযুক্ত", "কানেক্টেড", "কাজ"))) return ex("net")

        // ---- ফোন নম্বর বলো: "আকাশের নম্বর কত"
        if (t.size in 2..6 && h.has(NUMW) && h.has(ns("কত", "কী", "কি", "what", "বলো", "বলুন", "জানাও"))) {
            val who = t.firstOrNull { it !in ns("নম্বর", "নাম্বার", "নম্বরটা", "number", "নং", "ফোন", "কত", "কী", "কি", "what", "বলো", "বলুন", "জানাও", "এর", "র", "the", "is", "of", "my", "আমার", "টা", "কার", "whose", "whats", "what's") }
            if (who != null) return ex("number", who)
        }

        // ---- কয়েন টস / ডাইস / র‍্যান্ডম
        if (t.size <= 6) {
            if ((h.has(ns("কয়েন", "coin", "মুদ্রা")) && h.has(ns("টস", "toss", "flip", "ফ্লিপ", "ছোড়ো", "ছুড়ো", "ছুঁড়ো"))) ||
                (t.size <= 3 && h.has(ns("টস")))) return ex("coin")
            if (h.has(ns("ডাইস", "dice", "ছক্কা", "লুডু", "লুডুর", "ডাইসটা"))) return ex("dice")
            if (h.has(ns("র্যান্ডম", "র‍্যান্ডম", "random", "এলোমেলো", "ক্যান্ডম"))) {
                val a = ns0.sorted()
                return when (a.size) {
                    0 -> ex("rand", "1", 100.0)
                    1 -> ex("rand", "1", a[0].toDouble())
                    else -> ex("rand", a[0].toString(), a[1].toDouble())
                }
            }
        }

        // ---- খরচের খাতা
        if (h.has(EXP) && !h.has(ns("অ্যাপ", "এপ", "app", "কোন", "which", "করছে", "বের"))) {
            if (h.has(DEL) && h.has(LAST)) return ex("exp_del")
            if (ns0.isEmpty() || h.has(ns("কত", "মোট", "হিসাব", "total", "report", "কতটা"))) {
                val period = when {
                    h.has(ns("মাস", "মাসে", "মাসের", "month", "monthly")) -> "month"
                    h.has(ns("গতকাল", "yesterday")) -> "yesterday"
                    h.has(ns("সপ্তাহ", "সপ্তাহে", "week", "weekly")) -> "week"
                    else -> "today"
                }
                return ex("exp_total", period)
            }
            val amt = ns0[0]
            val item = t.filter { it !in EXP_STOP && !it.matches(Regex("^\\d+$")) }.joinToString(" ").ifBlank { "খরচ" }
            return ex("exp_add", item, amt.toDouble())
        }

        // ---- কাজের তালিকা (টুডু)
        if (h.has(TODO) || (h.has(KAJ) && h.has(LISTW))) {
            if (h.has(ns("হয়ে", "হয়েছে", "done", "শেষ", "complete", "সম্পন্ন")) && ns0.isNotEmpty()) return ex("todo_done", n = ns0[0].toDouble())
            if (h.has(DEL)) return ex("todo_clear")
            if (h.has(ADD)) {
                val item = t.filter { it !in SHOP_STOP }.joinToString(" ")
                if (item.isNotBlank()) return ex("todo_add", item)
            }
            return ex("todo_read")
        }

        // ---- বাজারের তালিকা
        if (h.has(SHOP) && (h.has(LISTW) || h.has(ADD) || h.has(READ) || h.has(DEL))) {
            if (h.has(DEL)) return ex("shop_clear")
            if (h.has(ADD)) {
                val item = t.filter { it !in SHOP_STOP }.joinToString(" ")
                if (item.isNotBlank()) return ex("shop_add", item)
            }
            return ex("shop_read")
        }

        // ---- সম্পাদনা: কাট / শেষ শব্দ মুছো / ক্লিপবোর্ড পড়ো
        if (t.size <= 2 && h.has(ns("কাট", "cut", "কাটো"))) return ex("cut")
        if (t.size <= 4 && h.has(LAST) && h.has(ns("শব্দ", "word", "শব্দটা")) && h.has(DEL)) return ex("delword")
        if (t.size <= 4 && h.has(ns("ক্লিপবোর্ড", "clipboard", "ক্লিপবোর্ডে")) && h.has(READ)) return ex("clip_read")

        // ---- নোট
        if (h.has(NOTE)) {
            if (h.has(DEL) && h.has(ALL)) return ex("note_clear")
            if (h.has(DEL) && h.has(LAST)) return ex("note_del")
            val ni = t.indexOfFirst { it in NOTE }
            if (ni in 0..1 && t.size > ni + 1) {
                var s = ni + 1
                while (s < t.size && t[s] in NOTE_VERBS) s++
                val headRead = t.subList(0, s).any { it in READ || it in DEL }
                val txt = after(said, t, s)
                val nextWord = t[ni + 1]
                if (txt != null && !headRead && (s > ni + 1 || (t.size >= 3 && nextWord !in READ && nextWord !in DEL))) return ex("note_add", txt)
            }
            if (h.has(READ) && t.size <= 5) return ex("note_read")
            if (t.size <= 3) return ex("note_read")
        }
        val mi = t.indexOf("মনে")
        if (mi >= 0 && mi + 1 < t.size && t[mi + 1] in ns("রাখো", "রাখ", "রাখুন")) {
            val txt = after(said, t, mi + 2)
            if (txt != null) return ex("note_add", txt)
        }
        return null
    }

    /** ডিক্টেশনে "কমা", "দাঁড়ি", "প্রশ্নবোধক", "নতুন লাইন" বললে চিহ্ন বসায় */
    fun punctuate(text: String): String {
        val w = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val sb = StringBuilder()
        fun sym(i: Int): Pair<String, Int>? {
            val a = w[i].lowercase()
            val b = w.getOrNull(i + 1)?.lowercase()
            return when {
                a == "কমা" || a == "comma" -> "," to 1
                a == "দাঁড়ি" || a == "দাড়ি" || a == "পূর্ণচ্ছেদ" -> "।" to 1
                a == "period" -> "." to 1
                a == "full" && b == "stop" -> "." to 2
                a == "প্রশ্নবোধক" -> "?" to (if (b == "চিহ্ন") 2 else 1)
                a == "question" && b == "mark" -> "?" to 2
                a == "বিস্ময়সূচক" -> "!" to (if (b == "চিহ্ন") 2 else 1)
                a == "exclamation" && b == "mark" -> "!" to 2
                (a == "নতুন" || a == "নিউ") && b == "লাইন" -> "\n" to 2
                a == "new" && b == "line" -> "\n" to 2
                else -> null
            }
        }
        var i = 0
        while (i < w.size) {
            val sy = sym(i)
            if (sy != null) {
                while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
                sb.append(sy.first)
                if (sy.first != "\n") sb.append(' ')
                i += sy.second
            } else {
                if (sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n') sb.append(' ')
                sb.append(w[i]); i++
            }
        }
        return sb.toString().trim()
    }

    // ------------------------------------------------------------------ ভয়েসে রিমাইন্ডার

    data class Remind(val at: Long, val text: String)

    private val RM_MIN = ns("মিনিট", "মিনিটে", "মিনিটের", "minute", "minutes", "min", "mins", "মিনিটেই")
    private val RM_HOUR = ns("ঘণ্টা", "ঘন্টা", "ঘণ্টায়", "ঘন্টায়", "ঘণ্টার", "ঘন্টার", "hour", "hours", "hr", "hrs")
    private val RM_SEC = ns("সেকেন্ড", "সেকেন্ডে", "second", "seconds", "sec", "secs")
    private val RM_DAY = ns("দিন", "দিনে", "day", "days")
    private val RM_SUFFIX = listOf("ঘটিকায়", "টায়", "টার", "বাজে", "টা", "am", "pm").map { Engine.norm(it) }
    private val RM_PERIOD = ns("সকাল", "সকালে", "ভোর", "ভোরে", "দুপুর", "দুপুরে", "বিকাল", "বিকেল", "বিকালে", "বিকেলে", "সন্ধ্যা", "সন্ধ্যায়", "রাত", "রাতে", "রাতের",
        "morning", "afternoon", "evening", "night", "tonight", "am", "pm")
    private val RM_DAYW = ns("কাল", "আগামীকাল", "tomorrow", "পরশু", "পরশুদিন", "আজ", "আজকে", "today")
    private val RM_WORDS = ns("মনে", "করিয়ে", "করাও", "করিও", "করাবে", "দাও", "দিও", "দিন", "আমাকে", "আমায়", "আমার", "নোভিকা", "novika", "remind", "me", "to", "in", "after",
        "at", "on", "reminder", "রিমাইন্ডার", "সেট", "করো", "কর", "যে", "that", "একটা", "please", "প্লিজ", "পরে", "later", "থেকে", "এ", "তে", "আমি", "set", "a", "for", "about", "of", "about")

    private fun asciiDigits(s: String) = s.map { if (it in '০'..'৯') '0' + (it - '০') else it }.joinToString("")

    /**
     * "৫ মিনিট পরে মনে করিয়ে দাও চুলা বন্ধ করতে" / "কাল সকাল ৮টায় মনে করিয়ে দাও ওষুধ খেতে" /
     * "remind me in 10 minutes to call mom" → (সময়, লেখা)। বোঝা না গেলে null।
     */
    fun isRemind(said: String): Boolean {
        val tAll = Engine.tokens(asciiDigits(said).lowercase())
        return tAll.any { it == "remind" || it == "reminder" || it == Engine.norm("রিমাইন্ডার") } ||
            (tAll.contains("মনে") && tAll.any { it.startsWith(Engine.norm("করিয়ে")) || it.startsWith(Engine.norm("করাও")) || it.startsWith(Engine.norm("করিও")) || it.startsWith(Engine.norm("করাবে")) })
    }

    fun remind(said: String, now: Long): Remind? {
        val s0 = asciiDigits(said).lowercase()
        if (!isRemind(said)) return null

        // ১২:৩০ ধরনের সময় আগে বের করে মুছে ফেলি
        var clockH = -1
        var clockM = 0
        var s = s0
        Regex("(\\d{1,2})\\s*:\\s*(\\d{2})").find(s)?.let {
            clockH = it.groupValues[1].toInt(); clockM = it.groupValues[2].toInt()
            s = s.replaceRange(it.range, " ")
        }
        val t = Engine.tokens(s)
        val used = BooleanArray(t.size)
        var delta = -1L

        fun numAt(i: Int): Int? = t.getOrNull(i)?.takeIf { it.matches(Regex("^\\d{1,6}$")) }?.toInt()
            ?: t.getOrNull(i)?.let { Engine.numberFrom(listOf(it)) }

        for (i in t.indices) {
            val unit = t.getOrNull(i + 1) ?: break
            val word = t[i]
            var n: Long? = null
            if (word == Engine.norm("আধ") || word == Engine.norm("আধা") || word == "half") n = -1L
            else if (word == Engine.norm("দেড়") || word == Engine.norm("দেড")) n = -2L
            else numAt(i)?.let { n = it.toLong() }
            if (n == null) continue
            val ms = when {
                unit in RM_MIN -> 60_000L
                unit in RM_HOUR -> 3_600_000L
                unit in RM_SEC -> 1_000L
                unit in RM_DAY -> 86_400_000L
                else -> continue
            }
            delta = when (n) { -1L -> ms / 2; -2L -> ms * 3 / 2; else -> n!! * ms }
            used[i] = true; used[i + 1] = true
            break
        }

        var at = -1L
        if (delta > 0) at = now + delta
        else {
            var dayOff = -1
            var period: String? = null
            for ((i, w) in t.withIndex()) {
                if (w in RM_DAYW) {
                    dayOff = when (w) {
                        in ns("কাল", "আগামীকাল", "tomorrow") -> 1
                        in ns("পরশু", "পরশুদিন") -> 2
                        else -> 0
                    }
                    used[i] = true
                } else if (w in RM_PERIOD) {
                    if (period == null) period = w
                    used[i] = true
                }
            }
            var hour = clockH
            var minute = clockM
            if (hour < 0) {
                for (i in t.indices) {
                    val w = t[i]
                    var num: Int? = null
                    var cons = 1
                    val sf = RM_SUFFIX.firstOrNull { w.endsWith(it) && w.length > it.length && w.removeSuffix(it).matches(Regex("^\\d{1,2}$")) }
                    if (sf != null) { num = w.removeSuffix(sf).toInt(); if (sf == "pm" || sf == "am") period = sf }
                    else if (w.matches(Regex("^\\d{1,2}$")) && (t.getOrNull(i + 1) in RM_SUFFIX.toSet() || (i > 0 && t[i - 1] in RM_PERIOD))) { num = w.toInt(); cons = if (t.getOrNull(i + 1) in RM_SUFFIX.toSet()) 2 else 1 }
                    if (num != null && num in 0..24) {
                        hour = num
                        for (k in 0 until cons) used[i + k] = true
                        // "৮টা ৩০ মিনিটে" / "৮টা ৩০"
                        val m = t.getOrNull(i + cons)?.takeIf { it.matches(Regex("^\\d{1,2}$")) }?.toInt()
                        if (m != null && m in 0..59) {
                            minute = m; used[i + cons] = true
                            if (t.getOrNull(i + cons + 1) in RM_MIN) used[i + cons + 1] = true
                        }
                        break
                    }
                }
            }
            if (hour < 0) return null
            val pm = period in ns("pm", "বিকাল", "বিকেল", "বিকালে", "বিকেলে", "সন্ধ্যা", "সন্ধ্যায়", "afternoon", "evening", "দুপুর", "দুপুরে")
            val night = period in ns("রাত", "রাতে", "রাতের", "night", "tonight")
            if (period != null) {
                when {
                    night -> hour = if (hour == 12) 0 else if (hour in 6..11) hour + 12 else hour
                    pm -> if (hour < 12) hour = if (period in ns("দুপুর", "দুপুরে") && hour in 10..11) hour else hour + 12
                    else -> if (hour == 12) hour = 0
                }
            }
            val cal = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            cal.set(Calendar.HOUR_OF_DAY, hour % 24); cal.set(Calendar.MINUTE, minute)
            if (dayOff > 0) cal.add(Calendar.DAY_OF_YEAR, dayOff)
            if (cal.timeInMillis <= now) {
                // কোনো দিন বলা না থাকলে: আগে ১২ ঘণ্টা পরেরটা (৮টা → রাত ৮টা), তারপর পরের দিন
                if (dayOff < 0 && period == null && hour in 1..11) {
                    val alt = Calendar.getInstance().apply { timeInMillis = cal.timeInMillis; add(Calendar.HOUR_OF_DAY, 12) }
                    cal.timeInMillis = if (alt.timeInMillis > now) alt.timeInMillis else cal.timeInMillis + 86_400_000L
                } else cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            at = cal.timeInMillis
        }
        val text = t.filterIndexed { i, w -> !used[i] && w !in RM_WORDS }.joinToString(" ").trim()
        return Remind(at, text.ifBlank { "সময় হয়েছে" })
    }
}

/** নোট, তালিকা ও খরচের স্থানীয় সংরক্ষণ (ফোনের ভেতরেই, JSON) */
object Stores {
    data class Item(val text: String, val ts: Long, val amt: Double = 0.0, val done: Boolean = false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE)

    fun load(ctx: Context, key: String): MutableList<Item> {
        val out = ArrayList<Item>()
        runCatching {
            val arr = JSONArray(prefs(ctx).getString("store_$key", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Item(o.getString("t"), o.optLong("ts"), o.optDouble("a", 0.0), o.optBoolean("d", false)))
            }
        }
        return out
    }

    fun save(ctx: Context, key: String, list: List<Item>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("t", it.text).put("ts", it.ts).put("a", it.amt).put("d", it.done)) }
        prefs(ctx).edit().putString("store_$key", arr.toString()).apply()
    }

    fun add(ctx: Context, key: String, item: Item) {
        val l = load(ctx, key); l.add(item); save(ctx, key, l)
    }

    /** [from, to) সময়ের মধ্যে খরচের যোগফল */
    fun sum(list: List<Item>, from: Long, to: Long): Double = list.filter { it.ts in from until to }.sumOf { it.amt }

    fun startOfDay(now: Long, plusDays: Int = 0): Long {
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        c.add(Calendar.DAY_OF_YEAR, plusDays)
        return c.timeInMillis
    }

    fun startOfMonth(now: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = startOfDay(now); set(Calendar.DAY_OF_MONTH, 1) }
        return c.timeInMillis
    }
}
