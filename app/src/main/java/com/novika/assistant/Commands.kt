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
}
