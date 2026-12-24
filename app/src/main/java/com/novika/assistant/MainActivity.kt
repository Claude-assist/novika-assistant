package com.novika.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private companion object {
        const val SPEECH = 1
        const val BG = 0xFF0B1020.toInt()
        const val CARD = 0xFF151B2E.toInt()
        const val ACCENT = 0xFF6C63FF.toInt()
        const val GOOD = 0xFF3DD68C.toInt()
        const val BAD = 0xFFE5484D.toInt()
        const val TEXT = 0xFFF2F4FF.toInt()
        const val MUTED = 0xFF98A2C3.toInt()
    }

    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private lateinit var root: LinearLayout
    private lateinit var heard: TextView
    private lateinit var answer: TextView
    private lateinit var typed: EditText
    private lateinit var statusChips: LinearLayout
    private lateinit var providerList: LinearLayout
    private lateinit var langRow: LinearLayout

    private val prefs get() = getSharedPreferences("novika", MODE_PRIVATE)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------- UI সহায়ক ----------------

    private fun bg(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun label(text: String, size: Float, color: Int = TEXT, bold: Boolean = false, center: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            if (center) gravity = Gravity.CENTER
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(CARD, 20)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(14) }
    }

    private fun chip(text: String, color: Int = ACCENT, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = bg(color, 12)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = dp(8); topMargin = dp(8) }
    }

    private fun field(hint: String, secret: Boolean = false, value: String = "") = EditText(this).apply {
        this.hint = hint
        setText(value)
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        textSize = 15f
        background = bg(0xFF0F1426.toInt(), 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = InputType.TYPE_CLASS_TEXT or
            (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    }

    // ---------------- স্ক্রিন ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(36))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; addView(root) })

        // হেডার
        root.addView(label("নোভিকা", 34f, bold = true))
        root.addView(label("আপনার বাংলা ভয়েস AI সহকারী — ফোনে বসেই সব নিয়ন্ত্রণ", 14f, MUTED))
        statusChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(statusChips)

        // কথা বলার কার্ড
        val talkCard = card()
        talkCard.gravity = Gravity.CENTER_HORIZONTAL
        val mic = TextView(this).apply {
            text = "🎤"
            textSize = 40f
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF8E7BFF.toInt(), 0xFF4D7CFF.toInt())).apply { shape = GradientDrawable.OVAL }
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(104)).apply { topMargin = dp(6) }
            setOnClickListener { listen() }
        }
        talkCard.addView(mic)
        heard = label("", 14f, MUTED, center = true).apply { setPadding(0, dp(12), 0, 0) }
        answer = label("মাইক চেপে বলুন, যেমন: “ইউটিউবে তুমি আমার প্লে করো” বা “রাহিমকে লেখো আমি আসছি”", 16f, center = true)
            .apply { setPadding(0, dp(6), 0, dp(4)) }
        talkCard.addView(heard)
        talkCard.addView(answer)
        typed = field("অথবা এখানে লিখে কাজ দিন")
        talkCard.addView(typed)
        talkCard.addView(chip("কাজটি করো ▶") {
            val t = typed.text.toString().trim()
            if (t.isNotEmpty()) { heard.text = "আপনি লিখলেন: $t"; dispatch(t) }
        })
        langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        talkCard.addView(langRow)
        root.addView(talkCard)

        // সেটআপ কার্ড
        val setup = card()
        setup.addView(label("সেটআপ", 18f, bold = true))
        setup.addView(label("১) অ্যাক্সেসিবিলিটি চালু করুন (নোভিকাকে স্ক্রিন পড়া ও ট্যাপের অনুমতি)। চালু না হলে: Settings → Apps → নোভিকা → ⋮ → Allow restricted settings।", 13f, MUTED)
            .apply { setPadding(0, dp(6), 0, 0) })
        setup.addView(chip("অ্যাক্সেসিবিলিটি সেটিংস খুলুন") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        setup.addView(label("২) ঐচ্ছিক অনুমতি — যে ফিচার চান শুধু সেটার জন্য দিন:", 13f, MUTED).apply { setPadding(0, dp(12), 0, 0) })
        val permRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        permRow.addView(chip("👥 কন্টাক্ট (নাম বলে কল/মেসেজ)", 0xFF2A3354.toInt()) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 3)
        })
        permRow.addView(chip("📞 সরাসরি কল ও 💬 এসএমএস", 0xFF2A3354.toInt()) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS), 4)
        })
        permRow.addView(chip("🔆 ব্রাইটনেস কন্ট্রোল", 0xFF2A3354.toInt()) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:$packageName")))
        })
        setup.addView(permRow)
        val sw = Switch(this).apply {
            text = "ভাসমান মাইক বাটন (যেকোনো অ্যাপের ওপরে)"
            setTextColor(TEXT)
            isChecked = prefs.getBoolean("bubble", true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("bubble", on).apply()
                NovikaService.instance?.refreshBubble()
            }
            setPadding(0, dp(14), 0, 0)
        }
        setup.addView(sw)
        val ask = Switch(this).apply {
            text = "পাঠানো/পোস্টের আগে জিজ্ঞেস করো"
            setTextColor(TEXT)
            isChecked = prefs.getBoolean("askBeforeSend", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("askBeforeSend", on).apply() }
            setPadding(0, dp(14), 0, 0)
        }
        setup.addView(ask)
        setup.addView(label("বন্ধ থাকলে: নোভিকা পাঠানোর আগে ৩ সেকেন্ড দেখায়, ⏹ চাপলে বা 🎤 চেপে “থামো” বললে থামে। চালু থাকলে জিজ্ঞেস করে, আপনি “হ্যাঁ” বা “না” বললেই হয়। টাকা-পয়সা বা ডিলিটের আগে সবসময় জিজ্ঞেস করে।", 12f, MUTED)
            .apply { setPadding(0, dp(6), 0, 0) })
        root.addView(setup)

        val cmds = card()
        cmds.addView(label("কী কী বলতে পারেন", 18f, bold = true))
        cmds.addView(label("সব কমান্ড AI ছাড়া, ফ্রি, সঙ্গে সঙ্গে চলে — বাংলা, English বা মিশিয়ে বললেও হয়।", 12f, MUTED).apply { setPadding(0, dp(4), 0, dp(2)) })
        fun section(title: String, body: String) {
            val head = label("▸ $title", 15f, ACCENT, bold = true).apply { setPadding(0, dp(12), 0, 0) }
            val text = label(body, 13f, MUTED).apply { setPadding(0, dp(4), 0, 0); visibility = View.GONE }
            head.setOnClickListener { text.visibility = if (text.visibility == View.GONE) View.VISIBLE else View.GONE }
            cmds.addView(head); cmds.addView(text)
        }
        section("অ্যাপ খোলা", "• ফেসবুক ওপেন করো · open Facebook · ওপেন ফেসবুক · শুধু “ইউটিউব”\n• যেকোনো ইনস্টল করা অ্যাপের নাম (বাংলা বা English) — পাঠাও, দারাজ, ক্যামেরা, গ্যালারি…")
        section("সার্চ ও প্লে", "• ইউটিউবে আরিজিত সিং সার্চ করো\n• সার্চ লোফি গান (স্ক্রিনে সার্চ বার থাকলে লিখে সার্চ করে)\n• ইউটিউবে তুমি আমার প্লে করো · প্লে despacito (স্ক্রিনের টাইটেল মিলিয়ে চালায়)\n• গুগলে বাংলাদেশের রাজধানী সার্চ করো\n• ফেসবুক/ম্যাপস/প্লে স্টোর/ক্রোম/স্পটিফাই — “… সার্চ …”")
        section("স্ক্রিন নিয়ন্ত্রণ", "• স্ক্রল ডাউন / আপ / একদম উপরে\n• পেছনে যাও · হোমে যাও · রিসেন্ট · নোটিফিকেশন · কুইক সেটিংস\n• “সেন্ড চাপো”, “লাইক”, “ডাউনলোড”, “ওকে” — স্ক্রিনের যেকোনো লেখা বললেই সেটাতে ক্লিক\n• টাইপ করো hello · কপি · পেস্ট · সব সিলেক্ট · এন্টার\n• স্ক্রিন পড়ো — স্ক্রিনের লেখা পড়ে শোনায়")
        section("নম্বর মোড (বাটন যত খুশি)", "• বলুন “শো নাম্বার” — পুরো স্ক্রিনে বাটনের ওপর নম্বর বসবে।\n• এরপর শুধু নম্বর বলুন: ৫ / পাঁচ / ফাইভ / five — “ক্লিক” বলতে হবে না, সরাসরি সেই বাটনে চাপ পড়বে।\n• মাইক নিজে থেকে বারবার চালু হতে থাকবে (এই মোডে প্রতিবার Google-এর ছোট শব্দ হয়)।\n• স্ক্রল করলে বা পেজ বদলালে নম্বর নিজে নতুন করে বসে যায়।\n• বন্ধ করতে বলুন “ক্লোজ নাম্বার” (অথবা ✖ বাটন/⏹ থামাও)। টানা ৩ বার কিছু না শুনলে নিজেই বন্ধ হয়।\n• ১–৫০ পর্যন্ত বাংলা (সাত, আট…), English (seven, eight…) ও বাংলায় লেখা English (সেভেন, এইট…) বোঝে।")
        section("ফেসবুক ও অন্যান্য অ্যাপের সেকশন", "• ফেসবুক: “open my Facebook profile” / “ফেসবুক প্রোফাইল” · “ফেসবুক রিলস” · “ফেসবুক নোটিফিকেশন” · “ফেসবুক মেনু” · “ফেসবুক পোস্ট” (নতুন পোস্ট বক্স খোলে — তারপর বলুন “টাইপ করো …” এবং “পোস্ট চাপো”) · ফেসবুক হোম / ফ্রেন্ডস / মার্কেটপ্লেস / ওয়াচ / স্টোরি\n• ইনস্টাগ্রাম: রিলস · প্রোফাইল · নোটিফিকেশন · ইনবক্স · হোম\n• ইউটিউব: শর্টস · সাবস্ক্রিপশন · লাইব্রেরি · হোম\n• হোয়াটসঅ্যাপ: চ্যাট · স্ট্যাটাস · কলস\n• ছবি তোলো — ক্যামেরা খুলে শাটার চাপে\n(ফেসবুকের ভাষা/ভার্সন ভেদে ট্যাবের নাম আলাদা হলে কখনো না-ও পেতে পারে)")
        section("যোগাযোগ (কল ও মেসেজ)", "• রাহিমকে কল করো · call Rahim · ০১৭… এ কল করো (সাধারণ ফোন কল)\n• হোয়াটসঅ্যাপে রাহিমকে অডিও কল করো · রাহিমকে ভিডিও কল করো\n• মেসেঞ্জারে রাহিমকে কল করো / ভিডিও কল করো\n• রাহিমকে লেখো আমি আসছি (WhatsApp) · মেসেঞ্জারে রাহিমকে লেখো হ্যালো · রাহিমকে এসএমএস পাঠাও\n• নাম বাংলায় বললেও English নামের কন্টাক্ট/চ্যাট খোঁজে: “আকাশ” বললে Akash, Akas, Okash ইত্যাদি বানানে মিলিয়ে চ্যাট খোলে। কন্টাক্ট অনুমতি না দিলেও WhatsApp/Messenger-এর নিজের সার্চে খুঁজে নেয়।\n• পাঠানো/কলের আগে ৩ সেকেন্ড প্রিভিউ — ⏹ চাপলে বাতিল\n• মিরপুর ডিরেকশন / navigate to Dhanmondi")
        section("টুলস ও টাইমার", "• ৫ মিনিটের টাইমার · টাইমার থামাও (পজ) · টাইমার কন্টিনিউ করো · টাইমার বন্ধ করো · টাইমার কত বাকি\n• সকাল ৭টায় অ্যালার্ম\n• ৫ গুণ ৭ কত · 12 plus 8\n• কয়টা বাজে · আজ কত তারিখ · ব্যাটারি কত\n• গান থামাও · পরের গান · আগের গান")
        section("AI লাগে (জটিল কাজ)", "যা ওপরের কোনো নিয়মে মেলে না — যেমন “ফেসবুকে এই কথা পোস্ট করো”, “মেসেঞ্জারে রাহিমকে লেখো…”, “সেটিংসে গিয়ে অমুক বদলাও”। তখনই শুধু AI স্ক্রিন পড়ে ধাপে ধাপে করে।")
        root.addView(cmds)

        // প্রোভাইডার কার্ড
        val prov = card()
        prov.addView(label("AI প্রোভাইডার", 18f, bold = true))
        prov.addView(label("ওপরেরটি আগে চলে। একটির লিমিট শেষ হলে কাজের মাঝখান থেকেই পরেরটিতে চলে যায়।", 13f, MUTED)
            .apply { setPadding(0, dp(6), 0, dp(4)) })
        providerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        prov.addView(providerList)
        prov.addView(chip("＋ প্রোভাইডার যোগ করুন") { pickPreset() })
        root.addView(prov)

        root.addView(label(
            "কাজ চলার সময় স্ক্রিনের লেখা আপনার বাছাই করা AI কোম্পানির সার্ভারে যায় (পাসওয়ার্ড ঘর বাদে)। key শুধু এই ফোনে থাকে। পাঠানো/পোস্ট/ডিলিটের আগে নোভিকা সবসময় জিজ্ঞেস করে।",
            12f, MUTED).apply { setPadding(0, dp(18), 0, 0) })

    }

    override fun onResume() {
        super.onResume()
        refreshChips()
        refreshProviders()
        refreshLang()
    }

    private fun refreshLang() {
        langRow.removeAllViews()
        val cur = Voice.lang(this)
        for ((k, t) in listOf("bn" to "বাংলা", "en" to "English", "both" to "উভয়")) {
            langRow.addView(chip(t, if (cur == k) ACCENT else 0xFF2A3354.toInt()) {
                prefs.edit().putString("lang", k).apply()
                refreshLang()
            })
        }
    }

    private fun refreshChips() {
        statusChips.removeAllViews()
        val acc = NovikaService.instance != null
        val ai = Providers.active(this).isNotEmpty()
        statusChips.addView(chip(if (acc) "✅ অ্যাক্সেসিবিলিটি" else "❌ অ্যাক্সেসিবিলিটি", if (acc) GOOD else BAD) {})
        statusChips.addView(chip(if (ai) "✅ AI প্রস্তুত" else "❌ AI নেই", if (ai) GOOD else BAD) {})
    }

    // ---------------- প্রোভাইডার ব্যবস্থাপনা ----------------

    private fun refreshProviders() {
        providerList.removeAllViews()
        val list = Providers.load(this)
        if (list.isEmpty()) {
            providerList.addView(label("এখনো কোনো প্রোভাইডার নেই।", 14f, MUTED))
        }
        list.forEachIndexed { i, p ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
            val state = if (!p.enabled) "বন্ধ" else if (p.key.isBlank()) "key নেই" else "চালু"
            row.addView(label("${i + 1}. ${p.name}  ·  $state", 16f, bold = true))
            row.addView(label("${p.model}  ·  আজ ${Providers.usageToday(this, p.id)}টি অনুরোধ", 12f, MUTED))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(chip(if (p.enabled) "বন্ধ করুন" else "চালু করুন", 0xFF2A3354.toInt()) {
                save(list.also { it[i] = p.copy(enabled = !p.enabled) })
            })
            actions.addView(chip("টেস্ট", 0xFF2A3354.toInt()) { test(p) })
            actions.addView(chip("✎", 0xFF2A3354.toInt()) { form(p.name, p.type, p.baseUrl, p.model, p.key, p) })
            if (i > 0) actions.addView(chip("↑", 0xFF2A3354.toInt()) {
                save(list.also { val x = it.removeAt(i); it.add(i - 1, x) })
            })
            if (i < list.size - 1) actions.addView(chip("↓", 0xFF2A3354.toInt()) {
                save(list.also { val x = it.removeAt(i); it.add(i + 1, x) })
            })
            actions.addView(chip("🗑", BAD) {
                AlertDialog.Builder(this).setMessage("${p.name} মুছে ফেলবেন?")
                    .setPositiveButton("মুছুন") { _, _ -> save(list.also { it.removeAt(i) }) }
                    .setNegativeButton("না", null).show()
            })
            val scroller = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(actions) }
            row.addView(scroller)
            providerList.addView(row)
        }
    }

    private fun save(list: List<Provider>) {
        Providers.save(this, list)
        refreshProviders()
        refreshChips()
    }

    private fun pickPreset() {
        val names = Providers.PRESETS.map { it.name }.toTypedArray()
        AlertDialog.Builder(this).setTitle("কোন প্রোভাইডার?")
            .setItems(names) { _, which ->
                val p = Providers.PRESETS[which]
                form(p.name, p.type, p.baseUrl, p.model, "", null)
            }.show()
    }

    /** যোগ বা সম্পাদনা ফর্ম */
    private fun form(name: String, type: String, baseUrl: String, model: String, key: String, existing: Provider?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val fName = field("নাম", value = name)
        val fUrl = field("Base URL (OpenAI-সামঞ্জস্যপূর্ণ)", value = baseUrl)
        val fModel = field("মডেলের নাম", value = model)
        val fKey = field("API key", secret = true, value = key)
        box.addView(fName)
        if (type == "openai") box.addView(fUrl)
        box.addView(fModel)
        box.addView(fKey)
        AlertDialog.Builder(this).setTitle(if (existing == null) "প্রোভাইডার যোগ" else "সম্পাদনা")
            .setView(box)
            .setPositiveButton("সেভ") { _, _ ->
                val p = Provider(
                    existing?.id ?: Providers.newId(), fName.text.toString().trim().ifBlank { "প্রোভাইডার" }, type,
                    fUrl.text.toString().trim(), fModel.text.toString().trim(), fKey.text.toString().trim(),
                    existing?.enabled ?: true
                )
                val list = Providers.load(this)
                val idx = list.indexOfFirst { it.id == p.id }
                if (idx >= 0) list[idx] = p else list.add(p)
                save(list)
            }
            .setNegativeButton("বাতিল", null).show()
    }

    private fun test(p: Provider) {
        if (p.key.isBlank()) { Toast.makeText(this, "আগে key দিন", Toast.LENGTH_SHORT).show(); return }
        Toast.makeText(this, "${p.name} পরীক্ষা করছি…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                val ping = org.json.JSONArray().put(org.json.JSONObject()
                    .put("name", "finish").put("description", "শেষ")
                    .put("parameters", org.json.JSONObject().put("type", "object")
                        .put("properties", org.json.JSONObject().put("message", org.json.JSONObject().put("type", "string")))
                        .put("required", org.json.JSONArray().put("message"))))
                val d = Llm.decide(p, "Call finish with message 'ok'.", "ping", emptyList(), ping)
                if (d.name == "finish" || d.text.isNotBlank()) "✅ ${p.name} ঠিকভাবে কাজ করছে" else "⚠️ ${p.name} উত্তর দিয়েছে, কিন্তু টুল চালায়নি"
            } catch (e: Llm.ApiError) {
                when (e.code) {
                    401, 403 -> "❌ ${p.name}: key ঠিক নয় (${e.code})"
                    404 -> "❌ ${p.name}: মডেলের নাম বা URL ভুল"
                    429 -> "⚠️ ${p.name}: ফ্রি লিমিট শেষ"
                    else -> "❌ ${p.name}: ত্রুটি ${e.code} ${e.body.take(120)}"
                }
            } catch (e: Exception) {
                "❌ ${p.name}: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    // ---------------- কথা বলা ----------------

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = tts.setLanguage(Locale("bn", "BD")) >= TextToSpeech.LANG_AVAILABLE
    }

    private fun listen() {
        tts.stop()
        try {
            startActivityForResult(Voice.intent(this), SPEECH)
        } catch (e: ActivityNotFoundException) {
            reply("কথা বোঝার সার্ভিস পাওয়া যায়নি। Google অ্যাপ ইনস্টল বা আপডেট করুন, অথবা নিচের ঘরে লিখুন।")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SPEECH || resultCode != RESULT_OK) return
        val alts = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        if (alts.isEmpty()) return
        heard.text = "আপনি বললেন: ${alts[0]}"
        dispatch(alts)
    }

    private fun dispatch(said: String) = dispatch(listOf(said))

    private fun dispatch(alts: List<String>) {
        val service = NovikaService.instance
        if (service == null) {
            reply("আগে অ্যাক্সেসিবিলিটি চালু করুন (সেটআপ কার্ড দেখুন)।")
            return
        }
        NovikaService.lastHeard = alts[0]
        reply("ঠিক আছে")
        service.handleCommand(alts)
    }

    private fun reply(message: String) {
        answer.text = message
        if (ttsReady) tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    override fun onDestroy() {
        tts.shutdown()
        super.onDestroy()
    }
}
