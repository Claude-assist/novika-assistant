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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.provider.ContactsContract
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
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
        const val STROKE = 0xFF2F3A63.toInt()
    }

    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private lateinit var root: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var scrim: View
    private lateinit var drawerView: LinearLayout
    private var drawerOpen = false
    private val cards = LinkedHashMap<String, View>()
    private lateinit var qaList: LinearLayout
    private lateinit var qaQ: EditText
    private lateinit var qaA: EditText
    private var qaEditing = -1
    private var banglaVoiceOk = true
    private var draft = Macros.Macro(0L, "", "", emptyList())
    private lateinit var meName: EditText
    private lateinit var meTrig: EditText
    private lateinit var meSteps: LinearLayout
    private lateinit var macroList: LinearLayout
    private lateinit var remList: LinearLayout
    private lateinit var remText: EditText
    private lateinit var remWhen: TextView
    private var remAt = 0L
    private var remDaily = false
    private lateinit var heard: TextView
    private lateinit var answer: TextView
    private lateinit var statusChips: LinearLayout
    private lateinit var updateBanner: TextView
    private var insetTop = 0
    private lateinit var providerList: LinearLayout
    private lateinit var langRow: LinearLayout

    private val prefs get() = getSharedPreferences("novika", MODE_PRIVATE)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------- UI সহায়ক ----------------

    private fun bg(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    private fun label(text: String, size: Float, color: Int = TEXT, bold: Boolean = false, center: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            if (center) gravity = Gravity.CENTER
        }

    private val permViews = ArrayList<Pair<() -> Boolean, TextView>>()

    private fun permItem(icon: String, title: String, ok: () -> Boolean, act: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg(0xFF0F1426.toInt(), 14, STROKE)
            setPadding(dp(12), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        row.addView(label(icon, 18f).apply { setPadding(0, 0, dp(10), 0) })
        row.addView(label(title, 14f), LinearLayout.LayoutParams(0, -2, 1f))
        val pill = TextView(this).apply { textSize = 12f; gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(6)) }
        row.addView(pill)
        permViews.add(ok to pill)
        row.setOnClickListener { act() }
        return row
    }

    private fun refreshPerms() {
        for ((ok, pill) in permViews) {
            val on = runCatching { ok() }.getOrDefault(false)
            pill.text = if (on) "✓ চালু" else "চালু করুন"
            pill.setTextColor(if (on) GOOD else Color.WHITE)
            pill.background = if (on) bg(0x223DD68C, 10, GOOD) else bg(ACCENT, 10, 0x66FFFFFF)
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(CARD, 20, STROKE)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(14) }
    }

    private fun chip(text: String, color: Int = ACCENT, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = bg(color, 12, 0x66FFFFFF)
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
        background = bg(0xFF0F1426.toInt(), 12, STROKE)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = InputType.TYPE_CLASS_TEXT or
            (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    }

    // ---------------- স্ক্রিন ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(this)
        tts = TextToSpeech(this, this)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(36))
        }
        scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; addView(root) }
        frame = FrameLayout(this).apply { setBackgroundColor(BG) }
        // স্ক্রল না হওয়া হেডার (☰ + নাম) — স্ট্যাটাস বারের নিচে বসে
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }
        topBar.addView(TextView(this).apply {
            text = "☰"; textSize = 28f; setTextColor(TEXT); setPadding(0, 0, dp(16), 0)
            setOnClickListener { drawer(true) }
        })
        topBar.addView(label("Novika", 30f, bold = true))
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(label("build ${Updater.current(this)}", 11f, MUTED))
        column.addView(topBar, LinearLayout.LayoutParams(-1, -2))
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(column, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        frame.setOnApplyWindowInsetsListener { _, ins ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = ins.getInsets(android.view.WindowInsets.Type.systemBars()); top = i.top; bottom = i.bottom
            } else {
                @Suppress("DEPRECATION") run { top = ins.systemWindowInsetTop; bottom = ins.systemWindowInsetBottom }
            }
            insetTop = top
            column.setPadding(0, top, 0, bottom)
            if (::drawerView.isInitialized) drawerView.setPadding(dp(20), top + dp(24), dp(20), dp(20))
            ins
        }
        if (savedInstanceState == null) showSplash()
        updateBanner = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE); visibility = View.GONE
            background = bg(0xFF2E7D5B.toInt(), 14)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        root.addView(updateBanner)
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
        answer = label("মাইক চেপে বলুন", 16f, center = true)
            .apply { setPadding(0, dp(6), 0, dp(4)) }
        talkCard.addView(heard)
        talkCard.addView(answer)
        langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        talkCard.addView(langRow)
        root.addView(talkCard)
        cards["talk"] = talkCard

        // সেটআপ কার্ড
        val setup = card()
        setup.addView(label("সেটআপ", 18f, bold = true))
        setup.addView(label("অনুমতি", 16f, bold = true).apply { setPadding(0, dp(10), 0, dp(2)) })
        fun later() { for (d in longArrayOf(1200, 3500, 8000)) frame.postDelayed({ refreshPerms() }, d) }
        fun has(vararg p: String) = p.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        setup.addView(permItem("♿", "অ্যাক্সেসিবিলিটি (জরুরি)", { NovikaService.instance != null }) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        setup.addView(permItem("🎤", "মাইক", { has(Manifest.permission.RECORD_AUDIO) }) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); later()
        })
        setup.addView(permItem("👥", "কন্টাক্ট", { has(Manifest.permission.READ_CONTACTS) }) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 3); later()
        })
        setup.addView(permItem("📞", "কল ও এসএমএস", { has(Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS) }) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS), 4); later()
        })
        setup.addView(permItem("📵", "কল ধরা/কাটা", { has(Manifest.permission.ANSWER_PHONE_CALLS) }) {
            requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 5); later()
        })
        setup.addView(permItem("📍", "লোকেশন (SOS)", { has(Manifest.permission.ACCESS_FINE_LOCATION) }) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 6); later()
        })
        setup.addView(permItem("🔆", "ব্রাইটনেস", { Settings.System.canWrite(this) }) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:$packageName")))
        })
        setup.addView(permItem("🔔", "নোটিফিকেশন পড়া", { NotifService.enabled(this) }) {
            runCatching { startActivity(NotifService.settingsIntent()) }
        })
        setup.addView(permItem("🔕", "Do Not Disturb", { Quiet.policyOk(this) }) {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } catch (e: Exception) {}
        })
        setup.addView(permItem("🔋", "ব্যাটারি সীমাবদ্ধতা বন্ধ", {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
        }) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) {}
            }
        })
        refreshPerms()
        setup.addView(Switch(this).apply {
            text = "নতুন মেসেজ/কল এলে পড়ে শোনাও"
            setTextColor(TEXT)
            isChecked = prefs.getBoolean("notifRead", false)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("notifRead", on).apply()
                if (on && !NotifService.enabled(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Notification access-এ Novika চালু করুন", Toast.LENGTH_LONG).show()
                    runCatching { startActivity(NotifService.settingsIntent()) }
                }
            }
            setPadding(0, dp(14), 0, 0)
        })
        setup.addView(label("জরুরি (SOS) নম্বর", 14f, bold = true).apply { setPadding(0, dp(14), 0, 0) })
        val sosField = field("যেমন: 01711xxxxxx, 01811xxxxxx", value = prefs.getString("sos_numbers", "") ?: "")
        sosField.inputType = InputType.TYPE_CLASS_PHONE
        sosField.addTextChangedListener(onText { prefs.edit().putString("sos_numbers", sosField.text.toString()).apply() })
        setup.addView(sosField)
        val bk = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bk.addView(chip("💾 ব্যাকআপ", 0xFF2A3354.toInt()) { backup() })
        bk.addView(chip("♻ রিস্টোর", 0xFF2A3354.toInt()) { restore() })
        setup.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bk) })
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
        setup.addView(seek("ভাসমান মাইকের স্বচ্ছতা", 20, 100, "balpha", 90, "%"))
        setup.addView(seek("ভাসমান মাইকের সাইজ", 30, 70, "bsize", 44, "dp"))
        root.addView(setup)
        cards["setup"] = setup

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
        section("নেক্সট / প্রিভিয়াস", "• ফেসবুক, ইনস্টাগ্রাম, ইউটিউব (রিলস/শর্টস/ফিড)-এ “next” বা “নেক্সট” বললে ওপরে স্ক্রল হয়ে পরের কনটেন্ট আসে; “previous” বললে আগেরটায় ফেরে। স্ক্রিনে “Next” নামের বাটন থাকলে সেটাই চাপে।")
        section("Q&A ডাটাবেজ", "• ☰ মেনু → Q&A Database-এ প্রশ্ন ও উত্তর যোগ করুন। পরে একই প্রশ্ন (বা ≥৫০% শব্দ মিললে) জিজ্ঞেস করলে নোভিকা ভয়েসে উত্তর দেয়। যত খুশি রাখা যায়।")
        section("ক্লিক: বাংলা ↔ English", "• স্ক্রিনের লেখা English হলেও বাংলায় বলুন। আগে বাংলা/ধ্বনি মিলিয়ে দেখে; না মিললে কথাটি ইংরেজিতে অনুবাদ করে (ইন্টারনেট লাগে, শুধু ওই ছোট বাক্যটি Google Translate-এ যায়) আবার মেলায়; তারপরও না মিললে AI-কে দেয়।")
        section("Actions (নিজের বানানো কমান্ড)", "• ☰ মেনু → Actions → ＋ নতুন Action। নাম ও ট্রিগার বাক্য লিখুন, তারপর ধাপ যোগ করুন: অ্যাপ খোলো · চ্যাট/কন্টাক্ট খোলো (লিস্ট থেকেও বাছা যায়) · বাটনে ক্লিক (Voice call, Video call, Send…) · স্ক্রল · অপেক্ষা · টাইপ · ভয়েসে বলো · সার্চ।\n• অথবা “● স্ক্রিন থেকে রেকর্ড” চেপে নিজে একবার কাজটা করুন — অ্যাপ খোলা, ক্লিক, স্ক্রল, টাইপ নোভিকা নিজে শিখে নেয়। ওপরের 💾 Save চাপলে ধাপগুলো ফিরে আসে, সম্পাদনা করে সেভ করুন।\n• উদাহরণ: ট্রিগার “আমার মাকে হোয়াটসঅ্যাপে অডিও কল দাও” → ধাপ ১ চ্যাট খোলো (WhatsApp, মা) → ধাপ ২ ক্লিক “Voice call”।\n• পরে ট্রিগারের ≥৫০% শব্দ বললেই চলবে। ⏹ চাপলে মাঝপথে থামে।")
        section("＋ বাটন দিয়ে ধাপ বানানো (প্রস্তাবিত)", "• Actions → নতুন Action → “＋ বাটন দিয়ে ধাপ বানান”। নোভিকা সঙ্গে সঙ্গে হোমে নিয়ে যায় (চালানোর সময়ও প্রথমে হোমে আসবে)।\n• আপনি স্বাভাবিকভাবে স্ক্রল/স্লাইড করে অ্যাপ খুঁজুন। যে ধাপ সেভ করতে চান তার আগে ওপরের ＋ যোগ চাপুন → “এলিমেন্ট ট্যাপ” → এবার যে আইকন/বাটনে ট্যাপ করবেন সেটাই সেভ হবে ও চলবে। সব ট্যাপ সেভ হয় না — শুধু যেগুলো আপনি ＋ দিয়ে বলবেন।\n• হোমের অ্যাপ আইকন সেভ হলে ধাপ হয় “অ্যাপ খোলো”। অন্য এলিমেন্ট নাম ও আইডি দিয়ে সেভ হয় (পিক্সেল নয়), তাই WhatsApp-এর সার্চ আইকন সহজেই খুঁজে পায়।\n• ＋ মেনুতে আরও আছে: স্ক্রল নিচে/ওপরে, ফিল্ডে লেখা সেভ (আগে ফিল্ডে লিখে নিন), এন্টার, অপেক্ষা, পেছনে, হোম।\n• নিরাপত্তা: চালানোর সময় অ্যাপ/বাটন না পেলে ভুল জায়গায় ট্যাপ না করে Action থেমে গিয়ে কোন ধাপে আটকেছে জানায়।")
        section("হুবহু টাচ রেকর্ড", "• Actions → ✋ হুবহু টাচ রেকর্ড: স্ক্রিনে হালকা সাদা পর্দা আসে। আপনি যেখানে ট্যাপ/লং-প্রেস/সোয়াইপ করবেন, প্রতিটির সঠিক জায়গা (পিক্সেল), পথ, সময় ও আগের ছোঁয়ার সঙ্গে বিরতি সংরক্ষণ হয়। আঙুল ছাড়লেই ছোঁয়াটি অ্যাপে চালিয়ে দেওয়া হয় (তাই টানার সময় স্ক্রিন নড়বে না, ছাড়লে নড়বে)।\n• ⬅ / 🏠 বাটন দিয়ে পেছনে/হোম রেকর্ড করুন (সিস্টেম জেসচার ধরা যায় না)। 💾 Save চাপলে ধাপ আসে।\n• চালানোর সময় ঠিক ওই জায়গায় ওই পথে ওই সময়ে ছোঁয়া পড়ে। অ্যাপের লেআউট/কনটেন্ট বদলালে ছোঁয়া অন্য জায়গায় পড়তে পারে। চলার সময় নোভিকার বক্স/মাইক ছোঁয়া আটকায় না, কিন্তু মাঝপথে থামানোও যায় না।")
        section("Reminders", "• ☰ মেনু → Reminders: লেখা + তারিখ/সময় বাছুন (চাইলে প্রতিদিন)। সময় হলে শব্দ করে ৩ বার ভয়েসে পড়ে শোনায়। ফোন রিস্টার্ট হলেও থাকে।")
        section("ভাসমান মাইক", "• Setup-এ স্লাইডার দিয়ে মাইক আইকনের স্বচ্ছতা ও সাইজ বদলান। টেনে সরানো যায়।")
        section("AI লাগে (জটিল কাজ)", "যা ওপরের কোনো নিয়মে মেলে না — যেমন “ফেসবুকে এই কথা পোস্ট করো”, “মেসেঞ্জারে রাহিমকে লেখো…”, “সেটিংসে গিয়ে অমুক বদলাও”। তখনই শুধু AI স্ক্রিন পড়ে ধাপে ধাপে করে।")
        root.addView(cmds)
        cards["cmds"] = cmds

        // প্রোভাইডার কার্ড
        val prov = card()
        prov.addView(label("AI প্রোভাইডার", 18f, bold = true))
        providerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        prov.addView(providerList)
        prov.addView(chip("＋ প্রোভাইডার যোগ করুন") { pickPreset() })
        root.addView(prov)
        cards["prov"] = prov

        val qa = qaCard()
        root.addView(qa)
        cards["qa"] = qa
        val macros = macrosCard(); root.addView(macros); cards["macros"] = macros
        val medit = meditCard(); root.addView(medit); cards["medit"] = medit
        val remind = remindCard(); root.addView(remind); cards["remind"] = remind
        val nick = nickCard(); root.addView(nick); cards["nick"] = nick
        val quiet = quietCard(); root.addView(quiet); cards["quiet"] = quiet
        val upd = updateCard(); root.addView(upd); cards["update"] = upd
        val log = logCard(); root.addView(log); cards["log"] = log
        val note = label("স্ক্রিনের লেখা আপনার বাছাই করা AI সার্ভারে যায় (পাসওয়ার্ড ঘর বাদে)। key শুধু এই ফোনে থাকে।", 11f, MUTED).apply { setPadding(0, dp(18), 0, 0) }
        root.addView(note)
        cards["note"] = note
        buildDrawer()
        showPage("home")
        refreshQa()
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS")
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)

    }

    override fun onResume() {
        super.onResume()
        runCatching { Quiet.tick(this); if (::quietList.isInitialized) refreshQuiet() }
        refreshPerms()
        if (prefs.getString("pending_page", null) == "medit") {
            prefs.edit().remove("pending_page").apply()
            prefs.getString("macro_draft", null)?.let { runCatching { draft = Macros.fromJson(org.json.JSONObject(it)) } }
            val rec = Macros.stepsFromJson(prefs.getString("macro_recorded", null))
            draft = draft.copy(steps = draft.steps + rec)
            prefs.edit().remove("macro_draft").remove("macro_recorded").apply()
            fillEditor()
            showPage("medit")
        }
        refreshChips()
        refreshProviders()
        refreshLang()
        checkUpdate(false)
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

    // ---------------- মেনু (স্লাইড বার) ----------------

    private fun buildDrawer() {
        scrim = View(this).apply {
            setBackgroundColor(0x99000000.toInt()); visibility = View.GONE
            setOnClickListener { drawer(false) }
        }
        frame.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        drawerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(20), insetTop + dp(24), dp(20), dp(20))
        }
        drawerView.addView(label("Novika", 26f, bold = true))
        drawerView.addView(label("মেনু", 13f, MUTED).apply { setPadding(0, 0, 0, dp(8)) })
        for ((title, key) in listOf("🏠  Home" to "home", "💬  Q&A Database" to "qa", "⚡  Actions (Macros)" to "macros", "⏰  Reminders" to "remind", "🌙  নীরব সময় (Quiet)" to "quiet", "🏷  Nicknames (ডাকনাম)" to "nick", "🧾  লগ (Log)" to "log", "📖  Manual" to "cmds", "⚙  Setup" to "setup", "🤖  AI Providers" to "prov", "🔄  আপডেট" to "update")) {
            val item = label(title, 16f).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                setOnClickListener { showPage(key); drawer(false) }
            }
            drawerItems[key] = item
            drawerView.addView(item)
        }
        paintDrawer("home")
        frame.addView(drawerView, FrameLayout.LayoutParams(dp(280), -1))
        drawerView.translationX = -dp(300).toFloat()
    }

    private val drawerItems = LinkedHashMap<String, TextView>()

    private fun paintDrawer(active: String) {
        for ((k, v) in drawerItems) {
            val on = k == active
            v.background = bg(if (on) 0x336C63FF else 0xFF0F1426.toInt(), 14, if (on) ACCENT else STROKE)
            v.setTextColor(if (on) Color.WHITE else TEXT)
        }
    }

    private fun drawer(open: Boolean) {
        drawerOpen = open
        scrim.visibility = if (open) View.VISIBLE else View.GONE
        drawerView.animate().translationX(if (open) 0f else -dp(300).toFloat()).setDuration(200).start()
    }

    private fun showPage(key: String) {
        for ((k, v) in cards) {
            val homeSet = setOf("talk", "setup", "cmds", "prov", "note")
            v.visibility = if (key == "home") (if (k in homeSet) View.VISIBLE else View.GONE) else (if (k == key) View.VISIBLE else View.GONE)
        }
        if (key == "log") refreshLog()
        if (key == "nick") refreshNicks()
        if (key == "quiet") refreshQuiet()
        if (key == "update") refreshUpdatePage()
        paintDrawer(key)
        scroll.scrollTo(0, 0)
    }

    override fun onBackPressed() {
        if (drawerOpen) drawer(false) else super.onBackPressed()
    }

    // ---------------- স্প্ল্যাশ (টাইপিং ইফেক্ট) ----------------

    private fun showSplash() {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BG)
            isClickable = true
        }
        val logo = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.icon)
            alpha = 0f; scaleX = 0.6f; scaleY = 0.6f
            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110))
        }
        val name = label("", 34f, bold = true, center = true).apply { setPadding(0, dp(22), 0, 0) }
        val dev = label("", 13f, MUTED, center = true).apply { setPadding(dp(24), dp(14), dp(24), 0) }
        box.addView(logo); box.addView(name); box.addView(dev)
        frame.addView(box, FrameLayout.LayoutParams(-1, -1))
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(500).start()
        val n = "Novika"
        val d = "Developer By Ahasanul Haque Akash"
        var step = 0
        val tick = object : Runnable {
            override fun run() {
                step++
                when {
                    step <= n.length -> { name.text = n.substring(0, step) + "▌"; h.postDelayed(this, 120) }
                    step == n.length + 1 -> { name.text = n; h.postDelayed(this, 250) }
                    step <= n.length + 1 + d.length -> {
                        val k = step - n.length - 1
                        dev.text = d.substring(0, k) + "▌"
                        h.postDelayed(this, 52)
                    }
                    else -> {
                        dev.text = d
                        h.postDelayed({ box.animate().alpha(0f).setDuration(300).withEndAction { frame.removeView(box) }.start() }, 300)
                    }
                }
            }
        }
        h.postDelayed(tick, 450)
        box.setOnClickListener { box.animate().alpha(0f).setDuration(200).withEndAction { frame.removeView(box) }.start() }
    }

    // ---------------- আপডেট ----------------

    private lateinit var updStatus: TextView
    private lateinit var updDownload: TextView
    private var updUrl = ""

    private fun updateCard(): LinearLayout {
        val c = card()
        c.addView(label("🔄 আপডেট", 18f, bold = true))
        c.addView(label("বর্তমান ভার্সন: build-${Updater.current(this)}", 15f).apply { setPadding(0, dp(10), 0, 0) })
        updStatus = label("", 14f, MUTED).apply { setPadding(0, dp(6), 0, 0) }
        c.addView(updStatus)
        c.addView(chip("🔄 আপডেট চেক করুন") { refreshUpdatePage() })
        updDownload = chip("⬇ ডাউনলোড ও ইনস্টল", GOOD) { startInAppUpdate() }.apply { visibility = View.GONE }
        c.addView(updDownload)
        return c
    }

    private fun startInAppUpdate() {
        if (updUrl.isEmpty()) return
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Novika-কে ইনস্টলের অনুমতি দিন, তারপর ফিরে এসে আবার চাপুন", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) } catch (e: Exception) {}
            return
        }
        updDownload.isEnabled = false
        updStatus.setTextColor(MUTED)
        updStatus.text = "ডাউনলোড হচ্ছে… 0%"
        Thread {
            val f = Updater.download(this, updUrl) { p -> runOnUiThread { updStatus.text = "ডাউনলোড হচ্ছে… $p%" } }
            runOnUiThread {
                updDownload.isEnabled = true
                if (f == null) { updStatus.text = "ডাউনলোড হয়নি — ইন্টারনেট দেখে আবার চাপুন"; return@runOnUiThread }
                updStatus.text = "ইনস্টল শুরু হচ্ছে… ফোনের প্রশ্নে “ইনস্টল” চাপুন"
                if (!Updater.install(this, f)) updStatus.text = "ইনস্টল শুরু করা যায়নি"
            }
        }.start()
    }

    private fun refreshUpdatePage() {
        updStatus.text = "চেক করা হচ্ছে…"
        updDownload.visibility = View.GONE
        Thread {
            val r = Updater.latest()
            val cur = Updater.current(this)
            runOnUiThread {
                when {
                    r == null -> updStatus.text = "আপডেট দেখা গেল না — ইন্টারনেট দেখুন"
                    r.build > cur -> {
                        updStatus.text = "🔔 নতুন ভার্সন build-${r.build} এসেছে"
                        updStatus.setTextColor(GOOD)
                        updUrl = r.url
                        updDownload.visibility = View.VISIBLE
                    }
                    else -> { updStatus.text = "✓ আপনার ভার্সনই সর্বশেষ"; updStatus.setTextColor(MUTED) }
                }
            }
        }.start()
    }

    // ---------------- আপডেট চেক, ব্যাকআপ ----------------

    private fun checkUpdate(manual: Boolean) {
        if (!manual && System.currentTimeMillis() - prefs.getLong("upd_ts", 0L) < 6 * 3600_000L) return
        Thread {
            val r = Updater.latest()
            val cur = Updater.current(this)
            runOnUiThread {
                if (!manual || r != null) prefs.edit().putLong("upd_ts", System.currentTimeMillis()).apply()
                when {
                    r == null -> if (manual) Toast.makeText(this, "আপডেট দেখা গেল না (ইন্টারনেট দেখুন)", Toast.LENGTH_SHORT).show()
                    r.build > cur -> {
                        updateBanner.text = "🔔 নতুন ভার্সন build-${r.build} এসেছে (আপনারটা build-$cur) — ডাউনলোড করতে চাপুন"
                        updateBanner.visibility = View.VISIBLE
                        updateBanner.setOnClickListener { showPage("update") }
                    }
                    else -> { updateBanner.visibility = View.GONE; if (manual) Toast.makeText(this, "আপনার ভার্সনই সর্বশেষ (build-$cur)", Toast.LENGTH_SHORT).show() }
                }
            }
        }.start()
    }

    private val BACKUP_REQ = 21
    private val RESTORE_REQ = 22
    private val SKIP_KEYS = Regex("^(providers|key|use_.*|lim_.*|upd_ts|pending_page|macro_draft|macro_recorded)$")

    private fun backup() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "novika-backup.json")
        try { startActivityForResult(i, BACKUP_REQ) } catch (e: Exception) { Toast.makeText(this, "ফাইল বাছাই খোলা গেল না", Toast.LENGTH_SHORT).show() }
    }

    private fun restore() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try { startActivityForResult(i, RESTORE_REQ) } catch (e: Exception) { Toast.makeText(this, "ফাইল বাছাই খোলা গেল না", Toast.LENGTH_SHORT).show() }
    }

    private fun writeBackup(uri: android.net.Uri) {
        val data = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            if (SKIP_KEYS.matches(k) || v == null) continue
            val t = when (v) { is String -> "s"; is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; else -> continue }
            data.put(k, org.json.JSONObject().put("t", t).put("v", v))
        }
        val out = org.json.JSONObject().put("app", "novika").put("v", 1).put("data", data)
        contentResolver.openOutputStream(uri)?.use { it.write(out.toString(2).toByteArray()) }
        Toast.makeText(this, "ব্যাকআপ সেভ হলো (${data.length()}টি আইটেম)", Toast.LENGTH_LONG).show()
    }

    private fun readBackup(uri: android.net.Uri) {
        val txt = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return
        val o = org.json.JSONObject(txt)
        if (o.optString("app") != "novika") { Toast.makeText(this, "এটা নোভিকার ব্যাকআপ ফাইল নয়", Toast.LENGTH_LONG).show(); return }
        val d = o.getJSONObject("data")
        val e = prefs.edit()
        var n = 0
        for (k in d.keys()) {
            if (SKIP_KEYS.matches(k)) continue
            val it = d.getJSONObject(k)
            when (it.getString("t")) {
                "s" -> e.putString(k, it.getString("v"))
                "b" -> e.putBoolean(k, it.getBoolean("v"))
                "i" -> e.putInt(k, it.getInt("v"))
                "l" -> e.putLong(k, it.getLong("v"))
                "f" -> e.putFloat(k, it.getDouble("v").toFloat())
                else -> continue
            }
            n++
        }
        e.apply()
        Reminders.rescheduleAll(this)
        NovikaService.instance?.refreshBubble()
        Toast.makeText(this, "রিস্টোর হলো (${n}টি আইটেম)। অ্যাপ আবার খুলুন।", Toast.LENGTH_LONG).show()
    }

    // ---------------- স্লাইডার ----------------

    private fun seek(title: String, min: Int, max: Int, key: String, def: Int, unit: String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        val cur = prefs.getInt(key, def)
        val l = label("$title: $cur$unit", 13f, MUTED)
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = cur - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    prefs.edit().putInt(key, p + min).apply()
                    l.text = "$title: ${p + min}$unit"
                    NovikaService.instance?.refreshBubble()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(l)
        box.addView(sb)
        return box
    }

    // ---------------- Actions (Macros) ----------------

    private fun promptText(title: String, hint: String, number: Boolean = false, neutral: Pair<String, (EditText) -> Unit>? = null, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            this.hint = hint
            inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        val b = AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("যোগ করুন") { _, _ -> val t = et.text.toString().trim(); if (t.isNotEmpty()) onOk(t) }
            .setNegativeButton("বাতিল", null)
        if (neutral != null) b.setNeutralButton(neutral.first, null)
        val d = b.create()
        d.show()
        neutral?.let { n -> d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { n.second(et) } }
    }

    private fun macrosCard(): LinearLayout {
        val c = card()
        c.addView(label("Actions (Macros)", 18f, bold = true))
        c.addView(chip("＋ নতুন Action") {
            draft = Macros.Macro(System.currentTimeMillis(), "", "", emptyList())
            fillEditor()
            showPage("medit")
        })
        macroList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(macroList)
        refreshMacros(c)
        return c
    }

    private fun refreshMacros(unused: View? = null) {
        macroList.removeAllViews()
        val list = Macros.load(this)
        if (list.isEmpty()) macroList.addView(label("এখনো কোনো Action নেই।", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        for (m in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            row.addView(label("⚡ ${m.name}", 15f, bold = true))
            row.addView(label("ট্রিগার: “${m.trigger}” · ${m.steps.size}টি ধাপ", 13f, MUTED).apply { setPadding(0, dp(4), 0, 0) })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(chip("▶ চালাও", GOOD) {
                val svc = NovikaService.instance
                if (svc == null) Toast.makeText(this, "আগে অ্যাক্সেসিবিলিটি চালু করুন", Toast.LENGTH_SHORT).show()
                else { Thread { svc.runMacro(m) }.start(); Toast.makeText(this, "চালু হচ্ছে… অন্য অ্যাপে যাচ্ছি", Toast.LENGTH_SHORT).show() }
            })
            actions.addView(chip("✎", 0xFF2A3354.toInt()) { draft = m; fillEditor(); showPage("medit") })
            actions.addView(chip("🗑", BAD) {
                Macros.save(this, Macros.load(this).filter { it.id != m.id })
                refreshMacros()
            })
            row.addView(actions)
            macroList.addView(row)
        }
    }

    private fun meditCard(): LinearLayout {
        val c = card()
        c.addView(label("Action সম্পাদনা", 18f, bold = true))
        meName = field("Action-এর নাম (যেমন: মাকে অডিও কল)")
        meTrig = field("ট্রিগার বাক্য (যা বলবেন, যেমন: আমার মাকে হোয়াটসঅ্যাপে অডিও কল দাও)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        c.addView(meName)
        c.addView(meTrig)
        c.addView(label("ধাপসমূহ (ওপর থেকে নিচে ক্রমানুসারে চলবে):", 14f, MUTED).apply { setPadding(0, dp(12), 0, dp(4)) })
        meSteps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(meSteps)
        c.addView(chip("＋ ধাপ যোগ করুন") { syncDraft(); showStepMenu() })
        c.addView(chip("＋ বাটন দিয়ে ধাপ বানান (প্রস্তাবিত, সবচেয়ে নির্ভরযোগ্য)", GOOD) {
            syncDraft()
            val svc = NovikaService.instance
            if (svc == null) { Toast.makeText(this, "আগে অ্যাক্সেসিবিলিটি চালু করুন", Toast.LENGTH_SHORT).show(); return@chip }
            prefs.edit().putString("macro_draft", Macros.toJson(draft).toString()).apply()
            svc.startPick()
            Toast.makeText(this, "হোমে যাচ্ছি। ওপরের ＋ যোগ বাটন দিয়ে ধাপ সেভ করুন, শেষে 💾 Save", Toast.LENGTH_LONG).show()
        })
        c.addView(chip("● স্ক্রিন থেকে রেকর্ড করুন", BAD) {
            syncDraft()
            val svc = NovikaService.instance
            if (svc == null) { Toast.makeText(this, "আগে অ্যাক্সেসিবিলিটি চালু করুন", Toast.LENGTH_SHORT).show(); return@chip }
            prefs.edit().putString("macro_draft", Macros.toJson(draft).toString()).apply()
            svc.startRecording()
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(this, "রেকর্ড শুরু — এখন অ্যাপ খুলে কাজগুলো নিজে করুন, শেষে ওপরের 💾 Save চাপুন", Toast.LENGTH_LONG).show()
        })
        c.addView(chip("✋ হুবহু টাচ রেকর্ড (প্রতিটি ছোঁয়া, সোয়াইপ, সময়)", 0xFFB45CFF.toInt()) {
            syncDraft()
            val svc = NovikaService.instance
            if (svc == null) { Toast.makeText(this, "আগে অ্যাক্সেসিবিলিটি চালু করুন", Toast.LENGTH_SHORT).show(); return@chip }
            prefs.edit().putString("macro_draft", Macros.toJson(draft).toString()).apply()
            svc.startRecording(true)
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(this, "হুবহু রেকর্ড চালু — যেখানে ছোঁবেন/টানবেন সেটাই ধরা হবে। শেষে ওপরের 💾 Save", Toast.LENGTH_LONG).show()
        })
        c.addView(chip("💾 সেভ করুন", GOOD) {
            syncDraft()
            if (draft.name.isBlank() || draft.trigger.isBlank() || draft.steps.isEmpty()) {
                Toast.makeText(this, "নাম, ট্রিগার ও অন্তত একটি ধাপ লাগবে", Toast.LENGTH_SHORT).show(); return@chip
            }
            val l = Macros.load(this)
            val i = l.indexOfFirst { it.id == draft.id }
            if (i >= 0) l[i] = draft else l.add(draft)
            Macros.save(this, l)
            refreshMacros()
            showPage("macros")
        })
        c.addView(chip("✖ বাতিল", 0xFF2A3354.toInt()) { showPage("macros") })
        return c
    }

    private fun syncDraft() {
        draft = draft.copy(name = meName.text.toString().trim(), trigger = meTrig.text.toString().trim())
    }

    private fun fillEditor() {
        meName.setText(draft.name)
        meTrig.setText(draft.trigger)
        refreshSteps()
    }

    private fun refreshSteps() {
        meSteps.removeAllViews()
        if (draft.steps.isEmpty()) meSteps.addView(label("কোনো ধাপ নেই।", 13f, MUTED))
        draft.steps.forEachIndexed { i, st ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 12)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
            }
            row.addView(label("${i + 1}. ${Macros.describe(st)}", 14f))
            val a = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            a.addView(chip("↑", 0xFF2A3354.toInt()) { moveStep(i, -1) })
            a.addView(chip("↓", 0xFF2A3354.toInt()) { moveStep(i, 1) })
            a.addView(chip("🗑", BAD) { draft = draft.copy(steps = draft.steps.filterIndexed { k, _ -> k != i }); refreshSteps() })
            row.addView(a)
            meSteps.addView(row)
        }
    }

    private fun moveStep(i: Int, d: Int) {
        val j = i + d
        if (j !in draft.steps.indices) return
        val l = draft.steps.toMutableList()
        val t = l[i]; l[i] = l[j]; l[j] = t
        draft = draft.copy(steps = l)
        refreshSteps()
    }

    private fun addStep(st: Macros.Step) {
        draft = draft.copy(steps = draft.steps + st)
        refreshSteps()
    }

    private fun showStepMenu() {
        val items = arrayOf(
            "📱 অ্যাপ খোলো", "💬 চ্যাট/কন্টাক্ট খোলো (WhatsApp/Messenger)", "👆 বাটনে ক্লিক (লেখা দিয়ে)",
            "⬇ স্ক্রল নিচে", "⬆ স্ক্রল ওপরে", "⏳ অপেক্ষা", "⌨ লেখা টাইপ", "🔊 ভয়েসে বলো",
            "⬅ পেছনে", "🏠 হোম", "↵ এন্টার", "🔎 সার্চ করো"
        )
        AlertDialog.Builder(this).setTitle("কোন ধাপ যোগ করবেন?").setItems(items) { _, w ->
            when (w) {
                0 -> pickApp()
                1 -> pickChat()
                2 -> promptText("বাটনের লেখা (যেমন: Voice call, Video call, Send, Like, লাইক, Menu)", "বাটনের নাম") { addStep(Macros.Step("click", a = it)) }
                3 -> addStep(Macros.Step("scroll", a = "down"))
                4 -> addStep(Macros.Step("scroll", a = "up"))
                5 -> promptText("কত সেকেন্ড অপেক্ষা?", "যেমন: 3", number = true) { addStep(Macros.Step("wait", n = it.toIntOrNull()?.coerceIn(1, 60) ?: 2)) }
                6 -> promptText("কী লিখবে?", "লেখা") { addStep(Macros.Step("type", a = it)) }
                7 -> promptText("কী বলবে?", "বাক্য") { addStep(Macros.Step("say", a = it)) }
                8 -> addStep(Macros.Step("back"))
                9 -> addStep(Macros.Step("home"))
                10 -> addStep(Macros.Step("enter"))
                11 -> promptText("কী সার্চ করবে?", "সার্চের লেখা") { addStep(Macros.Step("search", a = it)) }
            }
        }.show()
    }

    private fun pickApp() {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }.sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this).setTitle("অ্যাপ বাছুন")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i -> addStep(Macros.Step("app", a = apps[i].second, b = apps[i].first)) }
            .show()
    }

    private fun pickChat() {
        AlertDialog.Builder(this).setTitle("কোন অ্যাপে?").setItems(arrayOf("WhatsApp", "Messenger")) { _, w ->
            val app = if (w == 0) "whatsapp" else "messenger"
            promptText("কন্টাক্ট/চ্যাটের নাম (বাংলা বা English)", "যেমন: মা বা Akash",
                neutral = "📇 কন্টাক্ট লিস্ট" to { et -> pickContact(et) }) { addStep(Macros.Step("chat", a = app, b = it)) }
        }.show()
    }

    private fun pickContact(target: EditText) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 3)
            Toast.makeText(this, "অনুমতি দিয়ে আবার চাপুন", Toast.LENGTH_SHORT).show()
            return
        }
        val names = sortedSetOf<String>()
        runCatching {
            contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) c.getString(0)?.let { names.add(it) }
            }
        }
        if (names.isEmpty()) { Toast.makeText(this, "কন্টাক্ট পাওয়া যায়নি", Toast.LENGTH_SHORT).show(); return }
        val arr = names.toTypedArray()
        AlertDialog.Builder(this).setTitle("কন্টাক্ট বাছুন").setItems(arr) { _, i -> target.setText(arr[i]) }.show()
    }

    // ---------------- Reminders ----------------

    private fun remindCard(): LinearLayout {
        val c = card()
        c.addView(label("Reminders", 18f, bold = true))
        remText = field("কী মনে করাতে হবে (যেমন: ওষুধ খাও)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        c.addView(remText)
        remWhen = label("সময় বাছা হয়নি", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) }
        c.addView(remWhen)
        c.addView(chip("🕒 তারিখ ও সময় বাছুন") {
            val now = Calendar.getInstance()
            DatePickerDialog(this, { _, y, mo, d ->
                TimePickerDialog(this, { _, h, mi ->
                    val cal = Calendar.getInstance().apply { set(y, mo, d, h, mi, 0); set(Calendar.MILLISECOND, 0) }
                    remAt = cal.timeInMillis
                    remWhen.text = "⏰ " + SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(remAt))
                }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
            }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
        })
        c.addView(Switch(this).apply {
            text = "প্রতিদিন একই সময়ে"
            setTextColor(TEXT)
            setPadding(0, dp(10), 0, 0)
            setOnCheckedChangeListener { _, on -> remDaily = on }
        })
        c.addView(chip("🔔 ১০ সেকেন্ড পরে টেস্ট রিমাইন্ডার", 0xFF2A3354.toInt()) {
            Reminders.add(this, "এটা নোভিকার টেস্ট রিমাইন্ডার", System.currentTimeMillis() + 10_000, false)
            refreshReminders()
            Toast.makeText(this, "১০ সেকেন্ডে শব্দ ও ভয়েস আসবে (নোটিফিকেশন অনুমতি দিন)", Toast.LENGTH_LONG).show()
        })
        addSoundSettings(c)
        c.addView(chip("＋ রিমাইন্ডার সেভ", GOOD) {
            val fileMode = prefs.getString("rem_mode", "tts") == "file"
            val t = remText.text.toString().trim().ifEmpty { if (fileMode) "রিমাইন্ডার" else "" }
            if (t.isEmpty() || remAt <= System.currentTimeMillis()) {
                Toast.makeText(this, if (fileMode) "ভবিষ্যতের সময় বাছুন" else "লেখা দিন এবং ভবিষ্যতের সময় বাছুন", Toast.LENGTH_SHORT).show(); return@chip
            }
            Reminders.add(this, t, remAt, remDaily)
            remText.setText(""); remAt = 0L; remWhen.text = "সময় বাছা হয়নি"
            refreshReminders()
        })
        remList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(remList)
        refreshReminders()
        return c
    }

    private fun refreshReminders() {
        remList.removeAllViews()
        val list = Reminders.load(this).sortedBy { it.at }
        if (list.isEmpty()) remList.addView(label("কোনো রিমাইন্ডার নেই।", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        for (r in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            row.addView(label("⏰ " + SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(r.at)) + if (r.daily) "  (প্রতিদিন)" else "", 14f, ACCENT, bold = true))
            row.addView(label(r.text, 15f).apply { setPadding(0, dp(4), 0, 0) })
            val a = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            a.addView(chip("🔊", 0xFF2A3354.toInt()) { reply(r.text) })
            a.addView(chip("🗑", BAD) { Reminders.remove(this, r.id); refreshReminders() })
            row.addView(a)
            remList.addView(row)
        }
    }


    // ---------------- রিমাইন্ডারের শব্দ ----------------

    private val PICK_SOUND = 23
    private lateinit var soundInfo: TextView

    private fun soundStatus() {
        val m = prefs.getString("rem_mode", "tts")
        val vn = prefs.getString("rem_voice", "") ?: ""
        soundInfo.text = "এখনকার শব্দ: " + when (m) {
            "file" -> "🎵 অডিও ফাইল"
            "gemini" -> "✨ Gemini ভয়েস (${prefs.getString("rem_gemini", "Kore")})"
            else -> "🗣 ভয়েস" + if (vn.isNotEmpty()) " ($vn)" else " (ডিফল্ট)"
        } + " • ${prefs.getInt("rem_repeat", 3)} বার"
        if (::remText.isInitialized) remText.hint = if (m == "file") "শিরোনাম (টাইটেল)" else "কী মনে করাতে হবে (যেমন: ওষুধ খাও)"
    }

    private fun slider(title: String, key: String, min: Int, max: Int): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val t = label("$title: ${prefs.getInt(key, 100)}%", 13f, MUTED).apply { setPadding(0, dp(8), 0, 0) }
        row.addView(t)
        row.addView(SeekBar(this).apply {
            this.max = max - min
            progress = prefs.getInt(key, 100) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, u: Boolean) {
                    t.text = "$title: ${v + min}%"
                    if (u) { prefs.edit().putInt(key, v + min).apply(); soundStatus() }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        return row
    }

    private fun addSoundSettings(c: LinearLayout) {
        c.addView(label("🔊 রিমাইন্ডারের শব্দ", 16f, bold = true).apply { setPadding(0, dp(16), 0, 0) })
        soundInfo = label("", 13f, MUTED).apply { setPadding(0, dp(4), 0, 0) }
        c.addView(soundInfo)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("🎙 ডিফল্ট ভয়েস বাছুন", 0xFF2A3354.toInt()) { pickVoice() })
        row.addView(chip("✨ Gemini ভয়েস", 0xFF4B3FA0.toInt()) { pickGeminiVoice() })
        c.addView(row)
        c.addView(chip("🎵 অডিও ফাইল", 0xFF2A3354.toInt()) {
            val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE) }
            try { startActivityForResult(i, PICK_SOUND) } catch (e: Exception) { Toast.makeText(this, "ফাইল বাছাই খোলা গেল না", Toast.LENGTH_SHORT).show() }
        })
        val rr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rr.addView(label("কতবার বাজবে", 14f), LinearLayout.LayoutParams(0, -2, 1f))
        val cnt = label("", 16f, ACCENT, bold = true).apply { setPadding(dp(12), 0, dp(4), 0) }
        fun paintCount() { cnt.text = "${prefs.getInt("rem_repeat", 3)} বার"; soundStatus() }
        rr.addView(chip("−", 0xFF2A3354.toInt()) { prefs.edit().putInt("rem_repeat", (prefs.getInt("rem_repeat", 3) - 1).coerceAtLeast(1)).apply(); paintCount() })
        rr.addView(cnt)
        rr.addView(chip("＋", 0xFF2A3354.toInt()) { prefs.edit().putInt("rem_repeat", (prefs.getInt("rem_repeat", 3) + 1).coerceAtMost(10)).apply(); paintCount() })
        rr.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        c.addView(rr)
        c.addView(slider("স্পিড", "rem_rate", 50, 200))
        c.addView(slider("পিচ", "rem_pitch", 50, 200))
        c.addView(chip("▶ এই শব্দ টেস্ট করুন", GOOD) {
            Speaker.speak(this, remText.text.toString().trim().ifEmpty { "এটা নোভিকার টেস্ট রিমাইন্ডার" }, 1)
        })
        paintCount()
    }

    private fun previewGemini(voice: String) {
        if (GeminiVoice.key(this) == null) {
            Toast.makeText(this, "আগে AI Providers-এ Gemini key দিন", Toast.LENGTH_LONG).show(); return
        }
        Toast.makeText(this, "$voice — তৈরি হচ্ছে…", Toast.LENGTH_SHORT).show()
        Thread {
            val f = runCatching { GeminiVoice.get(applicationContext, "রিমাইন্ডার। এটা নোভিকার টেস্ট রিমাইন্ডার", voice) }.getOrNull()
            runOnUiThread {
                if (f == null) { Toast.makeText(this, "ভয়েস আনা যায়নি (নেট/লিমিট) — ☰ → লগ দেখুন", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                runCatching {
                    previewPlayer?.release()
                    previewPlayer = android.media.MediaPlayer().apply {
                        setDataSource(f.absolutePath); prepare(); start()
                    }
                }
            }
        }.start()
    }

    private var previewPlayer: android.media.MediaPlayer? = null

    private fun pickGeminiVoice() {
        val cur = prefs.getString("rem_gemini", "Kore") ?: "Kore"
        var sel = GeminiVoice.VOICES.indexOfFirst { it.first == cur }.coerceAtLeast(0)
        val names = GeminiVoice.VOICES.map { "${it.first} — ${it.second}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Gemini ভয়েস: চাপলে শোনাবে")
            .setSingleChoiceItems(names, sel) { _, i -> sel = i; previewGemini(GeminiVoice.VOICES[i].first) }
            .setPositiveButton("✔ এটা ব্যবহার করুন") { _, _ ->
                prefs.edit().putString("rem_gemini", GeminiVoice.VOICES[sel].first).putString("rem_mode", "gemini").apply()
                soundStatus()
                Toast.makeText(this, "রিমাইন্ডারের ভয়েস: ${GeminiVoice.VOICES[sel].first}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("বাতিল", null)
            .setOnDismissListener { runCatching { previewPlayer?.release() }; previewPlayer = null }
            .show()
    }

    private fun pickVoice() {
        var t: TextToSpeech? = null
        t = TextToSpeech(applicationContext) { st ->
            val e = t
            if (st != TextToSpeech.SUCCESS || e == null) { Toast.makeText(this, "TTS চালু হয়নি", Toast.LENGTH_SHORT).show(); return@TextToSpeech }
            val all = runCatching { e.voices?.toList().orEmpty() }.getOrDefault(emptyList())
            val bn = all.filter { it.locale.language == "bn" }
            val list = (if (bn.isNotEmpty()) bn else all.filter { it.locale.language == "en" }.take(12)).sortedBy { it.name }
            runOnUiThread {
                if (list.isEmpty()) {
                    Toast.makeText(this, "কোনো ভয়েস পাওয়া যায়নি — ভয়েস সেটিংস থেকে বাংলা ইনস্টল করুন", Toast.LENGTH_LONG).show()
                } else {
                    val names = (listOf("ডিফল্ট") + list.map { it.name + if (it.isNetworkConnectionRequired) " ☁" else "" }).toTypedArray()
                    AlertDialog.Builder(this).setTitle("ভয়েস বাছুন").setItems(names) { _, i ->
                        val vn = if (i == 0) "" else list[i - 1].name
                        prefs.edit().putString("rem_voice", vn).putString("rem_mode", "tts").apply()
                        soundStatus()
                        Speaker.speak(this, "এটা নোভিকার টেস্ট রিমাইন্ডার", 1)
                    }.show()
                }
                runCatching { e.shutdown() }
            }
        }
    }

    // ---------------- নীরব সময় (Quiet) ----------------

    private lateinit var quietList: LinearLayout
    private lateinit var quietPolicy: TextView

    private fun quietCard(): LinearLayout {
        val c = card()
        c.addView(label("🌙 নীরব সময় (Quiet)", 18f, bold = true))
        quietPolicy = label("", 13f, MUTED).apply { setPadding(0, dp(6), 0, 0) }
        c.addView(quietPolicy)
        c.addView(chip("🔕 Do Not Disturb অ্যাক্সেস দিন", 0xFF2A3354.toInt()) {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } catch (e: Exception) {}
        })
        c.addView(chip("＋ নতুন নীরব সময়", GOOD) { editQuiet(null) })
        quietList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(quietList)
        return c
    }

    private fun refreshQuiet() {
        quietPolicy.text = if (Quiet.policyOk(this)) "✅ DND অ্যাক্সেস দেওয়া আছে" else "⚠ DND অ্যাক্সেস দেওয়া নেই — নিচের বাটনে চেপে Novika চালু করুন (নইলে শুধু ভলিউম ০% হবে)"
        quietList.removeAllViews()
        val list = Quiet.load(this)
        if (list.isEmpty()) quietList.addView(label("কোনো নীরব সময় নেই।", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        val applied = Quiet.isApplied(this)
        if (applied) {
            quietList.addView(chip("⏹ এখনই নীরব মোড বন্ধ করুন (আগের অবস্থায়)", BAD) { Quiet.stopNow(this); refreshQuiet() })
        }
        for (s in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            row.addView(label((if (s.name.isBlank()) "নীরব সময়" else s.name) + "  " + Quiet.hm(s.start) + " → " + Quiet.hm(s.end), 15f, ACCENT, bold = true))
            val what = listOfNotNull(if (s.vol) "ভলিউম ০%" else null, if (s.dnd) "DND" else null, if (s.eye) "চোখের আরাম" else null, if (s.dim > 0) "ডিম ${s.dim}%" else null)
            row.addView(label(Quiet.daysText(s.days) + " • " + what.joinToString(", "), 13f, MUTED).apply { setPadding(0, dp(4), 0, 0) })
            row.addView(Switch(this).apply {
                text = "চালু"
                setTextColor(TEXT)
                isChecked = s.enabled
                setOnCheckedChangeListener { _, on -> Quiet.upsert(this@MainActivity, s.copy(enabled = on)); refreshQuiet() }
            })
            val a = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            a.addView(chip("✎ এডিট", 0xFF2A3354.toInt()) { editQuiet(s) })
            a.addView(chip("▶ এখনই চালান", 0xFF2A3354.toInt()) { Quiet.startNow(this, s); refreshQuiet() })
            a.addView(chip("🗑", BAD) { Quiet.remove(this, s.id); refreshQuiet() })
            row.addView(a)
            quietList.addView(row)
        }
    }

    private fun editQuiet(old: Quiet.S?) {
        var start = old?.start ?: 22 * 60
        var end = old?.end ?: 6 * 60
        var days = old?.days ?: Quiet.ALL_DAYS
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(18), dp(14), dp(18), dp(8))
        }
        val name = field("নাম (যেমন: রাতের ঘুম)", value = old?.name ?: "")
        box.addView(name)
        val startB = chip("", 0xFF2A3354.toInt()) {}
        val endB = chip("", 0xFF2A3354.toInt()) {}
        fun refreshTimes() { startB.text = "শুরু: " + Quiet.hm(start); endB.text = "শেষ: " + Quiet.hm(end) }
        refreshTimes()
        startB.setOnClickListener { TimePickerDialog(this, { _, h, m -> start = h * 60 + m; refreshTimes() }, start / 60, start % 60, false).show() }
        endB.setOnClickListener { TimePickerDialog(this, { _, h, m -> end = h * 60 + m; refreshTimes() }, end / 60, end % 60, false).show() }
        val tr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tr.addView(startB); tr.addView(endB)
        box.addView(tr)
        box.addView(label("কোন কোন দিন", 13f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        val names = listOf("রবি", "সোম", "মঙ্গল", "বুধ", "বৃহ", "শুক্র", "শনি")
        val dr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0..6) {
            val d = TextView(this).apply {
                text = names[i]; textSize = 12f; gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(3) }
            }
            fun paint() { d.background = bg(if (((days shr i) and 1) == 1) ACCENT else 0xFF2A3354.toInt(), 10); d.setTextColor(Color.WHITE) }
            paint()
            d.setOnClickListener { days = days xor (1 shl i); paint() }
            dr.addView(d)
        }
        box.addView(dr)
        fun sw(t: String, v: Boolean) = Switch(this).apply { text = t; setTextColor(TEXT); isChecked = v; setPadding(0, dp(8), 0, 0) }
        val sVol = sw("সব ভলিউম ০% (রিং, অ্যালার্ম, নোটিফিকেশন, মিডিয়া)", old?.vol ?: true)
        val sDnd = sw("Do Not Disturb চালু", old?.dnd ?: true)
        val sEye = sw("চোখের আরাম (গরম রঙ)", old?.eye ?: true)
        box.addView(sVol); box.addView(sDnd); box.addView(sEye)
        var dim = old?.dim ?: 30
        val dimT = label("ডিম (এক্সট্রা ডিম): ${if (dim == 0) "বন্ধ" else "$dim%"}", 13f, MUTED).apply { setPadding(0, dp(10), 0, 0) }
        box.addView(dimT)
        box.addView(SeekBar(this).apply {
            max = 70; progress = dim
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, u: Boolean) { dim = v; dimT.text = "ডিম (এক্সট্রা ডিম): ${if (v == 0) "বন্ধ" else "$v%"}" }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        AlertDialog.Builder(this).setTitle(if (old == null) "নতুন নীরব সময়" else "নীরব সময় এডিট")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("সেভ") { _, _ ->
                if (start == end) { Toast.makeText(this, "শুরু ও শেষ সময় এক হতে পারে না", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                if (days == 0) days = Quiet.ALL_DAYS
                Quiet.upsert(this, Quiet.S(old?.id ?: System.currentTimeMillis(), name.text.toString().trim(), start, end, days,
                    old?.enabled ?: true, sVol.isChecked, sDnd.isChecked, sEye.isChecked, dim))
                refreshQuiet()
                if (!Quiet.policyOk(this) && sDnd.isChecked) Toast.makeText(this, "DND চালাতে “Do Not Disturb অ্যাক্সেস” দিন", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("বাতিল", null).show()
    }

    // ---------------- Nicknames (ডাকনাম) ----------------

    private lateinit var nickList: LinearLayout
    private lateinit var nickSearch: EditText

    private fun onText(f: () -> Unit) = object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable?) { f() }
        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
    }

    private fun nickCard(): LinearLayout {
        val c = card()
        c.addView(label("🏷 Nicknames (ডাকনাম)", 18f, bold = true))
        c.addView(chip("＋ কন্টাক্ট বেছে ডাকনাম দিন", GOOD) { pickContactForNick() })
        nickSearch = field("🔍 খুঁজুন: ডাকনাম, নাম বা নম্বর")
        nickSearch.addTextChangedListener(onText { refreshNicks() })
        c.addView(nickSearch)
        nickList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(nickList)
        return c
    }

    private fun refreshNicks() {
        nickList.removeAllViews()
        val q = nickSearch.text.toString().trim().lowercase()
        val qsk = Engine.skeleton(q)
        val all = Nicknames.groups(Nicknames.load(this))
        val groups = all.filter { g ->
            q.isEmpty() || g.any { n ->
                n.nick.lowercase().contains(q) || n.name.lowercase().contains(q) || n.number.contains(q) ||
                    (qsk.length >= 2 && (Engine.skeleton(n.nick) == qsk || Engine.skeleton(n.name) == qsk))
            }
        }
        if (groups.isEmpty()) nickList.addView(label(if (all.isEmpty()) "এখনো কোনো ডাকনাম নেই।" else "কিছু পাওয়া যায়নি।", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        for (g in groups) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            row.addView(label(g.map { it.name }.distinct().joinToString(" / "), 16f, bold = true))
            row.addView(label(g.first().number, 13f, MUTED).apply { setPadding(0, dp(2), 0, dp(4)) })
            val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            for (n in g) chips.addView(chip("🏷 ${n.nick}  ✎", ACCENT) { editNick(n) })
            chips.addView(chip("＋ নাম", 0xFF2A3354.toInt()) { addNickTo(g.first().name, g.first().number) })
            row.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            nickList.addView(row)
        }
    }

    private fun editNick(n: Nicknames.N) {
        val et = EditText(this).apply { setText(n.nick); setSelection(n.nick.length); setPadding(dp(20), dp(14), dp(20), dp(14)) }
        AlertDialog.Builder(this).setTitle("ডাকনাম এডিট (${n.name})").setView(et)
            .setPositiveButton("সেভ") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) { Nicknames.rename(this, n.nick, t); refreshNicks() }
            }
            .setNeutralButton("🗑 মুছুন") { _, _ -> Nicknames.removeNick(this, n.nick); refreshNicks() }
            .setNegativeButton("বাতিল", null).show()
    }

    private fun addNickTo(name: String, number: String) {
        promptText("“$name”-এর নতুন ডাকনাম", "যেমন: Cat (একাধিক হলে কমা দিয়ে: Cat, ক্যাট)") { text ->
            val nicks = text.split(",", "،").map { it.trim() }.filter { it.isNotEmpty() }
            nicks.forEach { Nicknames.add(this, it, name, number) }
            refreshNicks()
            if (nicks.isNotEmpty()) Toast.makeText(this, "যোগ হলো: ${nicks.joinToString(", ")}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickContactForNick() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 3)
            Toast.makeText(this, "কন্টাক্ট অনুমতি দিন, তারপর আবার চাপুন", Toast.LENGTH_LONG).show()
            return
        }
        val all = Nicknames.contacts(this)
        if (all.isEmpty()) { Toast.makeText(this, "কন্টাক্ট পাওয়া যায়নি", Toast.LENGTH_SHORT).show(); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val search = EditText(this).apply { hint = "নাম বা নম্বর দিয়ে খুঁজুন"; inputType = InputType.TYPE_CLASS_TEXT }
        val lv = android.widget.ListView(this)
        var shown = all
        val adapter = android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList(all.map { "${it.name}\n${it.number}" }))
        lv.adapter = adapter
        box.addView(search)
        box.addView(lv, LinearLayout.LayoutParams(-1, dp(380)))
        val dlg = AlertDialog.Builder(this).setTitle("কন্টাক্ট বাছুন").setView(box).setNegativeButton("বাতিল", null).create()
        search.addTextChangedListener(onText {
            val q = search.text.toString().trim().lowercase()
            val qsk = Engine.skeleton(q)
            shown = if (q.isEmpty()) all else all.filter { c ->
                c.name.lowercase().contains(q) || c.number.contains(q) ||
                    (qsk.length >= 2 && c.names.any { Engine.skeleton(it) == qsk })
            }
            adapter.clear()
            adapter.addAll(shown.map { "${it.name}\n${it.number}" })
        })
        lv.setOnItemClickListener { _, _, pos, _ ->
            val ct = shown[pos]
            dlg.dismiss()
            val have = Nicknames.byNumber(Nicknames.load(this), ct.number)
            if (have.isNotEmpty()) {
                // একই নম্বর আগে থেকেই আছে — টোস্ট দেখাই, চাইলে শুধু নতুন ডাকনাম যোগ হবে
                Toast.makeText(this, "এই নাম্বার আগে থেকেই অ্যাড করা আছে (ডাকনাম: ${have.joinToString(", ") { it.nick }})", Toast.LENGTH_LONG).show()
                AlertDialog.Builder(this).setTitle("নম্বর আগে থেকেই আছে")
                    .setMessage("${ct.names.first()} — ${ct.number}\nডাকনাম: ${have.joinToString(", ") { it.nick }}\n\nএই নম্বরে আরেকটা ডাকনাম যোগ করবেন?")
                    .setPositiveButton("হ্যাঁ, যোগ করব") { _, _ -> addNickTo(have.first().name, have.first().number) }
                    .setNegativeButton("না", null).show()
            } else addNickTo(ct.names.first(), ct.number)
        }
        dlg.show()
    }

    // ---------------- লগ ----------------

    private lateinit var logText: TextView

    private fun logCard(): LinearLayout {
        val c = card()
        c.addView(label("🧾 লগ (Log)", 18f, bold = true))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("🔄 রিফ্রেশ", 0xFF2A3354.toInt()) { refreshLog() })
        row.addView(chip("📋 কপি", ACCENT) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("novika-log", Diag.text()))
            Toast.makeText(this, "লগ কপি হয়েছে", Toast.LENGTH_SHORT).show()
        })
        row.addView(chip("🗑 মুছুন", BAD) { Diag.clear(); refreshLog() })
        c.addView(row)
        logText = label("", 11f, MUTED).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, dp(10), 0, 0)
        }
        c.addView(logText)
        return c
    }

    private fun refreshLog() {
        // নতুনটা ওপরে
        logText.text = Diag.text().lines().asReversed().joinToString("\n")
    }

    // ---------------- Q&A ডাটাবেজ ----------------

    private fun qaCard(): LinearLayout {
        val c = card()
        c.addView(label("Q&A Database", 18f, bold = true))
        qaQ = field("প্রশ্ন (যেমন: তোমার নাম কী)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        qaA = field("উত্তর").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        c.addView(qaQ)
        c.addView(qaA)
        c.addView(chip("＋ সেভ করুন") {
            val q = qaQ.text.toString().trim()
            val a = qaA.text.toString().trim()
            if (q.isEmpty() || a.isEmpty()) { Toast.makeText(this, "প্রশ্ন ও উত্তর দুটোই লিখুন", Toast.LENGTH_SHORT).show(); return@chip }
            val list = QA.load(this)
            if (qaEditing in list.indices) list[qaEditing] = QA.Item(q, a) else list.add(QA.Item(q, a))
            QA.save(this, list)
            qaEditing = -1
            qaQ.setText(""); qaA.setText("")
            refreshQa()
        })
        qaList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(qaList)
        return c
    }

    private fun refreshQa() {
        qaList.removeAllViews()
        val list = QA.load(this)
        if (list.isEmpty()) qaList.addView(label("এখনো কোনো প্রশ্ন-উত্তর নেই।", 14f, MUTED).apply { setPadding(0, dp(10), 0, 0) })
        list.forEachIndexed { i, it ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
            row.addView(label("❓ ${it.q}", 15f, bold = true))
            row.addView(label("💬 ${it.a}", 14f, MUTED).apply { setPadding(0, dp(4), 0, 0) })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(chip("🔊", 0xFF2A3354.toInt()) { reply(it.a) })
            actions.addView(chip("✎", 0xFF2A3354.toInt()) { qaEditing = i; qaQ.setText(it.q); qaA.setText(it.a); scroll.smoothScrollTo(0, 0) })
            actions.addView(chip("🗑", BAD) {
                val l = QA.load(this); if (i in l.indices) { l.removeAt(i); QA.save(this, l); refreshQa() }
            })
            row.addView(actions)
            qaList.addView(row)
        }
    }

    private fun refreshChips() {
        statusChips.removeAllViews()
        val acc = NovikaService.instance != null
        val act = Providers.active(this)
        val ai = act.isNotEmpty()
        val allLimited = ai && act.all { Providers.limitedAt(this, it.id) > 0 }
        statusChips.addView(chip(if (acc) "✅ অ্যাক্সেসিবিলিটি" else "❌ অ্যাক্সেসিবিলিটি", if (acc) GOOD else BAD) {})
        statusChips.addView(chip(if (!ai) "❌ AI নেই" else if (allLimited) "⚠ AI লিমিট শেষ" else "✅ AI প্রস্তুত", if (ai && !allLimited) GOOD else BAD) {
            if (allLimited) Toast.makeText(this, "সব AI প্রোভাইডারের ফ্রি লিমিট শেষ। AI ছাড়া কমান্ড চলবে; নতুন key যোগ করতে ☰ → AI Providers", Toast.LENGTH_LONG).show()
        })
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
                background = bg(0xFF0F1426.toInt(), 14, STROKE)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
            val limAt = Providers.limitedAt(this, p.id)
            val state = if (!p.enabled) "বন্ধ" else if (p.key.isBlank()) "key নেই" else if (limAt > 0) "⚠ লিমিট শেষ" else "চালু"
            row.addView(label("${i + 1}. ${p.name}  ·  $state", 16f, bold = true))
            row.addView(label("${p.model}  ·  আজ ${Providers.usageToday(this, p.id)}টি অনুরোধ", 12f, MUTED))
            if (limAt > 0) row.addView(label("ফ্রি লিমিট শেষ হয়েছে (${SimpleDateFormat("hh:mm a", Locale.US).format(Date(limAt))}-এ)। পরের দিন রিসেট হবে বা অন্য প্রোভাইডার ব্যবহার হবে।", 12f, BAD))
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
        banglaVoiceOk = Speaker.banglaOk(tts)
        if (!banglaVoiceOk) tts.setLanguage(Locale.getDefault())
        ttsReady = true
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
        if (resultCode == RESULT_OK && data?.data != null && (requestCode == BACKUP_REQ || requestCode == RESTORE_REQ)) {
            try { if (requestCode == BACKUP_REQ) writeBackup(data.data!!) else readBackup(data.data!!) }
            catch (e: Exception) { Toast.makeText(this, "ফাইল পড়া/লেখা যায়নি: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
        if (requestCode == PICK_SOUND && resultCode == RESULT_OK && data?.data != null) {
            try {
                val out = java.io.File(filesDir, "rem_sound.bin")
                contentResolver.openInputStream(data.data!!)!!.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                prefs.edit().putString("rem_file", out.absolutePath).putString("rem_mode", "file").apply()
                Toast.makeText(this, "অডিও সেট হলো ✓", Toast.LENGTH_SHORT).show()
                soundStatus()
            } catch (e: Exception) { Toast.makeText(this, "ফাইল নেওয়া যায়নি: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
        if (requestCode != SPEECH || resultCode != RESULT_OK) return
        val alts = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
        if (alts.isEmpty()) return
        heard.text = "আপনি বললেন: ${alts[0]}"
        dispatch(alts)
    }

    private fun dispatch(said: String) = dispatch(listOf(said))

    private fun dispatch(alts: List<String>) {
        if (Macros.match(this, alts) == null) QA.match(this, alts)?.let { reply(it.a); return }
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
