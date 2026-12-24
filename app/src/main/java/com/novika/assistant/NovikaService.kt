package com.novika.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.telephony.SmsManager
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** স্ক্রিন পড়া, ট্যাপ/টাইপ, ভাসমান মাইক বাটন, ওভারলে, কথা বলা এবং AI ছাড়া কমান্ড চালানো — সবই এখানে। */
class NovikaService : AccessibilityService(), TextToSpeech.OnInitListener {

    class Snapshot(
        val pkg: String,
        val text: String,
        private val nodes: List<AccessibilityNodeInfo>,
        private val labels: List<String>,
        val texts: List<String> = labels
    ) {
        fun node(id: Int): AccessibilityNodeInfo? = nodes.getOrNull(id)
        fun label(id: Int): String = labels.getOrElse(id) { "" }
        val count: Int get() = nodes.size
    }

    companion object {
        @Volatile var lastHeard = ""
        @Volatile var instance: NovikaService? = null

        // টাকা-পয়সার অ্যাপে নোভিকা কিছু পড়বে বা চাপবে না
        val BLOCKED = listOf(
            "bkash", "nagad", "upay", "rocket", "dutchbangla", "brac", "ibbl", "paisa",
            "walletnfcrel", "paypal", "binance", "bank"
        )
        private const val ACCENT = 0xFF6C63FF.toInt()
        private const val RECORDING = 0xFFE5484D.toInt()
        private val SEARCH_RE = Regex("search|find|খুঁজ|খোঁজ|সার্চ|খুজ", RegexOption.IGNORE_CASE)
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    private var box: LinearLayout? = null
    private var statusView: TextView? = null
    private var buttonRow: LinearLayout? = null
    private var bubble: TextView? = null
    private var badgeView: FrameLayout? = null
    private var hideRunnable: Runnable? = null

    @Volatile private var numbered: List<AccessibilityNodeInfo> = emptyList()
    @Volatile private var numberedAt = 0L

    @Volatile var current: Agent? = null
    @Volatile private var stopCounter = 0
    @Volatile private var previewing = false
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
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            box?.let { runCatching { wm.removeView(it) } }
            bubble?.let { runCatching { wm.removeView(it) } }
            badgeView?.let { runCatching { wm.removeView(it) } }
        }
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = tts?.setLanguage(Locale("bn", "BD"))?.let { it >= TextToSpeech.LANG_AVAILABLE } ?: false
    }

    // ---------------- ভয়েস (মাইক বাটন চাপলে) ----------------

    /** ভাসমান মাইক বা অ্যাপের মাইক: Google-এর ভয়েস ডায়ালগ খুলে কথা নেয়। */
    fun startVoice() {
        tts?.stop()
        showBox("শুনছি… বলুন")
        setButtons(emptyList())
        (bubble?.background as? GradientDrawable)?.setColor(RECORDING)
        val ok = runCatching {
            startActivity(
                Intent(this, VoiceActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }.isSuccess
        if (!ok) voiceError("মাইক খোলা গেল না। নোভিকা অ্যাপ খুলে টাইপ করে কমান্ড দিন।")
    }

    fun voiceError(message: String) {
        main.post { (bubble?.background as? GradientDrawable)?.setColor(ACCENT) }
        flash(message)
    }

    /** ভয়েসের ফল (একাধিক সম্ভাব্য বাক্য) */
    fun voiceResult(alts: List<String>) {
        main.post { (bubble?.background as? GradientDrawable)?.setColor(ACCENT) }
        val list = alts.map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty()) {
            flash("শুনতে পাইনি। মাইক আবার চাপুন।")
            return
        }
        lastHeard = list[0]
        val asking = pendingAsk
        val answer = pendingAnswer
        if (asking != null && answer != null) {
            answer.set(list.firstOrNull { Commands.isYes(it) } ?: list[0])
            asking.countDown()
            return
        }
        showBox("“${list[0]}”")
        // ডায়ালগ বন্ধ হয়ে আগের অ্যাপ স্ক্রিনে ফিরতে একটু সময় দিই
        main.postDelayed({ handleCommand(list) }, 650)
    }

    // ---------------- কমান্ড ও কাজ ----------------

    /** টাইপ করা একটি কমান্ড */
    fun handleCommand(text: String) = handleCommand(listOf(text))

    /**
     * ধাপ: ১) AI ছাড়া ইঞ্জিন  ২) স্ক্রিনের লেখার সাথে মিলিয়ে ক্লিক  ৩) তবেই AI।
     */
    fun handleCommand(alts: List<String>) {
        Thread {
            try {
                val apps = installedApps()
                var cmd: Engine.Cmd? = null
                var said = alts[0]
                for (a in alts) {
                    val c = Engine.parse(a, apps)
                    if (c != null) { cmd = c; said = a; break }
                }
                if (cmd != null) {
                    if (cmd != Engine.Cmd.Stop) status("বুঝেছি: ${Engine.describe(cmd)}")
                    exec(cmd)
                    return@Thread
                }
                // স্ক্রিনের যেকোনো লেখা বললেই সেটাতে ক্লিক (AI ছাড়া)
                for (a in alts) {
                    if (Engine.tokens(a).size in 1..3 && clickLabel(a, 85, quiet = true)) return@Thread
                }
                startTask(alts[0])
            } catch (e: Exception) {
                flash("সমস্যা: ${e.message ?: e.javaClass.simpleName}")
            }
        }.start()
    }

    private fun exec(c: Engine.Cmd) {
        when (c) {
            Engine.Cmd.Stop -> stopTask()
            is Engine.Cmd.Local -> if (perform(c.a)) hideLater(1500) else flash("এই ফোনে এটা করা গেল না")
            is Engine.Cmd.Tile -> runTile(c.tile, c.want)
            is Engine.Cmd.Timer ->
                if (setTimer(c.seconds)) { flash("টাইমার সেট করলাম"); speak("টাইমার সেট করলাম") } else flash("টাইমার সেট করা গেল না")
            is Engine.Cmd.Alarm -> setAlarm(c.hour, c.minute)
            is Engine.Cmd.OpenApp -> openApp(c.app)
            is Engine.Cmd.Click -> clickLabel(c.target, 60, quiet = false)
            is Engine.Cmd.ClickNumber -> clickNumber(c.n)
            Engine.Cmd.ShowNumbers -> showNumbers()
            Engine.Cmd.HideNumbers -> { main.post { hideBadges() }; flash("নম্বর লুকালাম") }
            is Engine.Cmd.Search -> {
                if (doSearch(c.query, c.app)) flash("সার্চ করলাম: ${c.query}")
            }
            is Engine.Cmd.Play -> doPlay(c.title, c.app)
            is Engine.Cmd.Type -> typeFocused(c.text)
            Engine.Cmd.Clear -> typeFocused("")
            Engine.Cmd.Copy -> editAction(AccessibilityNodeInfo.ACTION_COPY, "কপি করলাম")
            Engine.Cmd.Paste -> editAction(AccessibilityNodeInfo.ACTION_PASTE, "পেস্ট করলাম")
            Engine.Cmd.SelectAll -> selectAll()
            Engine.Cmd.Enter -> pressEnterFocused()
            is Engine.Cmd.Media -> mediaKey(c.key)
            is Engine.Cmd.Call -> doCall(c.who)
            is Engine.Cmd.Message -> doMessage(c)
            is Engine.Cmd.Web -> webSearch(c.query)
            is Engine.Cmd.Navigate -> navigate(c.place)
            is Engine.Cmd.Brightness -> setBrightness(c)
            is Engine.Cmd.Ringer -> setRinger(c.mode)
            is Engine.Cmd.Info -> info(c.text)
            else -> {}
        }
    }

    private fun has(perm: String) = checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun setTimer(seconds: Int): Boolean = runCatching {
        startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    private fun setAlarm(h: Int, m: Int) {
        val ok = runCatching {
            startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (ok) info("অ্যালার্ম ${Commands.bn(h)}:${"%02d".format(m).map { if (it in '0'..'9') ('০' + (it - '0')) else it }.joinToString("")} এ সেট করলাম")
        else flash("অ্যালার্ম সেট করা গেল না")
    }

    private fun openApp(app: Commands.App) {
        if (isBlocked(app.packageName)) flash("নিরাপত্তার জন্য এই অ্যাপ খোলা নিষেধ")
        else if (launch(app.packageName)) flash("${app.label} খুলছি")
        else flash("অ্যাপটি খোলা গেল না")
    }

    /**
     * ঝুঁকির বাটনের আগে:
     *  • টাকা/ডিলিট → সবসময় জিজ্ঞেস (হ্যাঁ/না বললেই হয়)
     *  • পাঠানো/পোস্ট → ডিফল্টে ৩ সেকেন্ড দেখায় (⏹ চাপলে বা 🎤 চেপে “থামো” বললে থামে)
     */
    fun allowAction(label: String): Boolean {
        val hard = Commands.RISKY_HARD.containsMatchIn(label)
        val soft = !hard && Commands.RISKY_SOFT.containsMatchIn(label)
        if (!hard && !soft) return true
        val typed = focusedText()
        val what = if (typed.isNotBlank()) "“${typed.take(100)}” — “$label”" else "“$label”"
        if (soft) return confirmSoft("চাপছি: $what")
        return Commands.isYes(ask("$what চাপব? হ্যাঁ বা না বলুন"))
    }

    /** নরম নিশ্চিতকরণ: ৩ সেকেন্ড প্রিভিউ, থামাতে না বললে এগোয়। false = থামানো হয়েছে */
    fun confirmSoft(what: String): Boolean {
        if (prefs().getBoolean("askBeforeSend", false)) return Commands.isYes(ask("$what — করব? হ্যাঁ বা না বলুন"))
        val mark = stopCounter
        previewing = true
        main.post {
            showBox("$what\n৩ সেকেন্ডে হবে — থামাতে ⏹ চাপুন")
            setButtons(listOf(stopPair()))
        }
        var left = 30
        while (left-- > 0 && stopCounter == mark) Thread.sleep(100)
        previewing = false
        main.post { setButtons(emptyList()) }
        return stopCounter == mark
    }

    // ---------------- স্ক্রিনের লেখা মিলিয়ে ক্লিক (AI ছাড়া) ----------------

    private fun bestNode(target: String, s: Snapshot, min: Int): Int {
        var bi = -1
        var bs = 0
        for (i in 0 until s.count) {
            val node = s.node(i) ?: continue
            if (node.isEditable) continue
            var sc = Engine.Match.score(target, s.texts[i])
            if (sc == 0) sc = Engine.Match.score(target, s.label(i))
            if (sc <= 0) continue
            sc = sc * 10 + (if (node.isClickable) 5 else 0)
            if (sc > bs) { bs = sc; bi = i }
        }
        return if (bs >= min * 10) bi else -1
    }

    /** true = কাজ হয়েছে/চেষ্টা হয়েছে (আর AI-তে যাওয়া লাগবে না) */
    private fun clickLabel(target: String, min: Int, quiet: Boolean): Boolean {
        val s = readScreen()
        val idx = bestNode(target, s, min)
        val node = if (idx >= 0) s.node(idx) else null
        if (node == null) {
            if (!quiet) flash("“$target” স্ক্রিনে খুঁজে পাইনি")
            return false
        }
        val label = s.texts[idx].ifBlank { s.label(idx) }
        if (!allowAction(label)) { flash("বাতিল করলাম"); return true }
        flash(if (tap(node)) "“${label.take(40)}” চাপলাম" else "চাপা গেল না")
        return true
    }

    // ---------------- নম্বর ব্যাজ ----------------

    private fun allNodes(): List<AccessibilityNodeInfo> {
        val root = rootInActiveWindow ?: return emptyList()
        if (isBlocked(root.packageName?.toString() ?: "")) return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        fun w(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40 || out.size > 700 || !n.isVisibleToUser) return
            out.add(n)
            for (i in 0 until n.childCount) w(n.getChild(i), d + 1)
        }
        w(root, 0)
        return out
    }

    private fun rectOf(n: AccessibilityNodeInfo): Rect = Rect().also { n.getBoundsInScreen(it) }

    private fun clickableNodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val seen = HashSet<String>()
        for (n in allNodes()) {
            if (!(n.isClickable || n.isCheckable) || n.isPassword) continue
            val r = rectOf(n)
            if (r.width() < 24 || r.height() < 24) continue
            if (!seen.add("${r.left},${r.top},${r.right},${r.bottom}")) continue
            out.add(n)
        }
        return out.sortedWith(compareBy({ rectOf(it).top / 48 }, { rectOf(it).left })).take(50)
    }

    private fun showNumbers() {
        val list = clickableNodes()
        if (list.isEmpty()) { flash("স্ক্রিনে চাপার মতো কিছু পাইনি"); return }
        numbered = list
        numberedAt = System.currentTimeMillis()
        main.post {
            showBadges(list)
            showBox("নম্বর দেখাচ্ছি — বলুন “৫ চাপো”")
            setButtons(emptyList())
            hideLater(6000)
        }
    }

    private fun showBadges(list: List<AccessibilityNodeInfo>) {
        hideBadges()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val c = FrameLayout(this)
        list.forEachIndexed { i, n ->
            val r = rectOf(n)
            val t = TextView(this).apply {
                text = (i + 1).toString()
                textSize = 11f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding((5 * d).toInt(), (1 * d).toInt(), (5 * d).toInt(), (1 * d).toInt())
                background = GradientDrawable().apply { setColor(0xEEE5484D.toInt()); cornerRadius = 8 * d }
            }
            val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = r.left
            lp.topMargin = r.top
            c.addView(t, lp)
        }
        val wlp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        wm.addView(c, wlp)
        badgeView = c
        c.post {
            val loc = IntArray(2)
            c.getLocationOnScreen(loc)
            for (k in 0 until c.childCount) {
                c.getChildAt(k).translationX = -loc[0].toFloat()
                c.getChildAt(k).translationY = -loc[1].toFloat()
            }
        }
        main.postDelayed({ hideBadges() }, 30_000)
    }

    private fun hideBadges() {
        badgeView?.let {
            runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        }
        badgeView = null
    }

    private fun clickNumber(n: Int) {
        val fresh = System.currentTimeMillis() - numberedAt < 60_000 && numbered.isNotEmpty()
        val list = if (fresh) numbered else clickableNodes()
        val node = list.getOrNull(n - 1)
        if (node == null) { flash("${Commands.bn(n)} নম্বর পাইনি। আগে বলুন “নম্বর দেখাও”"); return }
        val label = (node.text ?: node.contentDescription ?: "").toString()
        main.post { hideBadges() }
        if (!allowAction(label)) { flash("বাতিল করলাম"); return }
        flash(if (tap(node)) "${Commands.bn(n)} নম্বর চাপলাম" else "চাপা গেল না")
    }

    // ---------------- সার্চ ও প্লে ----------------

    private fun waitForPkg(pkg: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (rootInActiveWindow?.packageName?.toString() == pkg) return true
            Thread.sleep(250)
        }
        return false
    }

    private fun openAndWait(app: Commands.App): Boolean {
        if (isBlocked(app.packageName)) { flash("নিরাপত্তার জন্য এই অ্যাপ খোলা নিষেধ"); return false }
        if (!launch(app.packageName)) { flash("${app.label} খোলা গেল না"); return false }
        waitForPkg(app.packageName, 7000)
        Thread.sleep(1500)
        return true
    }

    private fun findSearchField(): AccessibilityNodeInfo? {
        val eds = allNodes().filter { it.isEditable && !it.isPassword }
        if (eds.isEmpty()) return null
        eds.firstOrNull { SEARCH_RE.containsMatchIn(fullLabel(it)) }?.let { return it }
        return eds.singleOrNull()
    }

    private fun findSearchIcon(): AccessibilityNodeInfo? {
        for (n in allNodes()) {
            if (n.isEditable) continue
            val l = Engine.norm(fullLabel(n))
            if (l.isEmpty() || l.length > 24) continue
            val first = l.split(" ").first()
            if (first == "search" || first == "সার্চ" || first == "খুঁজুন" || first == "find") return n
        }
        return null
    }

    private fun imeKey(): AccessibilityNodeInfo? {
        val w = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        val root = w.root ?: return null
        var found: AccessibilityNodeInfo? = null
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 25 || found != null) return
            val l = Engine.norm(fullLabel(n))
            if (l in setOf("search", "go", "enter", "done", "send", "সার্চ", "খুঁজুন", "এন্টার", "যান")) { found = n; return }
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        return found
    }

    private fun submitSearch(field: AccessibilityNodeInfo) {
        val k = imeKey()
        if (k != null) { tap(k); return }
        if (!pressEnter(field)) {
            // শেষ চেষ্টা: কীবোর্ড ছাড়া এন্টার-বাটন না পেলে ফোকাসড ঘরে এন্টার
            focusedNode()?.let { pressEnter(it) }
        }
    }

    /** সার্চ বক্সে লিখে সার্চ। app থাকলে আগে সেটা খোলে। */
    private fun doSearch(query: String, app: Commands.App?): Boolean {
        if (app != null && !openAndWait(app)) return false
        var field = findSearchField()
        if (field == null) {
            findSearchIcon()?.let { tap(it); Thread.sleep(1000) }
            field = findSearchField()
        }
        if (field == null) {
            if (app == null) { webSearch(query); return false }
            flash("${app.label}-এ সার্চ বক্স পাইনি")
            return false
        }
        tap(field)
        Thread.sleep(300)
        if (!typeText(field, query)) { flash("লেখা গেল না"); return false }
        Thread.sleep(600)
        submitSearch(field)
        return true
    }

    private fun tapMatchingTitle(title: String): Boolean {
        val s = readScreen()
        val idx = Engine.Match.bestTitle(title, s.texts.mapIndexed { i, t -> if (s.node(i)?.isEditable == true) "" else t })
        val node = if (idx >= 0) s.node(idx) else null
        return node != null && tap(node)
    }

    private fun tapFirstResult(): Boolean {
        val s = readScreen()
        for (i in 0 until s.count) {
            val n = s.node(i) ?: continue
            if (n.isEditable || !n.isClickable) continue
            if (s.texts[i].length >= 25) return tap(n)
        }
        return false
    }

    private fun doPlay(title: String, app: Commands.App?) {
        if (app == null && tapMatchingTitle(title)) { flash("“$title” চালালাম"); return }
        val target = app ?: Engine.resolveApp("youtube", installedApps(), fuzzy = false)
        if (target == null) { flash("প্লে করার অ্যাপ পেলাম না"); return }
        if (app != null && tapMatchingTitle(title) && rootInActiveWindow?.packageName?.toString() == app.packageName) {
            flash("“$title” চালালাম"); return
        }
        if (!doSearch(title, target)) return
        Thread.sleep(2500)
        var done = false
        for (k in 0 until 4) {
            if (tapMatchingTitle(title)) { done = true; break }
            Thread.sleep(1200)
        }
        if (done) flash("“$title” চালালাম")
        else if (tapFirstResult()) flash("প্রথম ফলাফল চালালাম")
        else flash("“$title” খুঁজে পাইনি")
    }

    // ---------------- লেখা/সম্পাদনা ----------------

    private fun focusedNode(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: allNodes().firstOrNull { it.isEditable && it.isFocused }

    private fun editTarget(): AccessibilityNodeInfo? =
        focusedNode() ?: allNodes().filter { it.isEditable && !it.isPassword }.singleOrNull()

    private fun typeFocused(text: String) {
        val n = editTarget()
        if (n == null) { flash("লেখার ঘর পাইনি। আগে ঘরে একবার চাপুন"); return }
        flash(if (typeText(n, text)) (if (text.isEmpty()) "লেখা মুছলাম" else "লিখলাম") else "লেখা গেল না")
    }

    private fun editAction(action: Int, ok: String) {
        val n = editTarget()
        if (n == null) { flash("লেখার ঘর পাইনি"); return }
        flash(if (n.performAction(action)) ok else "হলো না")
    }

    private fun selectAll() {
        val n = editTarget()
        if (n == null) { flash("লেখার ঘর পাইনি"); return }
        val len = n.text?.length ?: 0
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
        }
        flash(if (n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)) "সব সিলেক্ট করলাম" else "হলো না")
    }

    private fun pressEnterFocused() {
        val n = editTarget()
        val k = imeKey()
        when {
            k != null -> { tap(k); flash("এন্টার চাপলাম") }
            n != null && pressEnter(n) -> flash("এন্টার চাপলাম")
            else -> flash("এন্টার চাপা গেল না")
        }
    }

    // ---------------- মিডিয়া, কল, মেসেজ, ওয়েব, নেভিগেশন ----------------

    private fun mediaKey(key: String) {
        val code = when (key) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val ok = runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }.isSuccess
        flash(if (ok) "হয়েছে" else "মিডিয়া কন্ট্রোল কাজ করল না")
    }

    private fun resolveNumber(who: String): Contacts.C? {
        val digits = who.map { if (it in '০'..'৯') ('0' + (it - '০')) else it }.filter { it.isDigit() }
        if (digits.length >= 7) return Contacts.C(who, digits)
        return Contacts.find(this, who)
    }

    private fun contactHelp(who: String) {
        if (!Contacts.allowed(this)) flash("কন্টাক্টে “$who” খুঁজতে অনুমতি লাগবে: নোভিকা অ্যাপ → সেটআপ → কন্টাক্ট অনুমতি")
        else flash("কন্টাক্টে “$who” পাইনি")
    }

    private fun doCall(who: String) {
        val c = resolveNumber(who)
        if (c == null) { contactHelp(who); return }
        if (!confirmSoft("কল করছি: ${c.name} (${c.number})")) { flash("বাতিল করলাম"); return }
        val uri = Uri.parse("tel:" + Uri.encode(c.number))
        val action = if (has(android.Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val ok = runCatching { startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!ok) flash("কল করা গেল না")
    }

    private fun doMessage(m: Engine.Cmd.Message) {
        val c = resolveNumber(m.who)
        if (c == null) {
            if (Providers.active(this).isNotEmpty() && !Contacts.allowed(this)) {
                startTask("WhatsApp খুলে “${m.who}” কে এই মেসেজ পাঠাও: ${m.text}")
            } else contactHelp(m.who)
            return
        }
        if (!confirmSoft("পাঠাচ্ছি → ${c.name}: “${m.text.take(80)}”")) { flash("বাতিল করলাম"); return }
        if (m.sms) sendSms(c, m.text) else sendWhatsApp(c, m.text)
    }

    private fun sendSms(c: Contacts.C, text: String) {
        if (has(android.Manifest.permission.SEND_SMS)) {
            val ok = runCatching {
                val sm = if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
                sm.sendMultipartTextMessage(c.number, null, sm.divideMessage(text), null, null)
            }.isSuccess
            info(if (ok) "${c.name}-কে এসএমএস পাঠালাম" else "এসএমএস পাঠানো গেল না")
            return
        }
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.number)))
                .putExtra("sms_body", text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!ok) { flash("এসএমএস অ্যাপ খোলা গেল না"); return }
        Thread.sleep(2500)
        if (!tapSendButton()) flash("সেন্ড বাটন পাইনি, নিজে চাপুন")
    }

    private fun tapSendButton(): Boolean {
        for (k in 0 until 7) {
            val s = readScreen()
            for (i in 0 until s.count) {
                val n = s.node(i) ?: continue
                if (n.isEditable) continue
                val l = Engine.norm(s.texts[i])
                if ((l == "send" || l == "পাঠান" || l.startsWith("send ") || l == "সেন্ড") && (n.isClickable || n.parent?.isClickable == true)) {
                    return tap(n)
                }
            }
            Thread.sleep(700)
        }
        return false
    }

    private fun sendWhatsApp(c: Contacts.C, text: String) {
        val installed = installedApps().map { it.packageName }
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { it in installed }
        if (pkg == null) { flash("WhatsApp ইনস্টল নেই"); return }
        val uri = Uri.parse("https://wa.me/${Contacts.intl(c.number)}?text=" + Uri.encode(text))
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!ok) { flash("WhatsApp খোলা গেল না"); return }
        waitForPkg(pkg, 8000)
        Thread.sleep(1800)
        flash(if (tapSendButton()) "${c.name}-কে পাঠালাম" else "সেন্ড বাটন পাইনি, নিজে চাপুন")
    }

    private fun webSearch(q: String) {
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess || runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        flash(if (ok) "গুগলে সার্চ: $q" else "ওয়েব সার্চ করা গেল না")
    }

    private fun navigate(place: String) {
        val ok = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place)))
                .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess || runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        flash(if (ok) "$place-এর রাস্তা খুলছি" else "ম্যাপ খোলা গেল না")
    }

    private fun setBrightness(b: Engine.Cmd.Brightness) {
        if (!Settings.System.canWrite(this)) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            flash("ব্রাইটনেস বদলাতে নোভিকাকে অনুমতি দিন, তারপর আবার বলুন")
            return
        }
        val ok = runCatching {
            val cr = contentResolver
            val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
            val v = (b.absPct?.let { it * 255 / 100 } ?: (cur + b.deltaPct * 255 / 100)).coerceIn(1, 255)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, v)
        }.isSuccess
        flash(if (ok) "ব্রাইটনেস ঠিক করলাম" else "ব্রাইটনেস বদলানো গেল না")
    }

    private fun setRinger(mode: String) {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val m = when (mode) {
            "silent" -> AudioManager.RINGER_MODE_SILENT
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        val ok = runCatching { am.ringerMode = m }.isSuccess
        if (ok) info(when (mode) { "silent" -> "সাইলেন্ট করলাম"; "vibrate" -> "ভাইব্রেট মোড করলাম"; else -> "নরমাল মোড করলাম" })
        else if (mode == "silent") exec(Engine.Cmd.Tile(Commands.TILES.first { it.key == "dnd" }, true))
        else flash("রিংগার মোড বদলানো গেল না")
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

    // ---------------- AI কাজ ----------------

    fun startTask(task: String) {
        if (Providers.active(this).isEmpty()) {
            finishTask("এটা আমি নিজে বুঝতে পারিনি। জটিল কাজের জন্য আগে অ্যাপ খুলে একটি AI প্রোভাইডার ও key যোগ করুন।")
            return
        }
        current = null
        pendingAsk?.countDown()
        // অ্যাপের নাম কমান্ডে থাকলে AI-কে জিজ্ঞেস না করেই আগে খুলে দিই (একটি অনুরোধ বাঁচে)
        val apps = installedApps()
        val pre = (Commands.leadingApp(task, apps) ?: Engine.tokens(task).firstNotNullOfOrNull { Engine.resolveApp(it, apps, fuzzy = false) })
            ?.takeIf { !isBlocked(it.packageName) }
        val opened = if (pre != null && launch(pre.packageName)) pre.label else null
        val agent = Agent(this, task, opened)
        current = agent
        main.post {
            showBox("AI-কে কাজ দিচ্ছি…")
            setButtons(listOf(stopPair()))
        }
        Thread { agent.run() }.start()
    }

    private fun stopTask() {
        stopCounter++
        current = null
        pendingAsk?.countDown()
        tts?.stop()
        main.post { hideBadges() }
        finishTask("থামালাম।")
    }

    fun status(text: String) {
        main.post { showBox(text) }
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
            hideLater(2600)
        }
    }

    private fun hideLater(ms: Long) {
        main.post {
            hideRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable { if (current == null && pendingAsk == null && !previewing) box?.visibility = View.GONE }
            hideRunnable = r
            main.postDelayed(r, ms)
        }
    }

    fun speak(text: String) {
        main.post { if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "novika") }
    }

    // ---------------- ব্যবহারকারীকে জিজ্ঞেস ----------------

    /** হ্যাঁ/না বাটন বা মাইক দিয়ে উত্তর নেয়। কাজের থ্রেড থেকে ডাকতে হবে। */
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
                "🎤 বলুন" to { startVoice() },
                stopPair()
            ))
        }
        latch.await(120, TimeUnit.SECONDS)
        pendingAsk = null
        pendingAnswer = null
        main.post { setButtons(listOf(stopPair())) }
        return answer.get()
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
        val size = (60 * density).toInt()
        val m = resources.displayMetrics
        val v = TextView(this).apply {
            text = "🎤"
            textSize = 26f
            gravity = Gravity.CENTER
            alpha = 0.95f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT); setStroke((3 * density).toInt(), 0x88FFFFFF.toInt()) }
            elevation = 10f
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
                    else startVoice()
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
        main.post {
            statusView?.text = text
            box?.visibility = View.VISIBLE
        }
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
        val texts = list.map { fullLabel(it) }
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
        return Snapshot(pkg, sb.toString(), list, labels, texts)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "(পাসওয়ার্ড ঘর)"
        val raw = n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: n.hintText?.toString()?.takeIf { it.isNotBlank() }
            ?: ""
        return raw.replace("\n", " ").replace("\"", "'").trim().take(70)
    }

    /** মেলানোর জন্য পুরো লেখা (টেক্সট + বর্ণনা + হিন্ট), ২৫০ অক্ষর পর্যন্ত */
    private fun fullLabel(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return ""
        val parts = listOfNotNull(n.text?.toString(), n.contentDescription?.toString(), n.hintText?.toString())
            .filter { it.isNotBlank() }.distinct()
        return parts.joinToString(" ").replace("\n", " ").trim().take(250)
    }

    private fun walk(n: AccessibilityNodeInfo?, depth: Int, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null || out.size >= 200 || depth > 40 || !n.isVisibleToUser) return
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
