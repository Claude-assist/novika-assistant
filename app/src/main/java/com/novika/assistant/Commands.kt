package com.novika.assistant

import java.text.Normalizer

/** মুখের কথা থেকে কোন অ্যাপ খুলতে হবে তা বের করে। */
object Commands {

    data class App(val label: String, val packageName: String)

    private val openWords = listOf("খোলো", "খুলো", "খোল", "খুলুন", "খোলেন", "খুলে", "ওপেন", "চালু", "open")

    private val fillerWords = listOf(
        "হেই", "নোভিকা", "novika", "hey", "অ্যাপটা", "অ্যাপটি", "অ্যাপ", "app",
        "করো", "কর", "করুন", "করেন", "দাও", "দেও", "দিন", "তো", "একটু", "প্লিজ", "please"
    )

    // বাংলা নাম -> প্যাকেজ
    private val aliases: Map<String, List<String>> = mapOf(
        "হোয়াটসঅ্যাপ" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "ফেসবুক" to listOf("com.facebook.katana", "com.facebook.lite"),
        "মেসেঞ্জার" to listOf("com.facebook.orca", "com.facebook.mlite"),
        "ইউটিউব" to listOf("com.google.android.youtube"),
        "ক্রোম" to listOf("com.android.chrome"),
        "ইমো" to listOf("com.imo.android.imoim"),
        "টিকটক" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "ইনস্টাগ্রাম" to listOf("com.instagram.android"),
        "টেলিগ্রাম" to listOf("org.telegram.messenger"),
        "জিমেইল" to listOf("com.google.android.gm"),
        "ম্যাপ" to listOf("com.google.android.apps.maps"),
        "প্লে স্টোর" to listOf("com.android.vending"),
        "বিকাশ" to listOf("com.bKash.customerapp")
    )

    private fun clean(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase()
        .replace("\u200c", "")
        .replace("\u200d", "")
        .replace(Regex("[।,.?!]"), " ")

    private fun words(text: String) = clean(text).split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun squash(text: String) = words(text).joinToString("")

    fun isOpenCommand(said: String): Boolean {
        val open = openWords.map { squash(it) }
        return words(said).any { it in open }
    }

    /** অ্যাপ না পেলে null */
    fun findApp(said: String, installed: List<App>): App? {
        val skip = (openWords + fillerWords).map { squash(it) }.toSet()
        val name = words(said).filter { it !in skip }.joinToString("")
        if (name.isEmpty()) return null

        for ((alias, packages) in aliases) {
            if (name.startsWith(squash(alias))) {
                for (p in packages) installed.firstOrNull { it.packageName == p }?.let { return it }
                return null
            }
        }
        return installed.firstOrNull { squash(it.label) == name }
            ?: installed.filter { name.length >= 3 && squash(it.label).contains(name) }
                .minByOrNull { it.label.length }
    }

    private val yesWords = listOf("হ্যাঁ", "হাঁ", "হ্যা", "হা ", "yes", "ঠিক আছে", "ঠিকআছে", "পাঠাও", "করো", "ok", "okay", "সম্মতি")
    private val noWords = listOf("না", "no", "থাম", "বাতিল", "cancel", "stop")

    /** হ্যাঁ/না উত্তর বোঝে; সন্দেহ থাকলে false (অর্থাৎ "না")। */
    fun isYes(answer: String): Boolean {
        val a = " " + clean(answer).trim() + " "
        if (noWords.any { a.contains(it) }) return false
        return yesWords.any { a.contains(it) }
    }

    /** AI ছাড়াই সঙ্গে সঙ্গে হয়ে যায় এমন ছোট কমান্ড */
    enum class Local {
        SCROLL_UP, SCROLL_DOWN, SCROLL_TOP, BACK, HOME, LOCK, RECENTS, NOTIFICATIONS, SCREENSHOT,
        VOL_UP, VOL_DOWN, TORCH_ON, TORCH_OFF,
        TIME, DATE, BATTERY, WIFI, BLUETOOTH, SETTINGS, QUICK_SETTINGS, POWER_MENU
    }

    val RISKY = Regex(
        "(?i)(send|post|publish|share|pay|purchase|buy|confirm|delete|submit|reply|tweet|" +
            "পাঠা|সেন্ড|পোস্ট|শেয়ার|পাবলিশ|কিনু|পেমেন্ট|ডিলিট|মুছ|সাবমিট|নিশ্চিত)"
    )

    private val upWords = setOf("আপ", "up", "উপরে", "ওপরে", "উপর", "ওপর", "উঠো", "ওঠো", "উঠাও")
    private val downWords = setOf("ডাউন", "down", "নিচে", "নীচে", "নিচ", "নামো", "নামাও", "নেমে")
    private val offWords = setOf("অফ", "off", "বন্ধ")
    private val onWords = setOf("জ্বালাও", "জ্বালা", "জ্বালান", "চালু", "অন", "on", "জালাও")
    private val offTorch = setOf("নেভাও", "নিভাও", "নেভান", "বন্ধ", "অফ", "off")

    /** ৫ শব্দের বেশি হলে এটি সাধারণ কাজ, তাই null (AI-র কাছে যাবে) */
    fun local(said: String): Local? {
        val w = words(said)
        if (w.isEmpty() || w.size > 5) return null
        fun has(vararg t: String) = w.any { it in t }

        if (has("ভলিউম", "volume", "ভোলিউম", "সাউন্ড")) {
            if (has("বাড়াও", "বাড়ান", "বাড়া", "বেশি", "আপ", "up")) return Local.VOL_UP
            if (has("কমাও", "কমান", "কম", "ডাউন", "down")) return Local.VOL_DOWN
        }
        if (has("স্ক্রিনশট", "screenshot", "স্ক্রীনশট")) return Local.SCREENSHOT
        if (has("টর্চ", "torch", "flashlight", "ফ্ল্যাশলাইট", "ফ্ল্যাশ")) {
            if (w.any { it in offTorch }) return Local.TORCH_OFF
            if (w.any { it in onWords }) return Local.TORCH_ON
        }
        if (has("কয়টা", "কটা", "সময়", "টাইম", "time")) return Local.TIME
        if (has("তারিখ", "date", "ডেট")) return Local.DATE
        if (has("ব্যাটারি", "battery", "চার্জ")) return Local.BATTERY
        if (has("ওয়াইফাই", "wifi", "ওয়াই-ফাই", "ইন্টারনেট")) return Local.WIFI
        if (has("ব্লুটুথ", "bluetooth")) return Local.BLUETOOTH
        if (has("কুইক", "quick") && has("সেটিংস", "settings")) return Local.QUICK_SETTINGS
        if (has("পাওয়ার", "power") && has("মেনু", "menu")) return Local.POWER_MENU
        if (has("সেটিংস", "settings")) return Local.SETTINGS
        if (has("টপে", "টপ", "top")) return Local.SCROLL_TOP
        if (has("নোটিফিকেশন", "notification", "notifications")) return Local.NOTIFICATIONS
        if (has("রিসেন্ট", "recent", "recents", "রিসেন্টস")) return Local.RECENTS
        if (has("লক", "lock") || (has("স্ক্রিন", "screen") && w.any { it in offWords })) return Local.LOCK
        if (has("হোম", "হোমে", "home")) return Local.HOME
        if (has("পেছনে", "পিছনে", "ব্যাক", "back")) return Local.BACK
        val up = w.any { it in upWords }
        val down = w.any { it in downWords }
        if (up && !down) return Local.SCROLL_UP
        if (down && !up) return Local.SCROLL_DOWN
        return null
    }

    fun isStop(said: String): Boolean {
        val w = words(said)
        return w.size <= 2 && w.any { it in setOf("থামো", "থামাও", "থামুন", "স্টপ", "stop", "বাতিল", "cancel") }
    }

    // ---------------- ওয়েক ওয়ার্ড ----------------

    private val wakePrefixes = listOf("নোভিক", "নভিক", "নোবিক", "novik", "nobhik", "novek")
    private val wakeFillers = setOf("হেই", "হে", "হাই", "ওকে", "ওই", "এই", "hey", "hi", "ok", "okay", "অ্যাই")

    /** "নোভিকা …" দিয়ে শুরু না হলে null; হলে বাকি অংশ (খালি হতে পারে) */
    fun stripWake(said: String): String? {
        val w = words(said)
        val idx = w.take(3).indexOfFirst { t -> wakePrefixes.any { t.startsWith(it) } }
        if (idx < 0) return null
        if (w.take(idx).any { it !in wakeFillers }) return null
        return w.drop(idx + 1).joinToString(" ")
    }

    // ---------------- সরাসরি অ্যাপ খোলা ----------------

    /** শুধু "<অ্যাপ> খোলো" হলেই; বাড়তি কথা থাকলে null (তখন AI করবে) */
    fun openExact(said: String, installed: List<App>): App? {
        if (!isOpenCommand(said)) return null
        val skip = (openWords + fillerWords).map { squash(it) }.toSet()
        val name = words(said).filter { it !in skip }.joinToString("")
        if (name.isEmpty()) return null
        for (cand in listOf(name, name.removeSuffix("টা"), name.removeSuffix("টি"))) {
            for ((alias, packages) in aliases) {
                if (cand == squash(alias)) {
                    for (p in packages) installed.firstOrNull { it.packageName == p }?.let { return it }
                    return null
                }
            }
            installed.firstOrNull { squash(it.label) == cand }?.let { return it }
        }
        return null
    }

    // ---------------- টাইমার ----------------

    private fun bnDigits(t: String) = t.map { if (it in '০'..'৯') ('0' + (it - '০')) else it }.joinToString("")

    private val numberWords = mapOf(
        "এক" to 1, "দুই" to 2, "দু" to 2, "তিন" to 3, "চার" to 4, "পাঁচ" to 5, "ছয়" to 6, "ছয়" to 6,
        "সাত" to 7, "আট" to 8, "নয়" to 9, "দশ" to 10, "পনেরো" to 15, "পনের" to 15, "বিশ" to 20,
        "ত্রিশ" to 30, "পঁয়তাল্লিশ" to 45
    )

    fun timerSeconds(said: String): Int? {
        val t = clean(said)
        if (!t.contains("টাইমার") && !t.contains("timer")) return null
        val n = Regex("(\\d+)").find(bnDigits(t))?.value?.toIntOrNull()
            ?: words(said).firstNotNullOfOrNull { w -> numberWords.entries.firstOrNull { w.startsWith(it.key) }?.value }
            ?: return null
        val mult = when {
            t.contains("ঘণ্টা") || t.contains("ঘন্টা") || t.contains("hour") -> 3600
            t.contains("সেকেন্ড") || t.contains("second") -> 1
            else -> 60
        }
        return (n * mult).takeIf { it in 1..86_400 }
    }

    // ---------------- ভয়েসে ক্লিক ----------------

    private val clickWords = setOf("চাপো", "চাপ", "চাপুন", "ক্লিক", "ট্যাপ", "click", "tap", "press", "প্রেস")
    private val clickFillers = setOf("করো", "কর", "দাও", "করুন", "বাটনে", "বাটন", "এ", "তে")

    /** "সেন্ড চাপো" / "ক্লিক করো ইউটিউব" → স্ক্রিনের যে লেখা চাপতে হবে */
    fun clickTarget(said: String): String? {
        val w = words(said)
        if (w.size < 2 || w.size > 6) return null
        val i = w.indexOfFirst { it in clickWords }
        if (i < 0) return null
        val rest = w.filterIndexed { idx, t -> idx != i && t !in clickFillers }
        return rest.joinToString(" ").takeIf { it.isNotBlank() }
    }

    fun bn(n: Int): String = n.toString().map { if (it in '0'..'9') ('০' + (it - '0')) else it }.joinToString("")
}
