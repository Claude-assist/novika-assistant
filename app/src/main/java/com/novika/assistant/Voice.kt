package com.novika.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent

object Voice {
    /** ভাষা পছন্দ: bn | en | both */
    fun lang(ctx: Context): String = ctx.getSharedPreferences("novika", Context.MODE_PRIVATE).getString("lang", "both") ?: "both"

    fun intent(ctx: Context): Intent {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "বলুন…")
        when (lang(ctx)) {
            "en" -> i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            "bn" -> i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            else -> {
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
                i.putExtra("android.speech.extra.ADDITIONAL_LANGUAGES", arrayOf("en-US"))
            }
        }
        return i
    }
}

/** ভাসমান মাইক চাপলে এই স্বচ্ছ অ্যাক্টিভিটি Google-এর ভয়েস ডায়ালগ খোলে এবং ফলাফল সার্ভিসকে দেয়। */
class VoiceActivity : Activity() {
    private var delivered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            startActivityForResult(Voice.intent(this), 77)
        } catch (e: Exception) {
            deliver(emptyList(), "এই ফোনে ভয়েস সার্ভিস পাওয়া গেল না। Google অ্যাপ আপডেট করুন।")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val list = if (resultCode == RESULT_OK) data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty() else emptyList()
        deliver(list, null)
    }

    private fun deliver(list: List<String>, error: String?) {
        if (delivered) return
        delivered = true
        val svc = NovikaService.instance
        if (error != null) svc?.voiceError(error) else svc?.voiceResult(list)
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onBackPressed() { deliver(emptyList(), null) }
}
