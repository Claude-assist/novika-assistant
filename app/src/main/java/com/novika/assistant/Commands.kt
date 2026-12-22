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
    enum class Local { SCROLL_UP, SCROLL_DOWN, BACK, HOME, LOCK, RECENTS, NOTIFICATIONS, SCREENSHOT, VOL_UP, VOL_DOWN, TORCH_ON, TORCH_OFF }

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
}
