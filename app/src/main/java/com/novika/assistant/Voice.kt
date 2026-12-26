package com.novika.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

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

    fun recIntent(ctx: Context): Intent = intent(ctx)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
}

/** সিরির মতো ঢেউ — আওয়াজ অনুযায়ী ওঠানামা করে */
class WaveView(ctx: Context) : View(ctx) {
    @Volatile var level = 0f
    private var amp = 0.12f
    private var phase = 0f
    private val colors = intArrayOf(0xFF4D7CFF.toInt(), 0xFF8E7BFF.toInt(), 0xFFFF5FA2.toInt(), 0xFF3DD6C6.toInt())
    private val paints = colors.map { c -> Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = c; alpha = 120 } }
    private val back = Paint()
    private val path = Path()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        back.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x00000000, 0xDD0B1020.toInt(), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, back)
        amp += (maxOf(level, 0.10f) - amp) * 0.18f
        phase += 0.10f
        val mid = h * 0.70f
        for ((i, p) in paints.withIndex()) {
            path.reset()
            path.moveTo(0f, h)
            var x = 0f
            while (x <= w) {
                val env = Math.sin(Math.PI * x / w).toFloat()
                val y = mid + (Math.sin((x / w * 2 * Math.PI * (1.1 + i * 0.45)) + phase * (1.0 + i * 0.35)).toFloat()
                    * amp * h * 0.42f * env * (1f - i * 0.15f))
                path.lineTo(x, y)
                x += 6f
            }
            path.lineTo(w, h)
            path.close()
            c.drawPath(path, p)
        }
        postInvalidateOnAnimation()
    }
}

/**
 * মাইক চাপলে স্ক্রিনের নিচে মাঝে ঢেউ-এনিমেশনসহ ছোট প্যানেল ওঠে (পুরো স্ক্রিন ঢাকে না)।
 * ফলাফল সার্ভিসকে দেয়। SpeechRecognizer না চললে Google-এর ডায়ালগে ফিরে যায়।
 */
class VoiceActivity : Activity() {
    companion object {
        @Volatile private var current: VoiceActivity? = null
        /** মাইক-বাটনে আবার চাপলে শোনা বন্ধ */
        fun cancelCurrent() {
            val a = current ?: return
            a.runOnUiThread { runCatching { a.rec?.cancel() }; a.deliver(emptyList(), null) }
        }
    }
    private var delivered = false
    private var rec: SpeechRecognizer? = null
    private lateinit var wave: WaveView
    private lateinit var txt: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        window.setGravity(Gravity.BOTTOM)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, (260 * d).toInt())
        val frame = FrameLayout(this)
        wave = WaveView(this)
        frame.addView(wave, FrameLayout.LayoutParams(-1, -1))
        txt = TextView(this).apply {
            text = "শুনছি…"
            setTextColor(Color.WHITE)
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0)
        }
        frame.addView(txt, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = (70 * d).toInt() })
        frame.setOnClickListener { rec?.cancel(); deliver(emptyList(), null) }
        setContentView(frame)

        current = this
        val permOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (permOk && SpeechRecognizer.isRecognitionAvailable(this)) startRec() else dialogFallback()
    }

    private fun startRec() {
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { txt.text = "…" }
            override fun onRmsChanged(rmsdB: Float) { wave.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { wave.level = 0f }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { txt.text = it }
            }
            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, 12, 13 -> dialogFallback()
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> deliver(emptyList(), null)
                    else -> deliver(emptyList(), "ভয়েস ত্রুটি ($error)। ইন্টারনেট ও Google অ্যাপ দেখুন।")
                }
            }
            override fun onResults(results: Bundle?) {
                var list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val sc = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                // আশপাশের অস্পষ্ট আওয়াজ/অন্যের কথা: কম নিশ্চিত ফল বাদ
                if (sc != null && sc.isNotEmpty() && sc[0] > 0f && sc[0] < 0.25f) list = emptyList()
                deliver(list, null)
            }
        })
        r.startListening(Voice.recIntent(this))
    }

    private fun dialogFallback() {
        rec?.destroy(); rec = null
        window.setLayout(1, 1)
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
        runCatching { rec?.destroy() }
        rec = null
        val svc = NovikaService.instance
        if (error != null) svc?.voiceError(error) else svc?.voiceResult(list)
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        runCatching { rec?.destroy() }
        super.onDestroy()
    }

    override fun onBackPressed() { rec?.cancel(); deliver(emptyList(), null) }
}
