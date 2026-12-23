package com.novika.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.SystemClock
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.tts.UtteranceProgressListener
import java.util.Calendar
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
        val count: Int get() = nodes.size
    }

    companion object {
        @Volatile var autoStatus = "বন্ধ"
        @Volatile var lastHeard = ""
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

    // সবসময় শোনা
    private var autoOnPref = false
    private var screenOn = true
    private var ttsPause = false
    private var manualPause = false
    private var holdPause = false
    private var autoRecognizer: SpeechRecognizer? = null
    @Volatile private var autoRunning = false
    private var conversationUntil = 0L
    private val mutedByUs = HashSet<Int>()
    private var mediaActive = false
    private var quickFails = 0
    private var lastStart = 0L
    private val playbackCb = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            mediaActive = configs.orEmpty().any {
                val u = it.audioAttributes.usage
                u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME || u == AudioAttributes.USAGE_UNKNOWN
            }
            applyMute()
        }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            screenOn = i.action == Intent.ACTION_SCREEN_ON
            syncAuto()
        }
    }

    @Volatile var current: Agent? = null
    @Volatile private var stopCounter = 0
    @Volatile private var previewing = false
    @Volatile private var pendingAsk: CountDownLatch? = null
    @Volatile private var pendingAnswer: AtomicReference<String>? = null

    private fun prefs() = getSharedPreferences("novika", Context.MODE_PRIVATE)

    override fun onServiceConnected() {
        instance = this
        tts = TextToSpeech(this, this)
        screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, f)
        runCatching { (getSystemService(AUDIO_SERVICE) as AudioManager).registerAudioPlaybackCallback(playbackCb, main) }
        main.post { buildOverlay(); refreshBubble(); refreshAuto() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        current = null
        pendingAsk?.countDown()
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioPlaybackCallback(playbackCb) }
        autoOnPref = false
        applyMute()
        main.post {
            autoOnPref = false
            autoRecognizer?.destroy()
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
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { main.post { ttsPause = false; syncAuto() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { main.post { ttsPause = false; syncAuto() } }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { main.post { ttsPause = false; syncAuto() } }
        })
    }

    // ---------------- কমান্ড ও কাজ ----------------

    /** ভাসমান বাটন, সবসময়-শোনা বা অ্যাপ থেকে আসা যেকোনো কথা। ছোট কমান্ডে AI লাগে না। */
    fun handleCommand(text: String) {
        showBox("“$text”")
        val tile = Commands.quickTile(text)
        val local = Commands.local(text)
        val timer = Commands.timerSeconds(text)
        val click = Commands.clickTarget(text)
        when {
            Commands.isStop(text) -> stopTask()
            tile != null -> runTile(tile.first, tile.second)
            local != null -> if (perform(local)) hideLater(1500) else flash("এই ফোনে এটা করা গেল না")
            timer != null -> {
                if (setTimer(timer)) { flash("টাইমার সেট করলাম"); speak("টাইমার সেট করলাম") }
                else flash("টাইমার সেট করা গেল না")
            }
            click != null -> clickByLabel(click)
            else -> {
                val app = Commands.openExact(text, installedApps())
                if (app != null) {
                    if (isBlocked(app.packageName)) flash("নিরাপত্তার জন্য এই অ্যাপ খোলা নিষেধ")
                    else if (launch(app.packageName)) flash("${app.label} খুলছি")
                    else flash("অ্যাপটি খোলা গেল না")
                } else startTask(text)
            }
        }
    }

    private fun setTimer(seconds: Int): Boolean = runCatching {
        startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /**
     * ঝুঁকির বাটনের আগে:
     *  • টাকা/ডিলিট → সবসময় জিজ্ঞেস (হ্যাঁ/না বললেই হয়, স্ক্রিনে চাপতে হয় না)
     *  • পাঠানো/পোস্ট → ডিফল্টে জিজ্ঞেস ছাড়াই ৩ সেকেন্ড দেখায় ("থামো" বললে থামে); সেটিংসে চাইলে জিজ্ঞেস করবে
     */
    fun allowAction(label: String): Boolean {
        val hard = Commands.RISKY_HARD.containsMatchIn(label)
        val soft = !hard && Commands.RISKY_SOFT.containsMatchIn(label)
        if (!hard && !soft) return true
        val typed = focusedText()
        val what = if (typed.isNotBlank()) "“${typed.take(100)}” — “$label”" else "“$label”"
        if (soft && !prefs().getBoolean("askBeforeSend", false)) {
            val mark = stopCounter
            previewing = true
            status("পাঠাচ্ছি: $what\nথামাতে বলুন “থামো”")
            var left = 30
            while (left-- > 0 && stopCounter == mark) Thread.sleep(100)
            previewing = false
            return stopCounter == mark
        }
        return Commands.isYes(ask("$what চাপব? হ্যাঁ বা না বলুন"))
    }

    /** "সেন্ড চাপো" — স্ক্রিনের লেখা মিলিয়ে AI ছাড়াই চাপে */
    private fun clickByLabel(target: String) {
        Thread {
            val s = readScreen()
            val t = target.lowercase().replace(" ", "")
            val labels = (0 until s.count).map { s.label(it).lowercase().replace(" ", "") }
            var idx = labels.indexOfFirst { it == t }
            if (idx < 0) idx = labels.indexOfFirst { it.isNotEmpty() && (it.contains(t) || t.contains(it) && it.length >= 3) }
            val node = if (idx >= 0) s.node(idx) else null
            if (node == null) { flash("“$target” স্ক্রিনে খুঁজে পাইনি"); return@Thread }
            val label = s.label(idx)
            if (!allowAction(label)) { flash("বাতিল করলাম"); return@Thread }
            flash(if (tap(node)) "“$label” চাপলাম" else "চাপা গেল না")
        }.start()
    }

    // ---------------- কুইক সেটিংস টাইল ----------------

    private fun systemUiRoot(): AccessibilityNodeInfo? {
        val a = rootInActiveWindow
        if (a?.packageName?.toString()?.contains("systemui") == true) return a
        return windows.firstOrNull { it.root?.packageName?.toString()?.contains("systemui") == true }?.root
    }

    private fun findTile(tile: Commands.Tile): AccessibilityNodeInfo? {
        val root = systemUiRoot() ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestLen = Int.MAX_VALUE
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 30) return
            val raw = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase().trim()
            val first = raw.split(",", "\n").first().trim()
            if (n.isVisibleToUser && first.isNotEmpty() && first.length <= 30) {
                for (syn in tile.screen) {
                    val sc = if (first == syn) 3 else if (first.startsWith(syn)) 2 else if (first.contains(syn)) 1 else 0
                    if (sc > bestScore || (sc == bestScore && sc > 0 && first.length < bestLen)) {
                        best = n; bestScore = sc; bestLen = first.length
                    }
                }
            }
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        return best
    }

    private fun tileState(n: AccessibilityNodeInfo): Boolean? {
        var cur: AccessibilityNodeInfo? = n
        var d = 0
        val offRe = Regex("(\\boff\\b|বন্ধ)")
        val onRe = Regex("(\\bon\\b|চালু)")
        while (cur != null && d < 4) {
            val sd = if (Build.VERSION.SDK_INT >= 30) cur.stateDescription?.toString()?.lowercase() else null
            val txt = listOfNotNull(sd, cur.contentDescription?.toString()?.lowercase()).joinToString(" ")
            if (offRe.containsMatchIn(txt)) return false
            if (onRe.containsMatchIn(txt)) return true
            if (cur.isCheckable) return cur.isChecked
            cur = cur.parent
            d++
        }
        return null
    }

    private fun closeShade() {
        performGlobalAction(GLOBAL_ACTION_BACK)
        Thread.sleep(450)
        if (rootInActiveWindow?.packageName?.toString()?.contains("systemui") == true) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /** ওপরের ব্যানারের শর্টকাট (ওয়াইফাই, ডেটা, DND, এয়ারপ্লেন, আই কেয়ার…) AI ছাড়াই চালু/বন্ধ */
    private fun runTile(tile: Commands.Tile, want: Boolean?) {
        Thread {
            val m = resources.displayMetrics
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            Thread.sleep(1000)
            var node: AccessibilityNodeInfo? = null
            for (page in 0 until 4) {
                node = findTile(tile)
                if (node != null) break
                swipePath(m.widthPixels * 0.85f, m.heightPixels * 0.30f, m.widthPixels * 0.15f, m.heightPixels * 0.30f, 300)
                Thread.sleep(700)
            }
            if (node == null) {
                closeShade()
                if (Providers.active(this).isNotEmpty()) {
                    val act = when (want) { true -> "চালু করো"; false -> "বন্ধ করো"; null -> "চাপো" }
                    startTask("কুইক সেটিংস খুলে “${tile.bn}” টাইল $act")
                } else flash("“${tile.bn}” শর্টকাট খুঁজে পাইনি")
                return@Thread
            }
            val before = tileState(node)
            if (want != null && before == want) {
                closeShade()
                info("${tile.bn} আগে থেকেই ${if (want) "চালু" else "বন্ধ"}")
                return@Thread
            }
            tap(node)
            Thread.sleep(900)
            val after = findTile(tile)?.let { tileState(it) }
            closeShade()
            val msg = when {
                after != null && want != null && after != want -> "${tile.bn} ${if (want) "চালু" else "বন্ধ"} হয়নি, ফোনে একবার দেখুন"
                after != null -> "${tile.bn} ${if (after) "চালু" else "বন্ধ"} করলাম"
                else -> "${tile.bn} চাপলাম"
            }
            info(msg)
        }.start()
    }

    fun startTask(task: String) {
        if (Providers.active(this).isEmpty()) {
            finishTask("আগে অ্যাপ খুলে একটি AI প্রোভাইডার ও key যোগ করুন।")
            return
        }
        current = null
        pendingAsk?.countDown()
        // অ্যাপের নাম কমান্ডে থাকলে AI-কে জিজ্ঞেস না করেই আগে খুলে দিই (একটি অনুরোধ বাঁচে)
        val pre = Commands.leadingApp(task, installedApps())?.takeIf { !isBlocked(it.packageName) }
        val opened = if (pre != null && launch(pre.packageName)) pre.label else null
        val agent = Agent(this, task, opened)
        current = agent
        main.post {
            showBox("কাজ শুরু করছি…")
            setButtons(listOf(stopPair()))
        }
        Thread { agent.run() }.start()
    }

    private fun stopTask() {
        stopCounter++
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
        main.post {
            if (ttsReady) {
                ttsPause = true
                syncAuto()
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "novika")
            }
        }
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
        manualPause = true
        syncAuto()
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
        if (!on) { manualPause = false; syncAuto() }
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
                    else if (e.eventTime - e.downTime > 700) toggleAlways()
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

    /** বাটন ১ সেকেন্ড চেপে ধরলে "সবসময় শোনা" চালু/বন্ধ */
    private fun toggleAlways() {
        val now = !prefs().getBoolean("always", true)
        prefs().edit().putBoolean("always", now).apply()
        refreshAuto()
        flash(if (now) "সবসময় শোনা চালু" else "সবসময় শোনা বন্ধ")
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
            Commands.Local.SCROLL_TOP -> {
                Thread { repeat(5) { swipePath(x, m.heightPixels * 0.30f, x, m.heightPixels * 0.80f, 250); Thread.sleep(450) } }.start()
                true
            }
            Commands.Local.TIME -> { info("এখন ${timeText()}"); true }
            Commands.Local.DATE -> { info(dateText()); true }
            Commands.Local.BATTERY -> {
                val p = (getSystemService(BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                info("ব্যাটারি ${Commands.bn(p)} শতাংশ"); true
            }
            Commands.Local.SETTINGS -> openSettings(Settings.ACTION_SETTINGS, "সেটিংস খুলছি")
            Commands.Local.QUICK_SETTINGS -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            Commands.Local.POWER_MENU -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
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

    private fun info(text: String) {
        flash(text)
        speak(text)
    }

    private fun openSettings(action: String, message: String): Boolean {
        val ok = runCatching { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (ok) info(message)
        return ok
    }

    private fun timeText(): String {
        val c = Calendar.getInstance()
        val h = c.get(Calendar.HOUR_OF_DAY)
        val period = when (h) { in 5..11 -> "সকাল"; in 12..15 -> "দুপুর"; in 16..17 -> "বিকাল"; in 18..19 -> "সন্ধ্যা"; else -> "রাত" }
        val h12 = if (h % 12 == 0) 12 else h % 12
        val min = c.get(Calendar.MINUTE)
        return "$period ${Commands.bn(h12)}টা" + if (min > 0) " ${Commands.bn(min)} মিনিট" else ""
    }

    private fun dateText(): String {
        val c = Calendar.getInstance()
        val months = listOf("জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর")
        val days = listOf("রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার")
        return "আজ ${days[c.get(Calendar.DAY_OF_WEEK) - 1]}, ${Commands.bn(c.get(Calendar.DAY_OF_MONTH))} ${months[c.get(Calendar.MONTH)]} ${Commands.bn(c.get(Calendar.YEAR))}"
    }

    // ---------------- সবসময় শোনা ("নোভিকা …") ----------------

    private fun autoWanted() = autoOnPref && screenOn && !ttsPause && !manualPause && !holdPause

    fun refreshAuto() {
        main.post {
            autoOnPref = prefs().getBoolean("always", true) &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            syncAuto()
        }
    }

    /** অ্যাপের নিজের মাইক ব্যবহারের সময় সাময়িক থামাতে */
    fun autoHold(hold: Boolean) {
        main.post { holdPause = hold; syncAuto() }
    }

    private fun syncAuto() {
        if (autoWanted()) {
            if (!autoRunning) main.postDelayed({ autoStart() }, 400)
        } else if (autoRunning || autoRecognizer != null) {
            runCatching { autoRecognizer?.cancel(); autoRecognizer?.destroy() }
            autoRecognizer = null
            autoRunning = false
        }
        if (!autoOnPref) autoStatus = "বন্ধ"
        applyMute()
    }

    private fun scheduleAuto(ms: Long) { main.postDelayed({ autoStart() }, ms) }

    /**
     * Google-এর "টং" শব্দ থামাতে: সবসময় শোনার সময় (এবং কোনো মিডিয়া না চললে) মিউজিক ও সিস্টেম স্ট্রিম মিউট রাখি।
     * ভিডিও/গান শুরু হলে বা নোভিকা কথা বললে সঙ্গে সঙ্গে আনমিউট হয়।
     */
    private fun applyMute() {
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val want = autoWanted() && !mediaActive && !ttsPause
            for (st in listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_SYSTEM)) {
                if (want && st !in mutedByUs && !am.isStreamMute(st)) {
                    if (runCatching { am.adjustStreamVolume(st, AudioManager.ADJUST_MUTE, 0) }.isSuccess) mutedByUs.add(st)
                } else if (!want && st in mutedByUs) {
                    runCatching { am.adjustStreamVolume(st, AudioManager.ADJUST_UNMUTE, 0) }
                    mutedByUs.remove(st)
                }
            }
        }
    }

    private fun errName(e: Int) = when (e) {
        1 -> "নেটওয়ার্ক টাইমআউট"; 2 -> "নেটওয়ার্ক সমস্যা"; 3 -> "অডিও সমস্যা"; 4 -> "সার্ভার সমস্যা"
        5 -> "ক্লায়েন্ট"; 6 -> "কথা শোনা যায়নি"; 7 -> "বোঝা যায়নি"; 8 -> "সার্ভিস ব্যস্ত"
        9 -> "মাইকের অনুমতি নেই"; 10 -> "অনুরোধ বেশি"; 11 -> "সার্ভিস বন্ধ"; 12 -> "ভাষা সমর্থিত নয়"
        13 -> "ভাষা প্যাক নেই"; else -> "অজানা"
    }

    private fun stopAlways(reason: String) {
        autoOnPref = false
        prefs().edit().putBoolean("always", false).apply()
        autoStatus = reason
        syncAuto()
        flash(reason)
    }

    private fun autoStart() {
        if (!autoWanted() || autoRunning) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopAlways("কথা শোনার সার্ভিস নেই। Google অ্যাপ ও Speech Services আপডেট করুন।")
            return
        }
        runCatching { autoRecognizer?.destroy() }
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        autoRecognizer = r
        autoRunning = true
        lastStart = SystemClock.elapsedRealtime()
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { autoStatus = "শুনছি…" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                autoRunning = false
                val quick = SystemClock.elapsedRealtime() - lastStart < 900
                autoStatus = "ত্রুটি $error: ${errName(error)}"
                when {
                    error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        stopAlways("মাইকের অনুমতি নেই, সবসময় শোনা বন্ধ। Settings → Apps → নোভিকা → Permissions")
                    error == 12 || error == 13 ->
                        stopAlways("বাংলা ভাষার সমর্থন/প্যাক নেই। Google অ্যাপ → সেটিংস → ভয়েস → ভাষা থেকে বাংলা নামান। সবসময় শোনা বন্ধ করলাম।")
                    (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) && !quick -> {
                        quickFails = 0
                        scheduleAuto(250)
                    }
                    else -> {
                        quickFails++
                        if (quickFails >= 6) stopAlways("সবসময় শোনা বারবার ব্যর্থ হচ্ছে (ত্রুটি $error: ${errName(error)}), তাই বন্ধ করলাম।")
                        else scheduleAuto(minOf(1000L shl quickFails, 20_000L))
                    }
                }
            }
            override fun onResults(results: Bundle?) {
                autoRunning = false
                quickFails = 0
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) {
                    lastHeard = t
                    autoStatus = "শুনেছে: $t"
                    processAuto(t)
                }
                scheduleAuto(250)
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
        )
    }

    private fun processAuto(text: String) {
        val ask = pendingAsk
        val ans = pendingAnswer
        if (ask != null && ans != null) { ans.set(text); ask.countDown(); return }
        if ((current != null || previewing) && Commands.isStop(text)) { stopTask(); return }
        val now = System.currentTimeMillis()
        val rest = Commands.stripWake(text) ?: (if (now < conversationUntil) text else null) ?: return
        conversationUntil = now + 10_000
        if (rest.isBlank()) {
            showBox("জি, বলুন")
            speak("জি, বলুন")
            hideLater(4000)
            return
        }
        handleCommand(rest)
    }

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
