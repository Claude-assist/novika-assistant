package com.novika.assistant

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var heard: TextView
    private lateinit var answer: TextView
    private var ttsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        fun label(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 24)
        }

        heard = label("", 18f)
        answer = label("বাটন চেপে বলুন, যেমন: ইউটিউব খোলো", 20f)

        val talk = Button(this).apply {
            text = "🎤 কথা বলুন"
            textSize = 22f
            setOnClickListener { listen() }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            addView(label("নোভিকা", 36f))
            addView(heard)
            addView(answer)
            addView(talk)
        })
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val result = tts.setLanguage(Locale("bn", "BD"))
        ttsReady = result >= TextToSpeech.LANG_AVAILABLE
        if (!ttsReady) answer.text = "ফোনে বাংলা ভয়েস নেই। Speech Services by Google থেকে বাংলা নামান।"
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
        handle(said)
    }

    private fun handle(said: String) {
        if (!Commands.isOpenCommand(said)) {
            reply("আমি এখন শুধু অ্যাপ খুলতে পারি। বলুন, ইউটিউব খোলো।")
            return
        }
        val app = Commands.findApp(said, installedApps())
        val launch = app?.let { packageManager.getLaunchIntentForPackage(it.packageName) }
        if (app == null || launch == null) {
            reply("দুঃখিত, অ্যাপটি খুঁজে পাইনি।")
            return
        }
        reply("${app.label} খুলছি")
        startActivity(launch)
    }

    private fun installedApps(): List<Commands.App> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(main, 0).map {
            Commands.App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName)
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
