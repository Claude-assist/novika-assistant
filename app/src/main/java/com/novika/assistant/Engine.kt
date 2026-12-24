package com.novika.assistant

import java.text.Normalizer

/**
 * AI ছাড়া কমান্ড বোঝার ইঞ্জিন (সম্পূর্ণ অফলাইন, পিওর কোটলিন)।
 *  • বাংলা/ইংরেজি শব্দভান্ডার + অ্যাপের নামের তালিকা
 *  • "ধ্বনি-কাঠামো" (skeleton) দিয়ে বাংলা ↔ ইংরেজি মেলানো: ফেসবুক ≈ Facebook, পাঠাও ≈ Pathao, সেন্ড ≈ Send
 */
object Engine {

    sealed class Cmd {
        object Stop : Cmd()
        data class Local(val a: Commands.Local) : Cmd()
        data class Tile(val tile: Commands.Tile, val want: Boolean?) : Cmd()
        data class Timer(val seconds: Int) : Cmd()
        data class Alarm(val hour: Int, val minute: Int) : Cmd()
        data class OpenApp(val app: Commands.App) : Cmd()
        data class Click(val target: String) : Cmd()
        data class ClickNumber(val n: Int) : Cmd()
        object ShowNumbers : Cmd()
        object HideNumbers : Cmd()
        data class Search(val query: String, val app: Commands.App?) : Cmd()
        data class Play(val title: String, val app: Commands.App?) : Cmd()
        data class Type(val text: String) : Cmd()
        object Clear : Cmd()
        object Copy : Cmd()
        object Paste : Cmd()
        object SelectAll : Cmd()
        object Enter : Cmd()
        data class Media(val key: String) : Cmd()
        data class Call(val who: String) : Cmd()
        data class Message(val who: String, val text: String, val sms: Boolean) : Cmd()
        data class Web(val query: String) : Cmd()
        data class Navigate(val place: String) : Cmd()
        data class Brightness(val deltaPct: Int, val absPct: Int?) : Cmd()
        data class Ringer(val mode: String) : Cmd()
        data class Info(val text: String) : Cmd()
    }

    // ------------------------------------------------------------------ নরমালাইজ

    fun norm(text: String): String {
        val n = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()
            .replace("\u200c", "").replace("\u200d", "").replace("-", "")
        val sb = StringBuilder()
        for (ch in n) {
            val type = Character.getType(ch)
            sb.append(
                when {
                    ch in '০'..'৯' -> '0' + (ch - '০')
                    ch.isLetterOrDigit() -> ch
                    type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() -> ch
                    else -> ' '
                }
            )
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun tokens(text: String): List<String> = norm(text).split(" ").filter { it.isNotEmpty() }

    private fun squash(text: String) = norm(text).replace(" ", "")

    private val SUFFIXES = listOf("গুলোতে", "গুলো", "দের", "তে", "কে", "ের", "র", "এ", "ে", "য়", "টা", "টি", "ও")

    /** বিভক্তি সরানো রূপগুলো: ইউটিউবে → ইউটিউব */
    fun forms(tok: String): List<String> {
        val out = arrayListOf(tok)
        for (s in SUFFIXES) if (tok.endsWith(s) && tok.length - s.length >= 2) out.add(tok.removeSuffix(s))
        return out.distinct()
    }

    // ------------------------------------------------------------------ ধ্বনি-কাঠামো

    private val BN = mapOf(
        'ক' to "k", 'খ' to "k", 'গ' to "g", 'ঘ' to "g", 'ঙ' to "n",
        'চ' to "c", 'ছ' to "c", 'জ' to "j", 'ঝ' to "j", 'ঞ' to "n",
        'ট' to "t", 'ঠ' to "t", 'ড' to "d", 'ঢ' to "d", 'ণ' to "n",
        'ত' to "t", 'থ' to "t", 'দ' to "d", 'ধ' to "d", 'ন' to "n",
        'প' to "p", 'ফ' to "f", 'ব' to "b", 'ভ' to "b", 'ম' to "m",
        'য' to "j", 'র' to "r", 'ল' to "l", 'শ' to "s", 'ষ' to "s", 'স' to "s",
        'ং' to "n", 'ৎ' to "t"
    )

    private fun latin(s: String): String {
        val x = s.replace("ph", "f").replace("ck", "k").replace("ch", "C").replace("sh", "s")
            .replace("kh", "k").replace("gh", "g").replace("th", "t").replace("dh", "d").replace("bh", "b")
        val sb = StringBuilder()
        for ((i, ch) in x.withIndex()) {
            val next = x.getOrNull(i + 1)
            when (ch) {
                'C' -> sb.append("c")
                'c' -> sb.append(if (next != null && next in "eiy") "s" else "k")
                'q' -> sb.append("k")
                'x' -> sb.append("ks")
                'z' -> sb.append("j")
                'v' -> sb.append("b")
                'k', 'g', 'j', 't', 'd', 'n', 'p', 'f', 'b', 'm', 'r', 'l', 's' -> sb.append(ch)
                else -> {}
            }
        }
        return sb.toString()
    }

    /** শুধু ব্যঞ্জনের ধ্বনি-কাঠামো: ফেসবুক, Facebook → "fsbk" */
    fun skeleton(text: String): String {
        val n = squash(text)
        val sb = StringBuilder()
        var i = 0
        while (i < n.length) {
            val ch = n[i]
            if (ch in '\u0980'..'\u09FF') {
                val next = n.getOrNull(i + 1)
                val m: String? = when {
                    ch == 'য' && i > 0 && n[i - 1] == '্' -> ""

                    (ch == 'ড' || ch == 'ঢ') && next == '\u09BC' -> { i++; "r" }
                    ch == 'য' && next == '\u09BC' -> { i++; "" }
                    else -> BN[ch]
                }
                if (m != null) sb.append(m)
                i++
            } else {
                var j = i
                while (j < n.length && n[j] !in '\u0980'..'\u09FF') j++
                sb.append(latin(n.substring(i, j)))
                i = j
            }
        }
        val out = StringBuilder()
        for (c in sb) if (out.isEmpty() || out.last() != c) out.append(c)
        return out.toString()
    }

    fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    // ------------------------------------------------------------------ অ্যাপের তালিকা

    class AppEntry(val keys: List<String>, val labels: List<String>, val pkgs: List<String> = emptyList())

    val APPS = listOf(
        AppEntry(listOf("ফেসবুক", "facebook", "fb"), listOf("facebook"), listOf("com.facebook.katana", "com.facebook.lite")),
        AppEntry(listOf("মেসেঞ্জার", "messenger"), listOf("messenger"), listOf("com.facebook.orca", "com.facebook.mlite")),
        AppEntry(listOf("হোয়াটসঅ্যাপ", "হোয়াটসএপ", "whatsapp"), listOf("whatsapp"), listOf("com.whatsapp", "com.whatsapp.w4b")),
        AppEntry(listOf("ইউটিউবমিউজিক", "youtubemusic"), listOf("youtube music"), listOf("com.google.android.apps.youtube.music")),
        AppEntry(listOf("ইউটিউব", "youtube"), listOf("youtube"), listOf("com.google.android.youtube")),
        AppEntry(listOf("ক্রোম", "chrome", "ব্রাউজার", "browser"), listOf("chrome", "browser"), listOf("com.android.chrome")),
        AppEntry(listOf("জিমেইল", "gmail", "ইমেইল", "email"), listOf("gmail", "email"), listOf("com.google.android.gm")),
        AppEntry(listOf("গুগলম্যাপ", "ম্যাপ", "ম্যাপস", "maps", "googlemaps"), listOf("maps"), listOf("com.google.android.apps.maps")),
        AppEntry(listOf("প্লেস্টোর", "playstore"), listOf("play store"), listOf("com.android.vending")),
        AppEntry(listOf("ফটোস", "গুগলফটো", "photos"), listOf("photos"), listOf("com.google.android.apps.photos")),
        AppEntry(listOf("ড্রাইভ", "drive"), listOf("drive"), listOf("com.google.android.apps.docs")),
        AppEntry(listOf("মিট", "meet", "গুগলমিট"), listOf("meet"), listOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings")),
        AppEntry(listOf("ট্রান্সলেট", "translate", "গুগলট্রান্সলেট"), listOf("translate"), listOf("com.google.android.apps.translate")),
        AppEntry(listOf("ক্যালেন্ডার", "calendar"), listOf("calendar"), listOf("com.google.android.calendar")),
        AppEntry(listOf("ঘড়ি", "ক্লক", "clock", "অ্যালার্ম"), listOf("clock"), listOf("com.google.android.deskclock")),
        AppEntry(listOf("ক্যালকুলেটর", "calculator"), listOf("calculator")),
        AppEntry(listOf("ক্যামেরা", "camera"), listOf("camera")),
        AppEntry(listOf("গ্যালারি", "গ্যালারী", "gallery"), listOf("gallery", "photos")),
        AppEntry(listOf("কন্টাক্টস", "কনট্যাক্টস", "কন্টাক্ট", "কনটাক্ট", "contacts", "contact"), listOf("contacts"), listOf("com.google.android.contacts")),
        AppEntry(listOf("ফোন", "ডায়ালার", "phone", "dialer"), listOf("phone", "dialer"), listOf("com.google.android.dialer")),
        AppEntry(listOf("মেসেজ", "এসএমএস", "messages", "sms", "মেসেজেস"), listOf("messages", "messaging"), listOf("com.google.android.apps.messaging")),
        AppEntry(listOf("ফাইল", "ফাইলস", "ফাইলম্যানেজার", "files", "filemanager"), listOf("files", "file manager"), listOf("com.google.android.apps.nbu.files")),
        AppEntry(listOf("সেটিংস", "settings", "সেটিং"), listOf("settings"), listOf("com.android.settings")),
        AppEntry(listOf("মিউজিক", "music", "গানেরঅ্যাপ"), listOf("music")),
        AppEntry(listOf("স্পটিফাই", "spotify"), listOf("spotify"), listOf("com.spotify.music")),
        AppEntry(listOf("নেটফ্লিক্স", "netflix"), listOf("netflix"), listOf("com.netflix.mediaclient")),
        AppEntry(listOf("ইমো", "imo"), listOf("imo"), listOf("com.imo.android.imoim", "com.imo.android.imous")),
        AppEntry(listOf("টিকটক", "tiktok"), listOf("tiktok"), listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")),
        AppEntry(listOf("ইনস্টাগ্রাম", "ইন্সটাগ্রাম", "instagram", "insta"), listOf("instagram"), listOf("com.instagram.android")),
        AppEntry(listOf("টেলিগ্রাম", "telegram"), listOf("telegram"), listOf("org.telegram.messenger")),
        AppEntry(listOf("স্ন্যাপচ্যাট", "snapchat"), listOf("snapchat"), listOf("com.snapchat.android")),
        AppEntry(listOf("টুইটার", "এক্স", "twitter"), listOf("twitter", "x"), listOf("com.twitter.android")),
        AppEntry(listOf("লিংকডইন", "লিঙ্কডইন", "linkedin"), listOf("linkedin"), listOf("com.linkedin.android")),
        AppEntry(listOf("জুম", "zoom"), listOf("zoom"), listOf("us.zoom.videomeetings")),
        AppEntry(listOf("স্কাইপ", "skype"), listOf("skype"), listOf("com.skype.raider")),
        AppEntry(listOf("ভাইবার", "viber"), listOf("viber"), listOf("com.viber.voip")),
        AppEntry(listOf("সিগন্যাল", "signal"), listOf("signal"), listOf("org.thoughtcrime.securesms")),
        AppEntry(listOf("ডিসকর্ড", "discord"), listOf("discord"), listOf("com.discord")),
        AppEntry(listOf("রেডিট", "reddit"), listOf("reddit"), listOf("com.reddit.frontpage")),
        AppEntry(listOf("পিন্টারেস্ট", "pinterest"), listOf("pinterest"), listOf("com.pinterest")),
        AppEntry(listOf("অ্যামাজন", "amazon"), listOf("amazon"), listOf("com.amazon.mShop.android.shopping")),
        AppEntry(listOf("ট্রুকলার", "truecaller"), listOf("truecaller"), listOf("com.truecaller")),
        AppEntry(listOf("শেয়ারইট", "shareit"), listOf("shareit"), listOf("com.lenovo.anyshare.gps")),
        AppEntry(listOf("উবার", "uber"), listOf("uber"), listOf("com.ubercab")),
        AppEntry(listOf("পাঠাও", "pathao"), listOf("pathao")),
        AppEntry(listOf("দারাজ", "daraz"), listOf("daraz")),
        AppEntry(listOf("ফুডপান্ডা", "foodpanda"), listOf("foodpanda")),
        AppEntry(listOf("টফি", "toffee"), listOf("toffee")),
        AppEntry(listOf("বায়োস্কোপ", "bioscope"), listOf("bioscope")),
        AppEntry(listOf("মাইজিপি", "mygp"), listOf("mygp")),
        AppEntry(listOf("মাইবিএল", "mybl"), listOf("mybl")),
        AppEntry(listOf("মাইরবি", "myrobi"), listOf("my robi")),
        AppEntry(listOf("বিকাশ", "bkash"), listOf("bkash"), listOf("com.bKash.customerapp")),
        AppEntry(listOf("নগদ", "nagad"), listOf("nagad"))
    )

    private fun pickInstalled(e: AppEntry, installed: List<Commands.App>): Commands.App? {
        for (p in e.pkgs) installed.firstOrNull { it.packageName == p }?.let { return it }
        for (l in e.labels) installed.firstOrNull { squash(it.label) == squash(l) }?.let { return it }
        for (l in e.labels) {
            val sl = squash(l)
            if (sl.length < 4) continue
            installed.filter { squash(it.label).contains(sl) }.minByOrNull { it.label.length }?.let { return it }
        }
        return null
    }

    /** "ফেসবুক", "ফেইসবুকে", "facebook", "পাঠাও" → ইনস্টল করা অ্যাপ। fuzzy=false হলে শুধু নিশ্চিত মিল */
    fun resolveApp(query: String, installed: List<Commands.App>, fuzzy: Boolean = true): Commands.App? {
        val toks = tokens(query)
        if (toks.isEmpty() || toks.size > 4) return null
        val raw = toks.joinToString("")
        for (c in forms(raw)) {
            val sk = skeleton(c)
            val skMin = if (fuzzy) 3 else 4
            for (e in APPS) {
                val hit = e.keys.any { k ->
                    val kk = squash(k)
                    kk == c || (sk.length >= skMin && skeleton(kk) == sk)
                }
                if (hit) pickInstalled(e, installed)?.let { return it }
            }
            installed.firstOrNull { squash(it.label) == c }?.let { return it }
            if (sk.length >= skMin) {
                installed.filter { skeleton(it.label) == sk }.minByOrNull { it.label.length }?.let { return it }
            }
        }
        if (fuzzy) {
            val sk = skeleton(raw)
            if (sk.length >= 5) {
                val near = installed.filter { val s = skeleton(it.label); s.length >= 5 && lev(s, sk) <= 1 }
                if (near.size == 1) return near[0]
            }
        }
        return null
    }

    // ------------------------------------------------------------------ শব্দভান্ডার

    private val OPEN = setOf("open", "launch", "start", "run", "খোলো", "খুলো", "খোল", "খুল", "খুলুন", "খুলে", "ওপেন", "চালু", "চালাও", "চালান", "লঞ্চ", "খোলেন")
    private val CLICK = setOf("click", "tap", "press", "select", "চাপো", "চাপ", "চাপুন", "ক্লিক", "ট্যাপ", "প্রেস", "সিলেক্ট", "টিপো", "টিপ", "টিপুন")
    private val SEARCH = setOf("search", "find", "খোঁজো", "খুঁজো", "খোঁজ", "খুঁজ", "খুঁজুন", "খোঁজেন", "সার্চ", "খোজো", "খোজ", "খুজো", "খুজ")
    private val PLAY_STRONG = setOf("play", "প্লে", "বাজাও", "শোনাও", "বাজান")
    private val PLAY_WEAK = setOf("চালাও", "চালান", "চালা")
    private val FILLER = setOf(
        "করো", "কর", "করুন", "করেন", "দাও", "দেও", "দিন", "তো", "একটু", "প্লিজ", "please", "হেই", "নোভিকা", "novika", "hey",
        "the", "a", "an", "to", "for", "on", "in", "at", "me", "my", "আমাকে", "আমার", "একটা", "এই", "ওই", "যে", "যেন",
        "দয়া", "সেটা", "এটা", "চাই", "এর", "এ", "তে", "থেকে", "from", "now", "অ্যাপ", "app", "এখন", "i", "want", "can", "you", "পারো", "পারবে"
    )
    private val MSG_VERBS = setOf(
        "লেখো", "লিখো", "লেখ", "লিখ", "লিখুন", "লেখেন", "পাঠাও", "পাঠান", "পাঠিয়ে", "বলো", "বল", "জানাও",
        "send", "text", "message", "msg", "tell", "মেসেজ", "মেসেজে"
    )

    private val UI_WORDS = mapOf(
        "লাইক" to "like", "আনলাইক" to "unlike", "কমেন্ট" to "comment", "শেয়ার" to "share", "সেভ" to "save", "ফলো" to "follow",
        "ফলোয়িং" to "following", "আনফলো" to "unfollow", "সাবস্ক্রাইব" to "subscribe", "ডাউনলোড" to "download",
        "ইনস্টল" to "install", "আপডেট" to "update", "নেক্সট" to "next", "প্রিভিয়াস" to "previous", "স্কিপ" to "skip",
        "ওকে" to "ok", "ক্যান্সেল" to "cancel", "বাতিল" to "cancel", "সেন্ড" to "send", "পাঠান" to "send", "পোস্ট" to "post",
        "সার্চ" to "search", "মেনু" to "menu", "সেটিংস" to "settings", "ব্যাক" to "back", "ক্লোজ" to "close", "বন্ধ" to "close",
        "এলাউ" to "allow", "অনুমতি" to "allow", "ডিনাই" to "deny", "ইয়েস" to "yes", "হ্যাঁ" to "yes", "নো" to "no", "না" to "no",
        "লগইন" to "login", "লগআউট" to "logout", "রেজিস্টার" to "register", "কনফার্ম" to "confirm", "ডান" to "done",
        "সাবমিট" to "submit", "রিপ্লাই" to "reply", "ফরওয়ার্ড" to "forward", "কপি" to "copy", "ডিলিট" to "delete",
        "এডিট" to "edit", "ফিল্টার" to "filter", "হোম" to "home", "প্রোফাইল" to "profile", "নোটিফিকেশন" to "notifications",
        "মেসেজ" to "message", "কল" to "call", "ভিডিও" to "video", "ছবি" to "photo", "ক্যামেরা" to "camera",
        "গ্যালারি" to "gallery", "প্লে" to "play", "পজ" to "pause", "স্টপ" to "stop", "মিউট" to "mute", "ফুলস্ক্রিন" to "fullscreen",
        "অ্যাড" to "add", "নিউ" to "new", "মোর" to "more", "আরও" to "more", "রিফ্রেশ" to "refresh", "রিট্রাই" to "retry",
        "কন্টিনিউ" to "continue", "জয়েন" to "join", "রিমুভ" to "remove", "ব্লক" to "block", "রিপোর্ট" to "report",
        "একসেপ্ট" to "accept", "রিজেক্ট" to "decline", "শুরু" to "start", "ইনবক্স" to "inbox", "রিলস" to "reels", "স্টোরি" to "story"
    )

    // ------------------------------------------------------------------ স্ক্রিনের লেখার সাথে মেলানো

    object Match {
        private fun variants(target: String): List<String> {
            val toks = tokens(target)
            if (toks.isEmpty()) return emptyList()
            val base = toks.joinToString(" ")
            val mapped = toks.map { t -> forms(t).firstNotNullOfOrNull { UI_WORDS[it] } ?: t }.joinToString(" ")
            return listOf(base, mapped).distinct()
        }

        fun score(target: String, label: String): Int {
            val vs = variants(target)
            if (vs.isEmpty()) return 0
            val ln = norm(label)
            if (ln.isEmpty()) return 0
            val lsq = ln.replace(" ", "")
            val lt = ln.split(" ")
            var best = 0
            for (v in vs) {
                val vsq = v.replace(" ", "")
                if (lsq == vsq) best = maxOf(best, 100)
                if (vsq.length >= 3) {
                    if (lsq.startsWith(vsq)) best = maxOf(best, 90 - minOf(10, (lsq.length - vsq.length) / 8))
                    else if (lsq.contains(vsq)) best = maxOf(best, 80 - minOf(15, (lsq.length - vsq.length) / 8))
                }
                val vt = v.split(" ")
                val frac = vt.count { it in lt }.toDouble() / vt.size
                if (frac >= 1.0 && vt.size > 1) best = maxOf(best, 85)
                else if (frac >= 0.6 && vt.size > 1) best = maxOf(best, (60 + 25 * frac).toInt())
            }
            // ধ্বনি-কাঠামো: বাংলা বললে ইংরেজি লেখা বাটনের সাথে মেলে (সেন্ড ≈ Send)
            val sk = skeleton(vs[0])
            if (sk.length >= 3) {
                if (skeleton(ln) == sk) best = maxOf(best, 75)
                if (lt.any { skeleton(it) == sk }) best = maxOf(best, 70)
            }
            return best
        }

        /** সর্বোচ্চ স্কোরের সূচক, না হলে -1 */
        fun best(target: String, labels: List<String>, min: Int = 60): Int {
            var bi = -1
            var bs = 0
            labels.forEachIndexed { i, l ->
                val s = score(target, l)
                if (s > bs) { bs = s; bi = i }
            }
            return if (bs >= min) bi else -1
        }

        /** ভিডিও/গানের নামের সাথে মেলে (শব্দের অনুপাত) */
        fun bestTitle(title: String, labels: List<String>): Int {
            val tt = tokens(title).filter { it.length >= 2 }
            if (tt.isEmpty()) return -1
            val tsk = tt.map { skeleton(it) }
            var bi = -1
            var bs = 0.0
            labels.forEachIndexed { i, l ->
                val lt = tokens(l)
                if (lt.isEmpty()) return@forEachIndexed
                val lsk = lt.map { skeleton(it) }.toSet()
                var hit = 0
                for ((k, t) in tt.withIndex()) {
                    if (t in lt || (tsk[k].length >= 3 && tsk[k] in lsk)) hit++
                }
                val frac = hit.toDouble() / tt.size
                if (frac > bs) { bs = frac; bi = i }
            }
            return if (bs >= 0.5) bi else -1
        }
    }

    // ------------------------------------------------------------------ পার্সার

    private val DIGITS = Regex("\\d+")

    private fun bnStr(s: String) = s.map { if (it in '0'..'9') ('০' + (it - '0')) else it }.joinToString("")

    private fun calc(said: String): String? {
        val s = said.replace("+", " plus ").replace("×", " times ").replace("*", " times ")
            .replace("÷", " by ").replace("/", " by ").replace("−", " minus ").replace(" - ", " minus ")
        val t = tokens(s)
        if (t.size > 9) return null
        val nums = ArrayList<Double>()
        val ops = ArrayList<Char>()
        var other = 0
        var lastWasOp = false
        for (w in t) {
            val n = w.toDoubleOrNull()
            val op = when (w) {
                "plus", "যোগ" -> '+'
                "minus", "বিয়োগ" -> '-'
                "times", "গুণ", "into", "multiply" -> '*'
                "divided", "ভাগ", "divide" -> '/'
                "by" -> if (lastWasOp) null else '/'
                else -> null
            }
            when {
                n != null -> { nums.add(n); lastWasOp = false }
                op != null -> { if (nums.size == ops.size + 1) { ops.add(op); lastWasOp = true } }
                w in setOf("কত", "what", "is", "equals", "দিয়ে", "by", "calculate", "হিসাব", "করো", "এর", "হয়", "কি", "কী", "নোভিকা", "হিসেব", "with", "and", "এবং") -> {}
                else -> other++
            }
        }
        if (nums.size < 2 || ops.isEmpty() || nums.size != ops.size + 1 || other > 0) return null
        // গুণ-ভাগ আগে
        val vals = ArrayList(nums)
        val o = ArrayList(ops)
        var i = 0
        while (i < o.size) {
            if (o[i] == '*' || o[i] == '/') {
                if (o[i] == '/' && vals[i + 1] == 0.0) return null
                vals[i] = if (o[i] == '*') vals[i] * vals[i + 1] else vals[i] / vals[i + 1]
                vals.removeAt(i + 1); o.removeAt(i)
            } else i++
        }
        var r = vals[0]
        for (k in o.indices) r = if (o[k] == '+') r + vals[k + 1] else r - vals[k + 1]
        val text = if (r == Math.floor(r) && Math.abs(r) < 1e12) r.toLong().toString()
        else String.format(java.util.Locale.US, "%.4f", r).trimEnd('0').trimEnd('.')
        return "উত্তর ${bnStr(text)}"
    }

    private fun alarm(t: List<String>, said: String): Cmd? {
        if (t.none { it in setOf("অ্যালার্ম", "এলার্ম", "alarm", "অ্যালার্মে", "এলার্মে") }) return null
        val nums = DIGITS.findAll(norm(said)).map { it.value.toInt() }.toList()
        if (nums.isEmpty()) return null
        var h = nums[0]
        var m = if (nums.size > 1 && nums[1] in 0..59) nums[1] else 0
        if ("সাড়ে" in t) m = 30
        if ("সোয়া" in t) m = 15
        if ("পৌনে" in t) { h -= 1; m = 45 }
        val pm = t.any { it in setOf("বিকাল", "বিকেল", "সন্ধ্যা", "রাত", "pm") }
        val am = t.any { it in setOf("সকাল", "ভোর", "am") }
        val noon = "দুপুর" in t
        when {
            noon && h in 1..5 -> h += 12
            pm && h < 12 -> h += 12
            pm && h == 12 && "রাত" in t -> h = 0
            am && h == 12 -> h = 0
        }
        return if (h in 0..23 && m in 0..59) Cmd.Alarm(h, m) else null
    }

    private fun media(t: List<String>): Cmd? {
        if (t.size > 4) return null
        val music = t.any { it in setOf("গান", "মিউজিক", "music", "song", "track", "মিডিয়া", "ভিডিও", "video") }
        val stop = t.any { it in setOf("থামাও", "পজ", "pause", "stop", "থামো", "বন্ধ") }
        if (music && stop) return Cmd.Media("playpause")
        if (t.any { it in setOf("next", "নেক্সট", "পরের") } && music) return Cmd.Media("next")
        if (t.any { it in setOf("previous", "প্রিভিয়াস", "আগের") } && music) return Cmd.Media("prev")
        if (t.size <= 2 && t.any { it in setOf("pause", "পজ", "resume", "রিজিউম") }) return Cmd.Media("playpause")
        return null
    }

    private fun brightness(t: List<String>, said: String): Cmd? {
        if (t.size > 6 || t.none { it in setOf("ব্রাইটনেস", "brightness", "ব্রাইটনেসের") }) return null
        val n = DIGITS.find(norm(said))?.value?.toIntOrNull()
        return when {
            n != null && n in 0..100 -> Cmd.Brightness(0, n)
            t.any { it in setOf("ফুল", "full", "max", "সর্বোচ্চ", "ম্যাক্সিমাম") } -> Cmd.Brightness(0, 100)
            t.any { it in setOf("মিনিমাম", "min", "সর্বনিম্ন", "লো") } -> Cmd.Brightness(0, 3)
            t.any { it in setOf("বাড়াও", "বাড়া", "বাড়ান", "বেশি", "up", "increase", "আপ") } -> Cmd.Brightness(20, null)
            t.any { it in setOf("কমাও", "কম", "কমান", "down", "decrease", "ডাউন") } -> Cmd.Brightness(-20, null)
            else -> null
        }
    }

    private fun ringer(t: List<String>): Cmd? {
        if (t.size > 4) return null
        return when {
            t.any { it in setOf("ভাইব্রেট", "vibrate", "ভাইব্রেশন") } -> Cmd.Ringer("vibrate")
            t.any { it in setOf("সাইলেন্ট", "silent") } -> Cmd.Ringer("silent")
            t.any { it in setOf("নরমাল", "normal", "রিং") } && t.any { it in setOf("মোড", "mode") } -> Cmd.Ringer("normal")
            else -> null
        }
    }

    private fun number(t: List<String>): Cmd? {
        val hasNum = t.any { it in setOf("নম্বর", "নাম্বার", "নম্বরগুলো", "সংখ্যা", "number", "numbers") }
        val digit = t.firstOrNull { it.all { c -> c.isDigit() } && it.length <= 2 }?.toIntOrNull()
        val click = t.any { it in CLICK }
        if (digit != null && (click || hasNum) && t.size <= 4) return Cmd.ClickNumber(digit)
        if (hasNum && digit == null) {
            if (t.any { it in setOf("লুকাও", "hide", "বন্ধ", "হাইড", "off", "সরাও") }) return Cmd.HideNumbers
            if (t.any { it in setOf("দেখাও", "দেখান", "show", "শো", "চালু", "on", "দেখি") }) return Cmd.ShowNumbers
        }
        return null
    }

    private fun message(t: List<String>, said: String, installed: List<Commands.App>): Cmd? {
        // বাংলা: "রাহিমকে (হোয়াটসঅ্যাপে) লেখো আমি আসছি"
        val idx = t.indexOfFirst { it.length >= 4 && it.endsWith("কে") }
        if (idx in 0..2) {
            val name = (t.subList(0, idx) + t[idx].removeSuffix("কে")).joinToString(" ")
            if (t.subList(0, idx).any { it in MSG_VERBS || it in FILLER || it in OPEN }) return null
            val rest = t.drop(idx + 1)
            var sms = false
            var vi = -1
            for ((k, w) in rest.withIndex()) {
                val sk = skeleton(w)
                if (sk == "tsp") continue                       // হোয়াটসঅ্যাপ — ডিফল্ট
                if (sk.length >= 4 && (sk == "msngr" || lev(sk, "msngr") <= 1)) return null // মেসেঞ্জার → AI
                if (sk == "fsbk") return null
                if (w in setOf("এসএমএস", "sms", "টেক্সট")) sms = true
                if (w in MSG_VERBS) { vi = k; break }
                if (k > 2) return null
            }
            if (vi < 0) return null
            var start = idx + 1 + vi + 1
            while (start < t.size && t[start] in setOf("করো", "কর", "দাও", "যে", "that", "করে")) start++
            val text = textAfter(said, t, start) ?: return null
            return Cmd.Message(name, text, sms)
        }
        // ইংরেজি: "send message to rahim i am coming" / "whatsapp rahim hello" / "text rahim hello"
        if (t.size >= 3 && t[0] in setOf("send", "text", "message", "msg", "whatsapp", "tell")) {
            var p = 1
            val sms = t[0] == "text"
            while (p < t.size && t[p] in setOf("a", "message", "msg", "to", "whatsapp", "sms")) p++
            if (p + 1 >= t.size) return null
            val name = t[p]
            var s = p + 1
            while (s < t.size && t[s] in setOf("saying", "that", "say")) s++
            val text = textAfter(said, t, s) ?: return null
            return Cmd.Message(name, text, sms)
        }
        return null
    }

    /** টোকেনের s-তম শব্দ থেকে শেষ পর্যন্ত — মূল বাক্য থেকে (বিরামচিহ্ন/বড়হাতের অক্ষর অক্ষত রেখে) */
    private fun textAfter(said: String, t: List<String>, s: Int): String? {
        if (s >= t.size) return null
        val words = said.trim().split(Regex("\\s+"))
        var count = 0
        for ((i, w) in words.withIndex()) {
            if (count >= s) return words.drop(i).joinToString(" ").takeIf { it.isNotBlank() }
            count += tokens(w).size
        }
        return t.drop(s).joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun call(t: List<String>, said: String): Cmd? {
        val verb = t.any { it in setOf("কল", "call", "dial", "ডায়াল") } ||
            (t.any { it in setOf("ফোন", "phone") } && t.any { it in setOf("করো", "দাও", "লাগাও", "কর") })
        if (!verb || t.size > 5) return null
        val num = DIGITS.findAll(said.map { if (it in '০'..'৯') '0' + (it - '০') else it }.joinToString("")).map { it.value }
            .firstOrNull { it.length >= 7 }
        if (num != null) return Cmd.Call(num)
        val skip = setOf("কল", "call", "dial", "ডায়াল", "ফোন", "phone", "করো", "দাও", "লাগাও", "কর", "to", "কে")
        val name = t.filter { it !in skip && it !in FILLER }.map { it.removeSuffix("কে") }.joinToString(" ").trim()
        return if (name.isNotBlank()) Cmd.Call(name) else null
    }

    private fun navigate(t: List<String>): Cmd? {
        val keys = setOf("ডিরেকশন", "direction", "directions", "navigate", "নেভিগেট", "রাস্তা", "রুট", "route", "নেভিগেশন")
        if (t.none { it in keys }) return null
        val skip = keys + setOf("যাওয়ার", "যেতে", "যাব", "to", "এর", "এ", "দেখাও", "বলো", "show", "me", "the", "way")
        val place = t.filter { it !in skip && it !in FILLER }.joinToString(" ")
        return if (place.isNotBlank()) Cmd.Navigate(place) else null
    }

    private fun appMention(t: List<String>, installed: List<Commands.App>): Pair<Int, Commands.App>? {
        for ((i, w) in t.withIndex()) {
            if (w in OPEN || w in SEARCH || w in PLAY_STRONG || w in PLAY_WEAK || w in FILLER || w.length < 3) continue
            resolveApp(w, installed, fuzzy = false)?.let { return i to it }
        }
        return null
    }

    private fun queryOf(t: List<String>, skipIdx: Int?): String =
        t.filterIndexed { i, w ->
            i != skipIdx && w !in OPEN && w !in SEARCH && w !in PLAY_STRONG && w !in PLAY_WEAK &&
                (w !in FILLER || w in setOf("আমার", "আমাকে", "আমি", "এই", "ওই", "my", "me", "i", "you", "the", "a", "to", "in", "on", "for", "from", "want", "now")) &&
                w !in setOf("গুগল", "google", "গুগলে", "ওয়েবে", "web", "ইউটিউবে", "এর", "গান", "ভিডিও", "video", "song")
        }.joinToString(" ").trim()

    /** মূল পার্সার: কমান্ড বোঝা না গেলে null (তখন স্ক্রিনের লেখা মেলানো, তারপর AI) */
    fun parse(said: String, installed: List<Commands.App>): Cmd? {
        val t = tokens(said)
        if (t.isEmpty()) return null
        media(t)?.let { return it }
        if (Commands.isStop(said)) return Cmd.Stop

        message(t, said, installed)?.let { return it }
        number(t)?.let { return it }
        Commands.quickTile(said)?.let { return Cmd.Tile(it.first, it.second) }
        calc(said)?.let { return Cmd.Info(it) }
        Commands.timerSeconds(said)?.let { return Cmd.Timer(it) }
        alarm(t, said)?.let { return it }
        media(t)?.let { return it }
        brightness(t, said)?.let { return it }
        ringer(t)?.let { return it }
        Commands.local(said)?.let { return Cmd.Local(it) }

        // সম্পাদনা
        if (t.size <= 2 && t.any { it in setOf("কপি", "copy") }) return Cmd.Copy
        if (t.size <= 2 && t.any { it in setOf("পেস্ট", "paste") }) return Cmd.Paste
        if (t.size <= 3 && t.any { it in setOf("সিলেক্ট", "select") } && t.any { it in setOf("অল", "all", "সব", "সবকিছু") }) return Cmd.SelectAll
        if (t.size <= 4 && t.any { it in setOf("clear", "ক্লিয়ার", "মুছো", "মুছে") } && t.any { it in setOf("লেখা", "text", "টেক্সট", "সব") }) return Cmd.Clear
        if (t.size <= 2 && t.any { it in setOf("এন্টার", "enter", "ইন্টার") }) return Cmd.Enter

        call(t, said)?.let { return it }
        navigate(t)?.let { return it }

        // গুগল ওয়েব সার্চ
        val hasSearch = t.any { it in SEARCH }
        if (hasSearch && t.any { it in setOf("গুগলে", "গুগল", "google", "ওয়েবে", "web") }) {
            val q = queryOf(t, null)
            if (q.isNotBlank()) return Cmd.Web(q)
        }

        // অ্যাপ + সার্চ/প্লে
        val mention = appMention(t, installed)
        val q = queryOf(t, mention?.first)
        val playStrong = t.any { it in PLAY_STRONG }
        val playWeak = t.any { it in PLAY_WEAK }
        if (hasSearch && q.isNotBlank()) return Cmd.Search(q, mention?.second)
        if ((playStrong || (playWeak && mention != null)) && q.isNotBlank()) return Cmd.Play(q, mention?.second)

        // শুধু ক্লিক
        Commands.clickTarget(said)?.let { return Cmd.Click(it) }

        // অ্যাপ খোলা: "ফেসবুক ওপেন করো" / "open facebook"
        if (t.any { it in OPEN }) {
            val name = t.filter { it !in OPEN && it !in FILLER }.joinToString(" ")
            if (name.isNotBlank()) resolveApp(name, installed, fuzzy = true)?.let { return Cmd.OpenApp(it) }
        }
        // শুধু অ্যাপের নাম বললে
        if (t.size <= 2) resolveApp(t.joinToString(" "), installed, fuzzy = false)?.let { return Cmd.OpenApp(it) }

        // লেখা: "টাইপ করো …" / "type …"
        if (t.size >= 2 && t[0] in setOf("type", "টাইপ", "লেখো", "লিখো", "write", "লেখ")) {
            val text = textAfter(said, t, 1)
            if (text != null) return Cmd.Type(text)
        }
        return null
    }

    fun describe(c: Cmd): String = when (c) {
        Cmd.Stop -> "থামাও"
        is Cmd.Local -> "সিস্টেম: ${c.a.name}"
        is Cmd.Tile -> "শর্টকাট: ${c.tile.bn}"
        is Cmd.Timer -> "টাইমার ${c.seconds / 60} মিনিট"
        is Cmd.Alarm -> "অ্যালার্ম ${c.hour}:${"%02d".format(c.minute)}"
        is Cmd.OpenApp -> "অ্যাপ খোলা: ${c.app.label}"
        is Cmd.Click -> "ক্লিক: “${c.target}”"
        is Cmd.ClickNumber -> "নম্বর ${c.n} চাপা"
        Cmd.ShowNumbers -> "নম্বর দেখানো"
        Cmd.HideNumbers -> "নম্বর লুকানো"
        is Cmd.Search -> "সার্চ: “${c.query}”" + (c.app?.let { " (${it.label})" } ?: "")
        is Cmd.Play -> "প্লে: “${c.title}”" + (c.app?.let { " (${it.label})" } ?: "")
        is Cmd.Type -> "টাইপ: “${c.text}”"
        Cmd.Clear -> "লেখা মোছা"
        Cmd.Copy -> "কপি"
        Cmd.Paste -> "পেস্ট"
        Cmd.SelectAll -> "সব সিলেক্ট"
        Cmd.Enter -> "এন্টার"
        is Cmd.Media -> "মিডিয়া: ${c.key}"
        is Cmd.Call -> "কল: ${c.who}"
        is Cmd.Message -> "মেসেজ → ${c.who}: “${c.text}”" + if (c.sms) " (SMS)" else " (WhatsApp)"
        is Cmd.Web -> "ওয়েব সার্চ: “${c.query}”"
        is Cmd.Navigate -> "দিকনির্দেশ: ${c.place}"
        is Cmd.Brightness -> "ব্রাইটনেস"
        is Cmd.Ringer -> "রিংগার: ${c.mode}"
        is Cmd.Info -> c.text
    }
}
