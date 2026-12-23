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
    private lateinit var autoInfo: TextView
    private lateinit var alwaysSwitch: Switch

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
        root.addView(label("আপনার বাংলা ভয়েস AI সহকারী", 14f, MUTED))
        statusChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(statusChips)

        // কথা বলার কার্ড
        val talkCard = card()
        talkCard.gravity = Gravity.CENTER_HORIZONTAL
        val mic = TextView(this).apply {
            text = "🎤"
            textSize = 40f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply { topMargin = dp(6) }
            setOnClickListener { listen() }
        }
        talkCard.addView(mic)
        heard = label("", 14f, MUTED, center = true).apply { setPadding(0, dp(12), 0, 0) }
        answer = label("মাইক চেপে বলুন, যেমন: “হোয়াটসঅ্যাপ খুলে রাহিমকে লেখো আমি আসছি”", 16f, center = true)
            .apply { setPadding(0, dp(6), 0, dp(4)) }
        talkCard.addView(heard)
        talkCard.addView(answer)
        typed = field("অথবা এখানে লিখে কাজ দিন")
        talkCard.addView(typed)
        talkCard.addView(chip("কাজটি করো ▶") {
            val t = typed.text.toString().trim()
            if (t.isNotEmpty()) { heard.text = "আপনি লিখলেন: $t"; dispatch(t) }
        })
        root.addView(talkCard)

        // সেটআপ কার্ড
        val setup = card()
        setup.addView(label("সেটআপ", 18f, bold = true))
        setup.addView(label("১) অ্যাক্সেসিবিলিটি চালু করুন (নোভিকাকে স্ক্রিন পড়া ও ট্যাপের অনুমতি)। চালু না হলে: Settings → Apps → নোভিকা → ⋮ → Allow restricted settings।", 13f, MUTED)
            .apply { setPadding(0, dp(6), 0, 0) })
        setup.addView(chip("অ্যাক্সেসিবিলিটি সেটিংস খুলুন") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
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
        val always = Switch(this).apply {
            alwaysSwitch = this
            text = "সবসময় শোনা — “নোভিকা …” বললেই সাড়া দেয়"
            setTextColor(TEXT)
            isChecked = prefs.getBoolean("always", true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("always", on).apply()
                NovikaService.instance?.refreshAuto()
            }
            setPadding(0, dp(14), 0, 0)
        }
        setup.addView(always)
        autoInfo = label("", 12f, MUTED).apply { setPadding(0, dp(6), 0, 0) }
        setup.addView(autoInfo)
        setup.addView(label("উদাহরণ: “নোভিকা, স্ক্রল ডাউন” — একবার ডাকার পর ১০ সেকেন্ড আর ডাকতে হয় না। সবসময় শোনায় ব্যাটারি কিছুটা বেশি খরচ হয়।", 12f, MUTED)
            .apply { setPadding(0, dp(6), 0, 0) })
        val ask = Switch(this).apply {
            text = "পাঠানো/পোস্টের আগে জিজ্ঞেস করো"
            setTextColor(TEXT)
            isChecked = prefs.getBoolean("askBeforeSend", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("askBeforeSend", on).apply() }
            setPadding(0, dp(14), 0, 0)
        }
        setup.addView(ask)
        setup.addView(label("বন্ধ থাকলে: নোভিকা পাঠানোর আগে ৩ সেকেন্ড দেখায়, “থামো” বললে থামে — স্ক্রিনে চাপতে হয় না। চালু থাকলে জিজ্ঞেস করে, আপনি “হ্যাঁ” বা “না” বললেই হয়। টাকা-পয়সা বা ডিলিটের আগে সবসময় জিজ্ঞেস করে।", 12f, MUTED)
            .apply { setPadding(0, dp(6), 0, 0) })
        root.addView(setup)

        val cmds = card()
        cmds.addView(label("কী কী বলতে পারেন", 18f, bold = true))
        cmds.addView(label(
            "⚡ সঙ্গে সঙ্গে (AI ছাড়া, ফ্রি):\n" +
            "• স্ক্রল আপ / ডাউন / একদম উপরে\n" +
            "• পেছনে যাও · হোমে যাও · রিসেন্ট · নোটিফিকেশন · কুইক সেটিংস\n" +
            "• ফোন লক করো · স্ক্রিনশট নাও · পাওয়ার মেনু\n" +
            "• ভলিউম বাড়াও/কমাও · টর্চ জ্বালাও/নেভাও\n" +
            "• কয়টা বাজে · আজ কত তারিখ · ব্যাটারি কত\n" +
            "• ওয়াইফাই / ডেটা / ডিস্টার্ব / এয়ারপ্লেন / আই কেয়ার / এক্সট্রা ডিম / ব্যাটারি সেভার / হটস্পট / ব্লুটুথ / লোকেশন / অটো রোটেট / ডার্ক মোড — “… চালু করো” বা “… বন্ধ করো”\n" +
            "• সেটিংস খোলো\n" +
            "• ৫ মিনিটের টাইমার\n" +
            "• ইউটিউব খোলো (শুধু অ্যাপের নাম থাকলে)\n" +
            "• “সেন্ড চাপো” — স্ক্রিনের লেখা দেখে চাপে\n\n" +
            "🤖 AI লাগে (প্রোভাইডার দরকার):\n" +
            "• হোয়াটসঅ্যাপে রাহিমকে লেখো আমি আসছি\n" +
            "• ইউটিউবে বাংলা গান সার্চ করো\n" +
            "• ফেসবুকে এই ছবির নিচে কমেন্ট লেখো…", 13f, MUTED).apply { setPadding(0, dp(6), 0, 0) })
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

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshChips()
        refreshProviders()
        NovikaService.instance?.autoHold(false)
        NovikaService.instance?.refreshAuto()
        alwaysSwitch.isChecked = prefs.getBoolean("always", true)
        refreshAutoInfo()
    }

    private fun refreshAutoInfo() {
        val heard = NovikaService.lastHeard
        autoInfo.text = "সবসময় শোনা: ${NovikaService.autoStatus}" +
            (if (heard.isNotBlank()) "\nশেষ যা শুনেছে: “$heard”" else "") +
            "\n(ভাসমান 🎤 বাটন ১ সেকেন্ড চেপে ধরলে এটি চালু/বন্ধ হয়)"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        NovikaService.instance?.refreshAuto()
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
        NovikaService.instance?.autoHold(true)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "বলুন…")
        try {
            startActivityForResult(intent, SPEECH)
        } catch (e: ActivityNotFoundException) {
            reply("কথা বোঝার সার্ভিস পাওয়া যায়নি। Google অ্যাপ ইনস্টল বা চালু করুন।")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        NovikaService.instance?.autoHold(false)
        if (requestCode != SPEECH || resultCode != RESULT_OK) return
        val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        heard.text = "আপনি বললেন: $said"
        dispatch(said)
    }

    private fun dispatch(said: String) {
        val service = NovikaService.instance
        when {
            service == null -> reply("আগে অ্যাক্সেসিবিলিটি চালু করুন (সেটআপ কার্ড দেখুন)।")
            Providers.active(this).isEmpty() && Commands.local(said) == null ->
                reply("একটি AI প্রোভাইডার ও key যোগ করুন।")
            else -> {
                reply("ঠিক আছে")
                service.handleCommand(said)
            }
        }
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
