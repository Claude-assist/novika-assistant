package com.novika.assistant

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var heard: TextView
    private lateinit var answer: TextView
    private lateinit var setup: TextView
    private lateinit var keyBox: EditText
    private lateinit var typed: EditText
    private var ttsReady = false

    private val prefs get() = getSharedPreferences("novika", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        fun text(value: String, size: Float, center: Boolean = true) = TextView(this).apply {
            text = value
            textSize = size
            if (center) gravity = Gravity.CENTER
            setPadding(0, 16, 0, 16)
        }

        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        setup = text("", 15f, center = false)
        heard = text("", 16f)
        answer = text("বাটন চেপে বলুন, যেমন: হোয়াটসঅ্যাপ খুলে রাহিমকে লেখো আমি আসছি", 18f)

        keyBox = EditText(this).apply {
            hint = "Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        typed = EditText(this).apply { hint = "অথবা এখানে লিখে কাজ দিন" }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(text("নোভিকা", 36f))
            addView(setup)
            addView(button("১) অ্যাক্সেসিবিলিটি চালু করুন") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
            addView(text("২) বিনামূল্যের key নিন: aistudio.google.com/apikey", 14f, center = false))
            addView(keyBox)
            addView(button("API key সেভ করুন") {
                prefs.edit().putString("key", keyBox.text.toString().trim()).apply()
                reply("key সেভ হয়েছে")
            })
            addView(heard)
            addView(answer)
            addView(button("🎤 কথা বলুন") { listen() })
            addView(typed)
            addView(button("কাজটি করো") {
                val t = typed.text.toString().trim()
                if (t.isNotEmpty()) { heard.text = "আপনি লিখলেন: $t"; dispatch(t) }
            })
        }
        setContentView(ScrollView(this).apply { addView(col) })

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        val on = NovikaService.instance != null
        setup.text = if (on) "✅ অ্যাক্সেসিবিলিটি চালু আছে"
        else "❌ অ্যাক্সেসিবিলিটি বন্ধ। চালু করতে: নিচের বাটন → Installed apps → নোভিকা → চালু।\n" +
            "চালু না হলে: Settings → Apps → নোভিকা → ⋮ → Allow restricted settings।"
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = tts.setLanguage(Locale("bn", "BD")) >= TextToSpeech.LANG_AVAILABLE
    }

    private fun listen() {
        tts.stop()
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
        if (requestCode != SPEECH || resultCode != RESULT_OK) return
        val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        heard.text = "আপনি বললেন: $said"
        dispatch(said)
    }

    private fun dispatch(said: String) {
        val service = NovikaService.instance
        val hasKey = !prefs.getString("key", "").isNullOrBlank()
        when {
            service != null && hasKey -> {
                reply("ঠিক আছে, শুরু করছি")
                service.startTask(said)
            }
            else -> openOnly(said, if (service == null) "অ্যাক্সেসিবিলিটি চালু নেই" else "API key নেই")
        }
    }

    /** AI চালু না থাকলে আগের মতো শুধু অ্যাপ খোলে */
    private fun openOnly(said: String, why: String) {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(main, 0).map {
            Commands.App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName)
        }
        val app = if (Commands.isOpenCommand(said)) Commands.findApp(said, apps) else null
        val launch = app?.let { packageManager.getLaunchIntentForPackage(it.packageName) }
        if (launch == null) {
            reply("$why, তাই AI কাজ করছে না। উপরের ধাপ ১ ও ২ সেরে নিন।")
        } else {
            reply("${app.label} খুলছি")
            startActivity(launch)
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

    private companion object {
        const val SPEECH = 1
    }
}
