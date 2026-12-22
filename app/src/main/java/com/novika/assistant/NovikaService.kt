package com.novika.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** স্ক্রিন পড়া, ট্যাপ/টাইপ করা, ওভারলে (থামাও বাটন) ও কথা বলা — সবই এখানে। */
class NovikaService : AccessibilityService(), TextToSpeech.OnInitListener {

    class Snapshot(
        val pkg: String,
        val text: String,
        private val nodes: List<AccessibilityNodeInfo>,
        private val labels: List<String>
    ) {
        fun node(id: Int): AccessibilityNodeInfo? = nodes.getOrNull(id)
        fun label(id: Int): String = labels.getOrElse(id) { "" }
        fun firstScrollable(): AccessibilityNodeInfo? = nodes.firstOrNull { it.isScrollable }
    }

    companion object {
        @Volatile var instance: NovikaService? = null

        // টাকা-পয়সার অ্যাপে নোভিকা কিছু পড়বে বা চাপবে না
        val BLOCKED = listOf(
            "bkash", "nagad", "upay", "rocket", "dutchbangla", "brac", "ibbl", "paisa",
            "walletnfcrel", "paypal", "binance", "bank"
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    private var box: LinearLayout? = null
    private var statusView: TextView? = null
    private var buttonRow: LinearLayout? = null
    private var recognizer: SpeechRecognizer? = null

    @Volatile var current: Agent? = null
    @Volatile private var pendingAsk: CountDownLatch? = null

    override fun onServiceConnected() {
        instance = this
        tts = TextToSpeech(this, this)
        main.post { buildOverlay() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        current = null
        pendingAsk?.countDown()
        main.post {
            recognizer?.destroy()
            box?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        }
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = tts?.setLanguage(Locale("bn", "BD"))?.let { it >= TextToSpeech.LANG_AVAILABLE } ?: false
    }

    // ---------------- কাজ চালু/বন্ধ ----------------

    fun startTask(task: String) {
        val key = getSharedPreferences("novika", MODE_PRIVATE).getString("key", "") ?: ""
        if (key.isBlank()) {
            finishTask("আগে Gemini API key সেভ করুন।")
            return
        }
        current = null
        pendingAsk?.countDown()
        val agent = Agent(this, key, task)
        current = agent
        main.post {
            showBox("কাজ শুরু করছি…")
            setButtons(listOf(stopButton()))
        }
        Thread { agent.run() }.start()
    }

    private fun stopTask() {
        current = null
        pendingAsk?.countDown()
        recognizer?.cancel()
        tts?.stop()
        finishTask("থামালাম।")
    }

    fun status(text: String) {
        main.post { statusView?.text = text }
    }

    fun finishTask(message: String) {
        main.post {
            showBox(message)
            setButtons(emptyList())
            speak(message)
            main.postDelayed({ if (current == null) box?.visibility = android.view.View.GONE }, 9000)
        }
    }

    fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "novika")
    }

    // ---------------- ব্যবহারকারীকে জিজ্ঞেস ----------------

    /** হ্যাঁ/না বাটন বা মাইক দিয়ে উত্তর নেয়। এজেন্ট থ্রেড থেকে ডাকতে হবে। */
    fun ask(question: String): String {
        val latch = CountDownLatch(1)
        val answer = AtomicReference("উত্তর পাওয়া যায়নি")
        pendingAsk = latch
        main.post {
            showBox(question)
            speak(question)
            setButtons(listOf(
                "হ্যাঁ" to { answer.set("হ্যাঁ"); latch.countDown() },
                "না" to { answer.set("না"); latch.countDown() },
                "🎤 বলুন" to { listenOnce { t -> answer.set(t); latch.countDown() } },
                stopPair()
            ))
        }
        latch.await(120, TimeUnit.SECONDS)
        pendingAsk = null
        main.post { setButtons(listOf(stopButton())) }
        return answer.get()
    }

    private fun listenOnce(onText: (String) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusView?.text = "কথা শোনার সার্ভিস নেই, হ্যাঁ/না চাপুন।"
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { statusView?.text = "শুনছি…" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) { statusView?.text = "শুনতে পাইনি। আবার 🎤 চাপুন বা হ্যাঁ/না চাপুন।" }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t != null) onText(t) else statusView?.text = "শুনতে পাইনি।"
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
        )
    }

    // ---------------- ওভারলে ----------------

    private fun stopPair(): Pair<String, () -> Unit> = "⏹ থামাও" to { stopTask() }
    private fun stopButton() = stopPair()

    private fun buildOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(0xEE1E1B4B.toInt())
                cornerRadius = 16 * density
            }
            visibility = android.view.View.GONE
        }
        val s = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        b.addView(s)
        b.addView(row)
        val lp = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels - (24 * density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (72 * density).toInt()
        }
        wm.addView(b, lp)
        box = b
        statusView = s
        buttonRow = row
    }

    private fun showBox(text: String) {
        statusView?.text = text
        box?.visibility = android.view.View.VISIBLE
    }

    private fun setButtons(items: List<Pair<String, () -> Unit>>) {
        val row = buttonRow ?: return
        row.removeAllViews()
        for ((label, action) in items) {
            row.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ---------------- স্ক্রিন পড়া ----------------

    fun isBlocked(pkg: String) = BLOCKED.any { pkg.contains(it, ignoreCase = true) }

    fun readScreen(): Snapshot {
        var root: AccessibilityNodeInfo? = null
        for (i in 0 until 6) {
            root = rootInActiveWindow
            if (root != null) break
            Thread.sleep(300)
        }
        if (root == null) return Snapshot("", "(স্ক্রিন পড়া যাচ্ছে না। একটু অপেক্ষা করে আবার দেখুন)", emptyList(), emptyList())
        val pkg = root.packageName?.toString() ?: ""
        if (isBlocked(pkg)) {
            return Snapshot(pkg, "অ্যাপ: $pkg\n(নিরাপত্তার জন্য এই অ্যাপে নোভিকা কাজ করে না। go_home করে finish করুন।)", emptyList(), emptyList())
        }
        val list = ArrayList<AccessibilityNodeInfo>()
        walk(root, 0, list)
        val labels = list.map { labelOf(it) }
        val sb = StringBuilder("অ্যাপ: $pkg\n")
        list.forEachIndexed { i, n ->
            val kind = when {
                n.isEditable -> "input"
                n.isClickable -> "button"
                n.isScrollable -> "scroll"
                else -> "text"
            }
            val flags = (if (n.isChecked) " [checked]" else "") + (if (n.isFocused) " [focused]" else "")
            sb.append("[").append(i).append("] ").append(kind).append(" \"").append(labels[i]).append("\"").append(flags).append("\n")
        }
        if (list.isEmpty()) sb.append("(স্ক্রিনে কিছু পাওয়া যায়নি)")
        return Snapshot(pkg, sb.toString(), list, labels)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "(পাসওয়ার্ড ঘর)"
        val raw = n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: n.hintText?.toString()?.takeIf { it.isNotBlank() }
            ?: ""
        return raw.replace("\n", " ").replace("\"", "'").trim().take(70)
    }

    private fun walk(n: AccessibilityNodeInfo?, depth: Int, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null || out.size >= 120 || depth > 40 || !n.isVisibleToUser) return
        if (n.isClickable || n.isEditable || n.isScrollable || n.isCheckable || labelOf(n).isNotEmpty()) out.add(n)
        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1, out)
    }

    fun focusedText(): String =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.text?.toString() ?: ""

    // ---------------- কাজ করা ----------------

    fun tap(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            depth++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        return tapAt(r.centerX().toFloat(), r.centerY().toFloat())
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(g, null, null)
    }

    private fun findEditable(n: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        if (depth > 4) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            findEditable(c, depth + 1)?.let { return it }
        }
        return null
    }

    fun typeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val target = findEditable(node) ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun pressEnter(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val target = findEditable(node) ?: node
        return target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    fun scroll(node: AccessibilityNodeInfo, down: Boolean): Boolean =
        node.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)

    fun installedApps(): List<Commands.App> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(i, 0).map {
            Commands.App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName)
        }
    }

    fun launch(pkg: String): Boolean {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { startActivity(i) }.isSuccess
    }
}
