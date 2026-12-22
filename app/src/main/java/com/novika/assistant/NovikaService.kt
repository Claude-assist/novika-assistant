package com.novika.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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

/** স্ক্রিন পড়া, ট্যাপ/টাইপ, ভাসমান মাইক বাটন, ওভারলে ও কথা বলা — সবই এখানে। */
class NovikaService : AccessibilityService(), TextToSpeech.OnInitListener {

    class Snapshot(
        val pkg: String,
        val text: String,
        private val nodes: List<AccessibilityNodeInfo>,
        private val labels: List<String>
    ) {
        fun node(id: Int): AccessibilityNodeInfo? = nodes.getOrNull(id)
        fun label(id: Int): String = labels.getOrElse(id) { "" }
    }

    companion object {
        @Volatile var instance: NovikaService? = null

        // টাকা-পয়সার অ্যাপে নোভিকা কিছু পড়বে বা চাপবে না
        val BLOCKED = listOf(
            "bkash", "nagad", "upay", "rocket", "dutchbangla", "brac", "ibbl", "paisa",
            "walletnfcrel", "paypal", "binance", "bank"
        )
        private const val ACCENT = 0xFF6C63FF.toInt()
        private const val RECORDING = 0xFFE5484D.toInt()
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    private var box: LinearLayout? = null
    private var statusView: TextView? = null
    private var buttonRow: LinearLayout? = null
    private var bubble: TextView? = null
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var hideRunnable: Runnable? = null

    @Volatile var current: Agent? = null
    @Volatile private var pendingAsk: CountDownLatch? = null
    @Volatile private var pendingAnswer: AtomicReference<String>? = null

    private fun prefs() = getSharedPreferences("novika", Context.MODE_PRIVATE)

    override fun onServiceConnected() {
        instance = this
        tts = TextToSpeech(this, this)
        main.post { buildOverlay(); refreshBubble() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        current = null
        pendingAsk?.countDown()
        main.post {
            recognizer?.destroy()
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            box?.let { runCatching { wm.removeView(it) } }
            bubble?.let { runCatching { wm.removeView(it) } }
        }
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = tts?.setLanguage(Locale("bn", "BD"))?.let { it >= TextToSpeech.LANG_AVAILABLE } ?: false
    }

    // ---------------- কমান্ড ও কাজ ----------------

    /** ভাসমান বাটন বা অ্যাপ থেকে আসা যেকোনো কথা */
    fun handleCommand(text: String) {
        showBox("“$text”")
        val local = Commands.local(text)
        when {
            Commands.isStop(text) -> stopTask()
            local != null -> {
                if (perform(local)) hideLater(1500) else flash("এই ফোনে এটা করা গেল না")
            }
            else -> startTask(text)
        }
    }

    fun startTask(task: String) {
        if (Providers.active(this).isEmpty()) {
            finishTask("আগে অ্যাপ খুলে একটি AI প্রোভাইডার ও key যোগ করুন।")
            return
        }
        current = null
        pendingAsk?.countDown()
        val agent = Agent(this, task)
        current = agent
        main.post {
            showBox("কাজ শুরু করছি…")
            setButtons(listOf(stopPair()))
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
            hideLater(9000)
        }
    }

    private fun flash(message: String) {
        main.post {
            showBox(message)
            setButtons(emptyList())
            hideLater(2000)
        }
    }

    private fun hideLater(ms: Long) {
        hideRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable { if (current == null && pendingAsk == null && !listening) box?.visibility = View.GONE }
        hideRunnable = r
        main.postDelayed(r, ms)
    }

    fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "novika")
    }

    // ---------------- ব্যবহারকারীকে জিজ্ঞেস ----------------

    /** হ্যাঁ/না বাটন বা মাইক দিয়ে উত্তর নেয়। এজেন্ট থ্রেড থেকে ডাকতে হবে। */
    fun ask(question: String): String {
        val latch = CountDownLatch(1)
        val answer = AtomicReference("উত্তর পাওয়া যায়নি")
        pendingAnswer = answer
        pendingAsk = latch
        main.post {
            showBox(question)
            speak(question)
            setButtons(listOf(
                "হ্যাঁ" to { answer.set("হ্যাঁ"); latch.countDown() },
                "না" to { answer.set("না"); latch.countDown() },
                "🎤 বলুন" to { onBubbleTap() },
                stopPair()
            ))
        }
        latch.await(120, TimeUnit.SECONDS)
        pendingAsk = null
        pendingAnswer = null
        main.post { setButtons(listOf(stopPair())) }
        return answer.get()
    }

    private fun listenOnce(onText: (String) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showBox("কথা শোনার সার্ভিস নেই।")
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        showBox("শুনছি…")
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { setListening(true) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                setListening(false)
                val msg = if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                    "মাইকের অনুমতি দিন: Settings → Apps → নোভিকা → Permissions"
                else "শুনতে পাইনি। মাইক বাটন আবার চাপুন।"
                showBox(msg)
                hideLater(3000)
            }
            override fun onResults(results: Bundle?) {
                setListening(false)
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t != null) onText(t) else { showBox("শুনতে পাইনি।"); hideLater(2500) }
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
        )
    }

    private fun setListening(on: Boolean) {
        listening = on
        (bubble?.background as? GradientDrawable)?.setColor(if (on) RECORDING else ACCENT)
    }

    private fun onBubbleTap() {
        if (listening) {
            recognizer?.cancel()
            setListening(false)
            hideLater(500)
            return
        }
        tts?.stop()
        val asking = pendingAsk
        val answer = pendingAnswer
        if (asking != null && answer != null) {
            listenOnce { t -> answer.set(t); asking.countDown() }
        } else {
            listenOnce { t -> handleCommand(t) }
        }
    }

    // ---------------- ওভারলে ----------------

    private fun stopPair(): Pair<String, () -> Unit> = "⏹ থামাও" to { stopTask() }

    private fun buildOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(0xEE141830.toInt())
                cornerRadius = 18 * density
            }
            visibility = View.GONE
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
            y = (96 * density).toInt()
        }
        wm.addView(b, lp)
        box = b
        statusView = s
        buttonRow = row

        buildBubble(wm, density)
    }

    private fun buildBubble(wm: WindowManager, density: Float) {
        val size = (56 * density).toInt()
        val m = resources.displayMetrics
        val v = TextView(this).apply {
            text = "🎤"
            textSize = 24f
            gravity = Gravity.CENTER
            alpha = 0.92f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            elevation = 8f
        }
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs().getInt("bx", m.widthPixels - size - (8 * density).toInt())
            y = prefs().getInt("by", m.heightPixels / 2)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragged = false
        val slop = 12 * density
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragged = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (dragged || Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        dragged = true
                        lp.x = (startX + dx).toInt().coerceIn(0, m.widthPixels - size)
                        lp.y = (startY + dy).toInt().coerceIn(0, m.heightPixels - size)
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) prefs().edit().putInt("bx", lp.x).putInt("by", lp.y).apply()
                    else onBubbleTap()
                    true
                }
                else -> false
            }
        }
        v.visibility = View.GONE
        wm.addView(v, lp)
        bubble = v
    }

    /** সেটিংসে চালু/বন্ধ বদলালে ডাকা হয় */
    fun refreshBubble() {
        main.post { bubble?.visibility = if (prefs().getBoolean("bubble", true)) View.VISIBLE else View.GONE }
    }

    private fun showBox(text: String) {
        statusView?.text = text
        box?.visibility = View.VISIBLE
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
        return swipePath(r.centerX().toFloat(), r.centerY().toFloat(), r.centerX().toFloat(), r.centerY().toFloat(), 60)
    }

    private fun swipePath(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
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

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)

    /** AI ছাড়া সরাসরি চালানো যায় এমন সিস্টেম কাজ */
    fun perform(a: Commands.Local): Boolean {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        return when (a) {
            // SCROLL_DOWN = কন্টেন্ট নিচে নামে = আঙুল ওপরে ওঠে
            Commands.Local.SCROLL_DOWN -> swipePath(x, m.heightPixels * 0.72f, x, m.heightPixels * 0.30f, 350)
            Commands.Local.SCROLL_UP -> swipePath(x, m.heightPixels * 0.30f, x, m.heightPixels * 0.72f, 350)
            Commands.Local.BACK -> back()
            Commands.Local.HOME -> home()
            Commands.Local.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            Commands.Local.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            Commands.Local.LOCK ->
                Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            Commands.Local.SCREENSHOT ->
                Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            Commands.Local.VOL_UP -> volume(AudioManager.ADJUST_RAISE)
            Commands.Local.VOL_DOWN -> volume(AudioManager.ADJUST_LOWER)
            Commands.Local.TORCH_ON -> torch(true)
            Commands.Local.TORCH_OFF -> torch(false)
        }
    }

    private fun volume(direction: Int): Boolean = runCatching {
        (getSystemService(AUDIO_SERVICE) as AudioManager)
            .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }.isSuccess

    private fun torch(on: Boolean): Boolean = runCatching {
        val cm = getSystemService(CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.first {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        cm.setTorchMode(id, on)
    }.isSuccess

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
