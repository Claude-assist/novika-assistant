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
import android.media.Ringtone
import android.media.RingtoneManager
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
        @Volatile var banglaVoice = true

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
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var badgeView: FrameLayout? = null
    private var hideRunnable: Runnable? = null

    @Volatile private var numbered: List<AccessibilityNodeInfo> = emptyList()
    @Volatile private var numberedAt = 0L

    // নম্বর মোড (মাইক বারবার চালু থাকে)
    @Volatile private var numberMode = false
    @Volatile private var voiceOpen = false
    @Volatile private var emptyStreak = 0
    private var numSig = ""
    private var numRefresh: Runnable? = null

    // নিজস্ব টাইমার
    private var timerEnd = 0L
    private var timerLeft = 0L
    private var timerPaused = false
    private var timerRun: Runnable? = null
    private var ringtone: Ringtone? = null

    @Volatile var current: Agent? = null
    @Volatile private var stopCounter = 0
    @Volatile private var previewing = false
    @Volatile private var pendingAsk: CountDownLatch? = null
    @Volatile private var pendingAnswer: AtomicReference<String>? = null

    private fun prefs() = getSharedPreferences("novika", Context.MODE_PRIVATE)

    override fun onServiceConnected() {
        instance = this
        Diag.init(this)
        Diag.log("service", "সার্ভিস চালু")
        startReminderPoll()
        Quiet.tick(this)
        tts = TextToSpeech(this, this)
        main.post { buildOverlay(); refreshBubble() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && recSteps != null && !recRaw && !recPick) recordEvent(event)
        if (!numberMode || voiceOpen || event == null) return
        val t = event.eventType
        if (t != AccessibilityEvent.TYPE_VIEW_SCROLLED && t != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: ""
        if (pkg == packageName || pkg.contains("googlequicksearchbox") || pkg.contains("voicesearch") || pkg.contains("systemui")) return
        numRefresh?.let { main.removeCallbacks(it) }
        val r = Runnable { Thread { refreshNumbers() }.start() }
        numRefresh = r
        main.postDelayed(r, 700)
    }

    /** স্ক্রিন বদলালে (স্ক্রল ইত্যাদি) নম্বরগুলো নতুন করে বসায় */
    private fun refreshNumbers() {
        if (!numberMode || voiceOpen || gridMode) return
        val list = clickableNodes()
        val sig = list.joinToString("|") { val r = rectOf(it); "${r.left},${r.top}" }
        if (sig == numSig) return
        numSig = sig
        numbered = list
        numberedAt = System.currentTimeMillis()
        main.post { if (numberMode) showBadges(list) }
    }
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
        val e = tts ?: return
        banglaVoice = Speaker.banglaOk(e)
        if (!banglaVoice) e.setLanguage(Locale.getDefault())
        ttsReady = true
    }

    // ---------------- ভয়েস (মাইক বাটন চাপলে) ----------------

    /** ভাসমান মাইক বা অ্যাপের মাইক: Google-এর ভয়েস ডায়ালগ খুলে কথা নেয়। */
    fun startVoice() {
        tts?.stop()
        voiceOpen = true
        showBox(if (numberMode) "নম্বর মোড: নম্বর বলুন (যেমন ৫ বা ফাইভ) · বন্ধ করতে “ক্লোজ নাম্বার”" else "শুনছি… বলুন")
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

    @Volatile private var quietCancel = false
    @Volatile var lastPhrase = ""

    /** শোনার সময় আবার মাইক চাপলে: চুপচাপ বন্ধ (নম্বর/গ্রিড মোডও বন্ধ) */
    fun cancelVoice() {
        quietCancel = true
        numberMode = false
        VoiceActivity.cancelCurrent()
        main.post { hideBadges(); (bubble?.background as? GradientDrawable)?.setColor(ACCENT) }
        flash("মাইক বন্ধ করলাম")
    }

    fun voiceError(message: String) {
        voiceOpen = false
        numberMode = false
        main.post { (bubble?.background as? GradientDrawable)?.setColor(ACCENT) }
        flash(message)
    }

    /** ভয়েসের ফল (একাধিক সম্ভাব্য বাক্য) */
    fun voiceResult(alts: List<String>) {
        voiceOpen = false
        main.post { (bubble?.background as? GradientDrawable)?.setColor(ACCENT) }
        val list = alts.map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty() && quietCancel) { quietCancel = false; return }
        quietCancel = false
        if (list.isEmpty()) {
            if (numberMode) {
                emptyStreak++
                if (emptyStreak >= 3) {
                    numberMode = false
                    main.post { hideBadges() }
                    flash("কিছু শুনতে না পেয়ে নম্বর মোড বন্ধ করলাম")
                } else main.postDelayed({ if (numberMode) startVoice() }, 600)
            } else flash("শুনতে পাইনি। মাইক আবার চাপুন।")
            return
        }
        emptyStreak = 0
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
        Diag.log("শুনলাম", alts.joinToString(" | ").take(300))
        Thread {
            try {
                if (!numberMode) {
                    val mm = Macros.match(this, alts)
                    val qq = QA.matchScore(this, alts)
                    if (mm != null && (qq == null || mm.second >= qq.second)) {
                        runMacro(mm.first)
                        return@Thread
                    }
                    if (qq != null) {
                        main.post { showBox(qq.first.a); setButtons(emptyList()) }
                        speak(qq.first.a)
                        hideLater(5000)
                        return@Thread
                    }
                }
                val apps = installedApps()
                var cmd: Engine.Cmd? = null
                var said = alts[0]
                for (a in alts) {
                    val c = Engine.parse(a, apps, numberMode)
                    if (c != null) { cmd = c; said = a; break }
                }
                if (cmd != null) {
                    Diag.log("বুঝলাম", Engine.describe(cmd))
                    if (!(cmd is Engine.Cmd.Ex && cmd.kind == "again") && cmd != Engine.Cmd.Stop && cmd !is Engine.Cmd.ClickNumber) lastPhrase = said
                    if (cmd != Engine.Cmd.Stop) status("বুঝেছি: ${Engine.describe(cmd)}")
                    exec(cmd)
                    return@Thread
                }
                if (numberMode) { flash("বুঝিনি: “${alts[0]}” — নম্বর বলুন"); return@Thread }
                // স্ক্রিনের যেকোনো লেখা বললেই সেটাতে ক্লিক (AI ছাড়া)
                for (a in alts) {
                    if (Engine.tokens(a).size in 1..3 && clickLabel(a, 85, quiet = true)) return@Thread
                }
                startTask(alts[0])
            } catch (e: Exception) {
                Diag.log("ERROR", e.javaClass.simpleName + ": " + e.message + "\n" + e.stackTrace.take(5).joinToString("\n") { "   at $it" })
                flash("সমস্যা: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                // নম্বর মোডে মাইক নিজে থেকেই আবার চালু হয়
                if (numberMode) main.postDelayed({ if (numberMode && !voiceOpen) startVoice() }, 900)
                else hideLater(2500)
            }
        }.start()
    }

    private fun exec(c: Engine.Cmd) {
        when (c) {
            Engine.Cmd.Stop -> stopTask()
            is Engine.Cmd.Local -> if (perform(c.a)) hideLater(1500) else flash("এই ফোনে এটা করা গেল না")
            is Engine.Cmd.Tile -> runTile(c.tile, c.want)
            is Engine.Cmd.Timer -> startTimer(c.seconds)
            is Engine.Cmd.Next -> nextPrev(c.forward)
            is Engine.Cmd.TimerCtl -> timerControl(c.action)
            is Engine.Cmd.AppNav -> appNav(c.app, c.target)
            Engine.Cmd.ReadScreen -> readAloud()
            Engine.Cmd.TranslateScreen -> translateScreen()
            Engine.Cmd.TakePhoto -> takePhoto()
            is Engine.Cmd.Alarm -> setAlarm(c.hour, c.minute)
            is Engine.Cmd.OpenApp -> openApp(c.app)
            is Engine.Cmd.Click -> clickLabel(c.target, 60, quiet = false)
            is Engine.Cmd.ClickNumber -> clickNumber(c.n)
            is Engine.Cmd.Ex -> ExRunner.run(this, c)
            Engine.Cmd.ShowNumbers -> showNumbers()
            Engine.Cmd.HideNumbers -> { numberMode = false; main.post { hideBadges() }; flash("নম্বর মোড বন্ধ") }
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
            is Engine.Cmd.Call -> doCall(c)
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

    private fun setAlarm(h: Int, m: Int) {
        val ok = runCatching {
            startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (ok) info("অ্যালার্ম ${Commands.bn(h)}:${Commands.bn(m / 10)}${Commands.bn(m % 10)} এ সেট করলাম")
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

    /**
     * স্পষ্ট ভয়েস মেসেজ কমান্ড ("আকাশ কে বলো hi"): কোনো প্রশ্ন বা অপেক্ষা ছাড়াই সঙ্গে সঙ্গে পাঠায়।
     * শুধু সেটিংসে "পাঠানোর আগে জিজ্ঞেস করো" চালু থাকলে হ্যাঁ/না জিজ্ঞেস করে।
     */
    private fun confirmSend(what: String): Boolean {
        if (prefs().getBoolean("askBeforeSend", false)) return Commands.isYes(ask("$what — করব? হ্যাঁ বা না বলুন"))
        main.post { showBox(what) }
        return true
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
        var idx = bestNode(target, s, min)
        // বাংলায় না মিললে ইংরেজিতে অনুবাদ করে আবার মেলাই
        if (idx < 0 && Translate.hasBangla(target)) {
            val en = Translate.toEnglish(target)
            if (en != null) idx = bestNode(en, s, min)
        }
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
        numSig = list.joinToString("|") { val r = rectOf(it); "${r.left},${r.top}" }
        numberMode = true
        emptyStreak = 0
        main.post {
            showBadges(list)
            showBox("নম্বর মোড চালু — শুধু নম্বর বলুন (৫ / ফাইভ / পাঁচ)। বন্ধ করতে বলুন “ক্লোজ নাম্বার”")
            setButtons(listOf("✖ নম্বর বন্ধ" to { numberMode = false; hideBadges(); hideLater(300) }))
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
        if (!numberMode) main.postDelayed({ hideBadges() }, 30_000)
    }

    private fun hideBadges() {
        gridMode = false
        badgeView?.let {
            runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        }
        badgeView = null
    }

    private fun clickNumber(n: Int) {
        if (gridMode) { gridTap(n, "tap"); return }
        val fresh = numbered.isNotEmpty() && (numberMode || System.currentTimeMillis() - numberedAt < 60_000)
        val list = if (fresh) numbered else clickableNodes()
        val node = list.getOrNull(n - 1)
        if (node == null) { flash("${Commands.bn(n)} নম্বর পাইনি। আগে বলুন “নম্বর দেখাও”"); return }
        val label = (node.text ?: node.contentDescription ?: "").toString()
        if (!numberMode) main.post { hideBadges() }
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

    /** ফলাফল তালিকার নোড: সার্চ বার/টুলবার (স্ক্রিনের ওপরের অংশ) ও কোয়েরির লেখা বাদ */
    private fun resultLabels(s: Snapshot, query: String): List<String> {
        val h = resources.displayMetrics.heightPixels
        val q = Engine.norm(query)
        return s.texts.mapIndexed { i, t ->
            val n = s.node(i)
            when {
                n == null || n.isEditable -> ""
                rectOf(n).top < h * 0.17 -> ""
                Engine.norm(t) == q -> ""
                else -> t
            }
        }
    }

    private fun tapMatchingTitle(title: String): Boolean {
        val s = readScreen()
        val idx = Engine.Match.bestTitle(title, resultLabels(s, title))
        val node = if (idx >= 0) s.node(idx) else null
        return node != null && tap(node)
    }

    private fun tapFirstResult(query: String): Boolean {
        val s = readScreen()
        val labels = resultLabels(s, query)
        for (i in 0 until s.count) {
            val n = s.node(i) ?: continue
            if (!n.isClickable || labels[i].length < 25) continue
            return tap(n)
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
        else if (tapFirstResult(title)) flash("প্রথম ফলাফল চালালাম")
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

    fun resolveNumber(who: String): Contacts.C? {
        val digits = who.map { if (it in '০'..'৯') ('0' + (it - '০')) else it }.filter { it.isDigit() }.joinToString("")
        if (digits.length >= 7) return Contacts.C(who, digits)
        // আগে ডাকনাম (Cat → নির্দিষ্ট কন্টাক্ট), তারপর কন্টাক্টের নামে মেলানো
        Nicknames.find(this, who)?.let { return Contacts.C(it.name, it.number) }
        return Contacts.find(this, who)
    }

    private fun contactHelp(who: String) {
        if (!Contacts.allowed(this)) flash("কন্টাক্টে “$who” খুঁজতে অনুমতি লাগবে: নোভিকা অ্যাপ → সেটআপ → কন্টাক্ট অনুমতি")
        else flash("কন্টাক্টে “$who” পাইনি")
    }

    private fun chatPkg(app: String): String? {
        val installed = installedApps().map { it.packageName }
        val cands = if (app == "messenger") listOf("com.facebook.orca", "com.facebook.mlite") else listOf("com.whatsapp", "com.whatsapp.w4b")
        return cands.firstOrNull { it in installed }
    }

    private fun appName(app: String) = if (app == "messenger") "Messenger" else "WhatsApp"

    private fun doCall(c: Engine.Cmd.Call) {
        if (c.app != null) { chatCall(c); return }
        val r = resolveNumber(c.who)
        if (r == null) { contactHelp(c.who); return }
        if (!confirmSend("কল করছি: ${r.name} (${r.number})")) { flash("বাতিল করলাম"); return }
        val uri = Uri.parse("tel:" + Uri.encode(r.number))
        val action = if (has(android.Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val ok = runCatching { startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!ok) flash("কল করা গেল না")
    }

    /** WhatsApp/Messenger-এ অডিও বা ভিডিও কল — কোনো প্রশ্ন ছাড়াই */
    private fun chatCall(c: Engine.Cmd.Call) {
        val app = c.app ?: "whatsapp"
        val pkg = chatPkg(app)
        if (pkg == null) { flash("${appName(app)} ইনস্টল নেই"); return }
        val kind = if (c.video) "ভিডিও" else "অডিও"
        if (!confirmSend("${appName(app)} $kind কল: ${c.who}")) { flash("বাতিল করলাম"); return }
        Diag.log("chatCall", "${c.who} → $app $kind")
        if (openChat(app, pkg, c.who, null) == 0) { flash("“${c.who}” নামে চ্যাট খুঁজে পাইনি। ☰ → Nicknames-এ ডাকনাম দিন"); return }
        val syns = if (c.video) listOf("video call", "ভিডিও কল", "video chat") else listOf("voice call", "audio call", "ভয়েস কল", "অডিও কল", "phone call")
        var node: AccessibilityNodeInfo? = null
        for (k in 0 until 6) {
            node = findLabel(syns)
            if (node != null) break
            Thread.sleep(700)
        }
        if (node == null) {
            // কিছু ভার্সনে একটাই "Call" আইকন থাকে — চাপলে মেনু আসে, সেখান থেকে বাছি
            val single = findLabel(listOf("call", "কল"), exact = true)
            if (single != null && tap(single)) {
                Thread.sleep(1000)
                node = findLabel(syns) ?: findLabel(if (c.video) listOf("video", "ভিডিও") else listOf("voice", "audio", "ভয়েস", "অডিও"), exact = true)
            }
        }
        if (node == null) { flash("কল বাটন পাইনি (WhatsApp-এর আইকন বদলে থাকতে পারে)। ☰ → লগ দেখুন"); return }
        tap(node)
        // নিশ্চিতকরণ ডায়ালগ এলে "Call" চাপি
        for (k in 0 until 4) {
            Thread.sleep(800)
            val ok = findLabel(listOf("call", "start call", "voice call", "video call", "কল", "কল করুন"), exact = true)
            if (ok != null && !ok.isEditable) { tap(ok); break }
            if (readScreen().texts.any { Engine.norm(it).let { t -> t.contains("calling") || t.contains("ringing") || t.contains("কল করা হচ্ছে") } }) break
        }
        flash("${c.who}-কে $kind কল করছি")
    }

    private fun doMessage(m: Engine.Cmd.Message) {
        if (m.sms) {
            val c = resolveNumber(m.who)
            if (c == null) { contactHelp(m.who); return }
            if (!confirmSend("পাঠাচ্ছি → ${c.name}: “${m.text.take(80)}”")) { flash("বাতিল করলাম"); return }
            sendSms(c, m.text)
            return
        }
        val pkg = chatPkg(m.app)
        if (pkg == null) { flash("${appName(m.app)} ইনস্টল নেই"); return }
        if (!confirmSend("${appName(m.app)}-এ পাঠাচ্ছি → ${m.who}: “${m.text.take(80)}”")) { flash("বাতিল করলাম"); return }
        val r = openChat(m.app, pkg, m.who, m.text)
        if (r == 0) { flash("“${m.who}” নামে চ্যাট খুঁজে পাইনি"); return }
        if (r == 2) {
            val field = allNodes().filter { it.isEditable && !it.isPassword }.let { l ->
                l.firstOrNull { Regex("message|মেসেজ|type|লিখুন", RegexOption.IGNORE_CASE).containsMatchIn(fullLabel(it)) } ?: l.lastOrNull()
            }
            if (field == null) { flash("মেসেজ লেখার ঘর পাইনি"); return }
            tap(field)
            Thread.sleep(300)
            if (!typeText(field, m.text)) { flash("লেখা গেল না"); return }
            Thread.sleep(500)
        }
        flash(if (tapSendButton()) "${m.who}-কে পাঠালাম" else "সেন্ড বাটন পাইনি, নিজে চাপুন")
    }

    /**
     * চ্যাট খোলে। ফল: 0 = পারেনি, 1 = খুলেছে ও মেসেজ আগে থেকেই লেখা (wa.me), 2 = শুধু চ্যাট খুলেছে।
     * নাম কন্টাক্টে পেলে সরাসরি নম্বরে; না পেলে অ্যাপের সার্চে বাংলা + সম্ভাব্য English বানানে (আকাশ → Akash, Akas…) খোঁজে।
     */
    private fun openChat(app: String, pkg: String, who0: String, text: String?): Int {
        // ডাকনাম থাকলে অ্যাপের সার্চেও আসল কন্টাক্ট-নামে খুঁজি
        val who = Nicknames.find(this, who0)?.name ?: who0
        if (app == "whatsapp") {
            val c = resolveNumber(who0)
            if (c != null) {
                val q = if (text != null) "?text=" + Uri.encode(text) else ""
                val uri = Uri.parse("https://wa.me/${Contacts.intl(c.number)}$q")
                val ok = runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (ok) {
                    waitForPkg(pkg, 8000)
                    Thread.sleep(1800)
                    return if (text != null) 1 else 2
                }
            }
        }
        if (!launch(pkg)) return 0
        waitForPkg(pkg, 8000)
        Thread.sleep(1600)
        val variants = (listOf(who, who0) + Engine.latinVariants(who) + Engine.latinVariants(who0)).distinct().take(8)
        for (v in variants) {
            var field = findSearchField()
            if (field == null) {
                findSearchIcon()?.let { tap(it); Thread.sleep(900) }
                field = findSearchField()
            }
            if (field == null) return 0
            tap(field)
            Thread.sleep(250)
            typeText(field, v)
            Thread.sleep(1700)
            val s = readScreen()
            val h = resources.displayMetrics.heightPixels
            var bi = -1
            var bs = 0
            for (i in 0 until s.count) {
                val n = s.node(i) ?: continue
                if (n.isEditable || rectOf(n).top < h * 0.14) continue
                val l = s.texts[i]
                if (l.isBlank()) continue
                val sc = maxOf(Engine.Match.score(v, l), Engine.Match.score(who, l)) * 10 + (if (n.isClickable) 5 else 0)
                if (sc > bs) { bs = sc; bi = i }
            }
            if (bi >= 0 && bs >= 700) {
                tap(s.node(bi)!!)
                Thread.sleep(1600)
                return 2
            }
        }
        return 0
    }

    /** স্ক্রিনে লেখা মিলিয়ে নোড খোঁজে (exact = পুরো লেখা হুবহু) */
    private fun findLabel(syns: List<String>, exact: Boolean = false): AccessibilityNodeInfo? {
        val nodes = allNodes()
        for (syn in syns) {
            val ns = Engine.norm(syn)
            var fallback: AccessibilityNodeInfo? = null
            for (n in nodes) {
                if (n.isEditable) continue
                val l = Engine.norm(fullLabel(n))
                if (l.isEmpty()) continue
                val hit = if (exact) l == ns else (l == ns || l.startsWith("$ns ") || (l.contains(ns) && l.length <= ns.length + 28))
                if (!hit) continue
                if (n.isClickable || n.parent?.isClickable == true) return n
                if (fallback == null) fallback = n
            }
            if (fallback != null) return fallback
        }
        return null
    }

    // ---------------- অ্যাপের ভেতরের ট্যাব/সেকশন (ফেসবুক প্রোফাইল, রিলস, নোটিফিকেশন…) ----------------

    private val NAV_SYN = mapOf(
        "profile" to listOf("your profile", "see your profile", "profile", "আপনার প্রোফাইল", "প্রোফাইল"),
        "reels" to listOf("reels", "reel", "video", "রিলস", "ভিডিও"),
        "notifications" to listOf("notifications", "notification", "activity", "নোটিফিকেশন"),
        "menu" to listOf("menu", "মেনু"),
        "post" to listOf("what's on your mind", "create a post", "create post", "new post", "create", "আপনার মনে কী আছে", "কী ভাবছেন", "পোস্ট"),
        "home" to listOf("home", "হোম"),
        "friends" to listOf("friends", "ফ্রেন্ডস", "বন্ধু"),
        "marketplace" to listOf("marketplace", "মার্কেটপ্লেস"),
        "watch" to listOf("watch", "video", "ওয়াচ"),
        "shorts" to listOf("shorts", "শর্টস"),
        "subscriptions" to listOf("subscriptions", "সাবস্ক্রিপশন"),
        "library" to listOf("library", "লাইব্রেরি"),
        "chats" to listOf("chats", "চ্যাট"),
        "status" to listOf("updates", "status", "স্ট্যাটাস"),
        "calls" to listOf("calls", "কল"),
        "stories" to listOf("create story", "add to story", "stories", "story", "স্টোরি"),
        "inbox" to listOf("messages", "inbox", "direct", "ইনবক্স"),
        "shutter" to listOf("shutter", "take photo", "take picture", "capture", "ছবি তুলুন")
    )

    private fun appNav(app: Commands.App, target: String) {
        if (!openAndWait(app)) return
        val syns = NAV_SYN[target] ?: run { flash("এই সেকশন চিনি না"); return }
        var node: AccessibilityNodeInfo? = null
        for (k in 0 until 4) {
            node = findLabel(syns)
            if (node != null) break
            Thread.sleep(900)
        }
        if (node == null && target == "profile") {
            findLabel(NAV_SYN["menu"]!!)?.let {
                tap(it)
                Thread.sleep(1600)
                for (k in 0 until 3) {
                    node = findLabel(syns)
                    if (node != null) break
                    Thread.sleep(800)
                }
            }
        }
        val n = node
        if (n == null) { flash("${app.label}-এ “$target” পাইনি"); return }
        flash(if (tap(n)) "${app.label}: $target খুললাম" else "চাপা গেল না")
    }

    private fun nextPrev(forward: Boolean) {
        val syns = if (forward) listOf("next", "পরবর্তী", "পরের") else listOf("previous", "আগের", "পূর্ববর্তী")
        val n = findLabel(syns, exact = true)
        if (n != null && tap(n)) { flash(if (forward) "পরেরটা" else "আগেরটা"); return }
        // ফিড/রিলস/শর্টসে পরের কনটেন্টের জন্য ওপরে স্ক্রল
        perform(if (forward) Commands.Local.SCROLL_DOWN else Commands.Local.SCROLL_UP)
        hideLater(800)
    }

    private fun takePhoto() {
        val cam = Engine.resolveApp("camera", installedApps(), fuzzy = false)
        if (cam == null) { flash("ক্যামেরা অ্যাপ পাইনি"); return }
        if (!openAndWait(cam)) return
        var node: AccessibilityNodeInfo? = null
        for (k in 0 until 4) {
            node = findLabel(NAV_SYN["shutter"]!!)
            if (node != null) break
            Thread.sleep(700)
        }
        flash(if (node != null && tap(node)) "ছবি তুললাম" else "শাটার বাটন পাইনি, নিজে চাপুন")
    }

    /** স্ক্রিনের লেখা বাংলায় অনুবাদ করে পড়ে শোনায় (ইন্টারনেট লাগে) */
    private fun translateScreen() {
        val s = readScreen()
        val parts = s.texts.filter { it.isNotBlank() }.distinct().take(20)
        if (parts.isEmpty()) { flash("স্ক্রিনে পড়ার মতো কিছু পাইনি"); return }
        val joined = parts.joinToString("\n").take(1500)
        val out = if (joined.count { it in '\u0980'..'\u09FF' } > joined.length / 3) joined
        else Translate.toBangla(joined)
        if (out == null) { flash("অনুবাদ করা গেল না — ইন্টারনেট দেখুন"); return }
        val text = out.replace("\n", "। ").take(600)
        flash(text)
        speak(text)
    }

    private fun readAloud() {
        val s = readScreen()
        val parts = s.texts.filter { it.isNotBlank() }.distinct().take(15)
        if (parts.isEmpty()) { flash("স্ক্রিনে পড়ার মতো কিছু পাইনি"); return }
        val text = parts.joinToString("। ").take(400)
        flash(text)
        speak(text)
    }

    // ---------------- নিজস্ব টাইমার (থামাও / কন্টিনিউ / বন্ধ) ----------------

    private fun durText(ms: Long): String {
        val sec = ((ms + 999) / 1000).toInt()
        val m = sec / 60
        val r = sec % 60
        return (if (m > 0) "${Commands.bn(m)} মিনিট " else "") + (if (r > 0 || m == 0) "${Commands.bn(r)} সেকেন্ড" else "")
    }

    private fun clearTimerRun() {
        timerRun?.let { main.removeCallbacks(it) }
        timerRun = null
    }

    private fun scheduleTimer(ms: Long) {
        clearTimerRun()
        timerEnd = System.currentTimeMillis() + ms
        val r = Runnable { timerDone() }
        timerRun = r
        main.postDelayed(r, ms)
    }

    private fun startTimer(seconds: Int) {
        stopRing()
        timerPaused = false
        timerLeft = seconds * 1000L
        main.post { scheduleTimer(timerLeft) }
        info("টাইমার ${durText(timerLeft)}-এর জন্য চালু করলাম")
    }

    private fun timerActive() = timerRun != null || timerPaused

    private fun timerControl(action: String) {
        when (action) {
            "pause" -> {
                if (timerRun == null || timerPaused) { flash("চলমান টাইমার নেই"); return }
                timerLeft = maxOf(0L, timerEnd - System.currentTimeMillis())
                timerPaused = true
                main.post { clearTimerRun() }
                info("টাইমার থামালাম, ${durText(timerLeft)} বাকি")
            }
            "resume" -> {
                if (!timerPaused) { flash("থামানো টাইমার নেই"); return }
                timerPaused = false
                main.post { scheduleTimer(timerLeft) }
                info("টাইমার আবার চালু, ${durText(timerLeft)} বাকি")
            }
            "cancel" -> {
                if (!timerActive() && ringtone == null) { flash("কোনো টাইমার চালু নেই"); return }
                timerPaused = false
                stopRing()
                main.post { clearTimerRun() }
                info("টাইমার বন্ধ করলাম")
            }
            else -> {
                if (timerPaused) info("টাইমার থামানো, ${durText(timerLeft)} বাকি")
                else if (timerRun != null) info("${durText(maxOf(0L, timerEnd - System.currentTimeMillis()))} বাকি")
                else flash("কোনো টাইমার চালু নেই")
            }
        }
    }

    private fun timerDone() {
        timerRun = null
        timerPaused = false
        showBox("⏰ টাইমার শেষ!")
        setButtons(listOf("⏹ বন্ধ করুন" to { stopRing(); hideLater(300) }))
        speak("টাইমার শেষ")
        runCatching {
            val r = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            ringtone = r
            r.play()
            main.postDelayed({ stopRing() }, 40_000)
        }
    }

    private fun stopRing() {
        val r = ringtone ?: return
        ringtone = null
        runCatching { r.stop() }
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
        numberMode = false
        stopRing()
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
            hideLater(4000)
        }
    }

    fun flash(message: String) {
        Diag.log("msg", message)
        main.post {
            showBox(message)
            setButtons(emptyList())
            hideLater((1000 + message.length * 30L).coerceIn(1500L, 3500L))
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



    // ---------------- গ্রিড মোড, সোয়াইপ, জুম, এডিট, আবার-করো ----------------

    @Volatile private var gridMode = false
    private val GRID_COLS = 5
    private val GRID_ROWS = 8

    private fun gridRect(n: Int): Rect? {
        if (n < 1 || n > GRID_COLS * GRID_ROWS) return null
        val m = resources.displayMetrics
        val top = (m.heightPixels * 0.04f).toInt()
        val cw = m.widthPixels / GRID_COLS
        val ch = (m.heightPixels - top) / GRID_ROWS
        val r = (n - 1) / GRID_COLS
        val c = (n - 1) % GRID_COLS
        return Rect(c * cw, top + r * ch, (c + 1) * cw, top + (r + 1) * ch)
    }

    fun gridOn() {
        numberMode = true
        emptyStreak = 0
        main.post {
            showGridOverlay()
            gridMode = true
            showBox("গ্রিড মোড: ঘরের নম্বর বলুন (১–৪০)। “লং প্রেস ৫”, “ডাবল ট্যাপ ৫”। বন্ধ: “ক্লোজ গ্রিড”")
            setButtons(listOf("✖ গ্রিড বন্ধ" to { gridOff() }))
        }
    }

    fun gridOff() {
        numberMode = false
        main.post { hideBadges(); hideLater(300) }
        Diag.log("grid", "বন্ধ")
    }

    private fun showGridOverlay() {
        hideBadges()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val c = FrameLayout(this)
        for (n in 1..GRID_COLS * GRID_ROWS) {
            val r = gridRect(n) ?: continue
            val cell = TextView(this).apply {
                text = n.toString()
                textSize = 13f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(0x22000000); setStroke((1 * d).toInt().coerceAtLeast(1), 0x88FFFFFF.toInt()) }
                setShadowLayer(4f, 0f, 0f, Color.BLACK)
            }
            c.addView(cell, FrameLayout.LayoutParams(r.width(), r.height()).apply { leftMargin = r.left; topMargin = r.top })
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
    }

    fun gridTap(n: Int, mode: String) {
        val r = gridRect(n)
        if (r == null) { flash("${Commands.bn(n)} নম্বর ঘর নেই (১–৪০)"); return }
        val x = r.centerX().toFloat()
        val y = r.centerY().toFloat()
        when (mode) {
            "long" -> swipePath(x, y, x, y, 800)
            "double" -> { swipePath(x, y, x, y, 50); Thread.sleep(140); swipePath(x, y, x, y, 50) }
            else -> swipePath(x, y, x, y, 60)
        }
        Diag.log("grid", "ঘর $n ($mode) → ${x.toInt()},${y.toInt()}")
        flash(when (mode) { "long" -> "${Commands.bn(n)} নম্বরে লং প্রেস"; "double" -> "${Commands.bn(n)} নম্বরে ডাবল ট্যাপ"; else -> "${Commands.bn(n)} নম্বরে ট্যাপ" })
    }

    fun swipeSide(left: Boolean) {
        val m = resources.displayMetrics
        val y = m.heightPixels * 0.5f
        val ok = if (left) swipePath(m.widthPixels * 0.82f, y, m.widthPixels * 0.18f, y, 300)
        else swipePath(m.widthPixels * 0.18f, y, m.widthPixels * 0.82f, y, 300)
        flash(if (ok) (if (left) "বামে সোয়াইপ" else "ডানে সোয়াইপ") else "সোয়াইপ হলো না")
    }

    fun zoom(zin: Boolean) {
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2f
        val cy = m.heightPixels / 2f
        val near = 40 * m.density
        val far = 220 * m.density
        fun p(from: Float, to: Float) = Path().apply { moveTo(from, cy); lineTo(to, cy) }
        val a = if (zin) p(cx - near, cx - far) else p(cx - far, cx - near)
        val b = if (zin) p(cx + near, cx + far) else p(cx + far, cx + near)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(a, 0, 400))
            .addStroke(GestureDescription.StrokeDescription(b, 0, 400)).build()
        flash(if (dispatchGesture(g, null, null)) (if (zin) "জুম ইন" else "জুম আউট") else "জুম হলো না")
    }

    fun editCut() = editAction(AccessibilityNodeInfo.ACTION_CUT, "কাট করলাম")

    fun editDelWord() {
        val n = editTarget()
        if (n == null) { flash("লেখার ঘর পাইনি"); return }
        val t = n.text?.toString().orEmpty()
        if (t.isBlank()) { flash("মোছার মতো কিছু নেই"); return }
        val trimmed = t.trimEnd()
        val cut = trimmed.lastIndexOf(' ')
        val nt = if (cut < 0) "" else trimmed.substring(0, cut + 1)
        flash(if (typeText(n, nt)) "শেষ শব্দ মুছলাম" else "মুছতে পারলাম না")
    }

    /** একটা বাক্য ইঞ্জিনে বুঝিয়ে সঙ্গে সঙ্গে চালায় (মোড/আবার-করো-র জন্য); কাজের থ্রেড থেকে ডাকুন */
    fun runPhrase(p: String) {
        val c = Engine.parse(p, installedApps(), numberMode)
        if (c != null) { Diag.log("ফ্রেজ", "$p → ${Engine.describe(c)}"); exec(c) } else Diag.log("ফ্রেজ", "$p → বুঝিনি")
    }

    fun repeatLast() {
        val p = lastPhrase
        if (p.isBlank()) { flash("আগের কোনো কমান্ড নেই"); return }
        flash("আবার: $p")
        runPhrase(p)
    }


    // ---------------- চোখের আরাম / ডিম ওভারলে ----------------

    private var eyeView: FrameLayout? = null
    private var eyeKey = ""

    fun eyeCare(warm: Boolean, dimPct: Int) {
        val key = "$warm/$dimPct"
        main.post {
            if (key == eyeKey && (eyeView != null || (!warm && dimPct <= 0))) return@post
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            runCatching { eyeView?.let { wm.removeView(it) } }
            eyeView = null
            eyeKey = key
            if (!warm && dimPct <= 0) return@post
            val c = FrameLayout(this)
            if (warm) c.addView(View(this).apply { setBackgroundColor(0x40FF8A00) }, FrameLayout.LayoutParams(-1, -1))
            if (dimPct > 0) {
                val a = (dimPct.coerceAtMost(80) * 255 / 100)
                c.addView(View(this).apply { setBackgroundColor(a shl 24) }, FrameLayout.LayoutParams(-1, -1))
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
            runCatching { wm.addView(c, lp); eyeView = c }
        }
    }

    // ---------------- রিমাইন্ডার ব্যাকআপ-চেক (অ্যালার্ম না এলেও সার্ভিস চালু থাকলে বাজবে) ----------------

    private var reminderPoll: Runnable? = null

    private fun startReminderPoll() {
        if (reminderPoll != null) return
        val r = object : Runnable {
            override fun run() {
                runCatching { Quiet.tick(this@NovikaService) }
                runCatching {
                    val now = System.currentTimeMillis()
                    for (x in Reminders.load(this@NovikaService)) {
                        if (x.at <= now && x.at > now - 20 * 60_000L) {
                            Diag.log("reminder", "সার্ভিস ব্যাকআপ থেকে বাজালাম: ${x.text}")
                            ReminderReceiver.fire(this@NovikaService, x.id, x.text)
                        }
                    }
                }
                main.postDelayed(this, 15_000)
            }
        }
        reminderPoll = r
        main.postDelayed(r, 15_000)
    }

    // ---------------- রিমাইন্ডার ----------------

    @Volatile private var reminderStop = false

    /** সময় হলে ডাকা হয়: শব্দ + ভয়েসে ৩ বার পড়ে শোনায় (“ঠিক আছে” চাপলে থামে) */
    private var remindHandle: Speaker.Handle? = null

    fun remind(text: String) {
        reminderStop = false
        remindHandle?.stop()
        main.post {
            showBox("⏰ রিমাইন্ডার: $text")
            setButtons(listOf("✔ ঠিক আছে" to { reminderStop = true; remindHandle?.stop(); hideLater(300) }))
        }
        Thread {
            val fileMode = prefs().getString("rem_mode", "tts") == "file"
            if (!fileMode) {
                runCatching {
                    RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)).play()
                }
                Thread.sleep(1200)
            }
            if (!reminderStop) remindHandle = Speaker.speak(this, text, Speaker.repeatPref(this))
            hideLater(25000)
        }.start()
    }

    // ---------------- Macro চালানো ----------------

    fun runMacro(m: Macros.Macro) {
        val raw = m.steps.any { it.t == "gesture" }
        if (raw) overlaysTouchable(false)
        try { runMacroInner(m) } finally { if (raw) overlaysTouchable(true) }
    }

    private fun runMacroInner(m: Macros.Macro) {
        val mark = stopCounter
        val apps = installedApps()
        main.post { setButtons(listOf(stopPair())) }
        for ((i, st) in m.steps.withIndex()) {
            if (stopCounter != mark) { flash("থামালাম"); return }
            status("▶ ${m.name} (${i + 1}/${m.steps.size})\n${Macros.describe(st)}")
            val ok = runStep(st, apps, mark)
            if (stopCounter != mark) { flash("থামালাম"); return }
            if (!ok) { flash("“${m.name}” ${i + 1} নম্বর ধাপে আটকে গেল: ${Macros.describe(st)}"); return }
            if (st.t != "gesture") Thread.sleep(900)
        }
        finishTask("“${m.name}” শেষ")
    }

    private fun runStep(st: Macros.Step, apps: List<Commands.App>, mark: Int): Boolean {
        when (st.t) {
            "app" -> {
                if (isBlocked(st.a)) return false
                if (!launch(st.a)) return false
                waitForPkg(st.a, 7000)
                Thread.sleep(1500)
                return true
            }
            "chat" -> {
                val pkg = chatPkg(st.a) ?: return false
                return openChat(st.a, pkg, st.b, null) != 0
            }
            "click" -> return clickStep(st)
            "tap" -> return tapStep(st)
            "scroll" -> return perform(if (st.a == "up") Commands.Local.SCROLL_UP else Commands.Local.SCROLL_DOWN)
            "wait" -> {
                var w = 0
                while (w < st.n * 10 && stopCounter == mark) { Thread.sleep(100); w++ }
                return true
            }
            "type" -> { typeFocused(st.a); return true }
            "say" -> { speak(st.a); Thread.sleep(1500); return true }
            "back" -> return back()
            "home" -> return home()
            "enter" -> { pressEnterFocused(); return true }
            "search" -> return doSearch(st.a, null)
            "gesture" -> {
                val delay = (st.b.toLongOrNull() ?: 0L).coerceIn(0L, 15000L)
                var w = 0L
                while (w < delay && stopCounter == mark) { Thread.sleep(50); w += 50 }
                val m = resources.displayMetrics
                val sx = if (st.x > 0) m.widthPixels.toFloat() / st.x else 1f
                val sy = if (st.y > 0) m.heightPixels.toFloat() / st.y else 1f
                val pts = Macros.gesturePoints(st.a).map { Triple(it.first * sx, it.second * sy, it.third) }
                playGesture(pts, st.n.toLong())
                return true
            }
        }
        return false
    }

    private fun clickStep(st: Macros.Step): Boolean {
        if (st.a.isNotBlank()) {
            var translated = false
            for (k in 0 until 4) {
                val s = readScreen()
                var idx = bestNode(st.a, s, 60)
                if (idx < 0 && !translated && Translate.hasBangla(st.a)) {
                    translated = true
                    Translate.toEnglish(st.a)?.let { idx = bestNode(it, s, 60) }
                }
                val node = if (idx >= 0) s.node(idx) else null
                if (node != null) {
                    val label = s.texts[idx].ifBlank { s.label(idx) }
                    if (!allowAction(label)) return false
                    return tap(node)
                }
                Thread.sleep(900)
            }
        }
        if (st.a.isBlank() && st.x > 0 && st.y > 0) return swipePath(st.x.toFloat(), st.y.toFloat(), st.x.toFloat(), st.y.toFloat(), 60)
        return false   // নাম থাকলে কিন্তু পাওয়া না গেলে ভুল জায়গায় ট্যাপ না করে থেমে যায়
    }

    /** “+” দিয়ে বানানো এলিমেন্ট-ট্যাপ: আইডি/নাম দিয়ে খুঁজে চাপে; না পেলে থেমে যায় */
    private fun tapStep(st: Macros.Step): Boolean {
        val pkg = st.b.substringBefore("|")
        val id = st.b.substringAfter("|", "")
        if (pkg.isNotBlank() && !waitForPkg(pkg, 6000)) return false
        for (k in 0 until 5) {
            val nodes = allNodes()
            var cand = if (id.isNotBlank()) nodes.filter { it.viewIdResourceName == id } else emptyList()
            var node: AccessibilityNodeInfo? =
                if (cand.size > 1 && st.a.isNotBlank()) cand.maxByOrNull { Engine.Match.score(st.a, fullLabel(it)) } else cand.firstOrNull()
            if (node == null && st.a.isNotBlank()) {
                var bs = 0
                for (n in nodes) {
                    val sc = Engine.Match.score(st.a, fullLabel(n))
                    if (sc > bs) { bs = sc; node = n }
                }
                if (bs < 70) node = null
            }
            if (node != null) {
                val label = fullLabel(node)
                if (!allowAction(label)) return false
                if (node.isEditable) {
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    return node.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tap(node)
                }
                return tap(node)
            }
            if (id.isBlank() && st.a.isBlank() && st.x > 0) return swipePath(st.x.toFloat(), st.y.toFloat(), st.x.toFloat(), st.y.toFloat(), 60)
            Thread.sleep(900)
        }
        return false
    }

    // ---------------- স্ক্রিন থেকে রেকর্ড (Macro বানানো) ----------------

    private var recSteps: ArrayList<Macros.Step>? = null
    private var recLastPkg = ""
    private var recLastScrollAt = 0L
    private var recPrevY = 0
    private var recPill: LinearLayout? = null
    private var recCount: TextView? = null

    @Volatile private var recRaw = false
    @Volatile private var recPick = false
    private var pickMenu: LinearLayout? = null
    private var pickCapture: View? = null
    private var rawView: RawView? = null
    private var rawLp: WindowManager.LayoutParams? = null
    private var lastRecEnd = 0L
    private var boxLp: WindowManager.LayoutParams? = null

    fun startRecording(raw: Boolean = false) {
        recRaw = raw
        lastRecEnd = android.os.SystemClock.uptimeMillis()
        if (raw) main.post { showRawOverlay() }
        recSteps = ArrayList()
        recLastPkg = ""
        recLastScrollAt = 0L
        main.post { showRecPill() }
    }

    private fun addRec(st: Macros.Step) {
        lastRecEnd = android.os.SystemClock.uptimeMillis()
        recSteps?.add(st)
        main.post { recCount?.text = "● REC ${recSteps?.size ?: 0}" }
    }

    private fun showRecPill() {
        hideRecPill()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            background = GradientDrawable().apply { setColor(0xF0141830.toInt()); cornerRadius = 30 * d }
        }
        val cnt = TextView(this).apply { text = "● REC 0"; setTextColor(RECORDING); textSize = 14f; typeface = Typeface.DEFAULT_BOLD }
        pill.addView(cnt)
        fun btn(t: String, a: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 15f
            setPadding((12 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setOnClickListener { a() }
        }
        if (recPick) {
            pill.addView(btn("＋ যোগ") { showPickMenu() })
        } else {
            pill.addView(btn("⬅") { addRec(Macros.Step("back")); back() })
            pill.addView(btn("🏠") { addRec(Macros.Step("home")); home() })
            pill.addView(btn("⏳") { addRec(Macros.Step("wait", n = 2)); flash("২ সেকেন্ড অপেক্ষা যোগ হলো") })
        }
        pill.addView(btn("💾 Save") { stopRecording(true) })
        pill.addView(btn("✖") { stopRecording(false) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (40 * d).toInt() }
        wm.addView(pill, lp)
        recPill = pill
        recCount = cnt
    }

    private fun hideRecPill() {
        recPill?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        recPill = null
    }

    private fun stopRecording(save: Boolean) {
        val steps = recSteps ?: return
        recSteps = null
        recRaw = false
        recPick = false
        hideRecPill()
        hideRawOverlay()
        main.post { hidePickMenu(); hidePickCapture() }
        if (save) {
            prefs().edit().putString("macro_recorded", Macros.stepsToJson(steps)).putString("pending_page", "medit").apply()
            runCatching {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            flash("${steps.size}টি ধাপ রেকর্ড হলো")
        } else flash("রেকর্ড বাতিল")
    }

    /** “+” পদ্ধতি: আপনি স্বাভাবিকভাবে অ্যাপ চালান; যে ধাপ সেভ করতে চান সেটার আগে ＋ চাপেন */
    fun startPick() {
        recPick = true
        recRaw = false
        recSteps = arrayListOf(Macros.Step("home"))
        recLastPkg = ""
        main.post {
            showRecPill()
            recCount?.text = "● ধাপ 1"
        }
        home()
        flash("হোমে এলাম। অ্যাপ খুঁজে ＋ চাপুন → “এলিমেন্ট ট্যাপ” → অ্যাপে ট্যাপ করুন")
    }

    private fun hidePickMenu() {
        pickMenu?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        pickMenu = null
    }

    private fun hidePickCapture() {
        pickCapture?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        pickCapture = null
    }

    private fun showPickMenu() {
        hidePickMenu()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply { setColor(0xF2141830.toInt()); cornerRadius = 16 * d }
        }
        fun item(t: String, a: () -> Unit) {
            col.addView(TextView(this).apply {
                text = t; textSize = 15f; setTextColor(Color.WHITE)
                setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
                setOnClickListener { hidePickMenu(); a() }
            })
        }
        item("👆 এলিমেন্ট ট্যাপ — এরপর যেটায় ট্যাপ করবেন সেটা সেভ হবে") { armPick() }
        item("⬇ স্ক্রল নিচে") { addRec(Macros.Step("scroll", a = "down")); Thread { perform(Commands.Local.SCROLL_DOWN) }.start() }
        item("⬆ স্ক্রল ওপরে") { addRec(Macros.Step("scroll", a = "up")); Thread { perform(Commands.Local.SCROLL_UP) }.start() }
        item("⌨ ফিল্ডে এখন যা লেখা আছে সেটা সেভ") {
            Thread {
                val t = editTarget()?.text?.toString() ?: ""
                if (t.isBlank()) flash("আগে ফিল্ডে লিখুন, তারপর এটা চাপুন")
                else { addRec(Macros.Step("type", a = t)); flash("লেখা সেভ হলো: $t") }
            }.start()
        }
        item("↵ এন্টার/সার্চ চাপা") { addRec(Macros.Step("enter")); Thread { pressEnterFocused() }.start() }
        item("⏳ ২ সেকেন্ড অপেক্ষা") { addRec(Macros.Step("wait", n = 2)) }
        item("⬅ পেছনে") { addRec(Macros.Step("back")); back() }
        item("🏠 হোম") { addRec(Macros.Step("home")); home() }
        item("✖ বন্ধ করুন") {}
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (100 * d).toInt() }
        wm.addView(col, lp)
        pickMenu = col
    }

    /** পরের একটি ট্যাপ আটকে ধরে (অ্যাপে যায় না), ওই জায়গার এলিমেন্ট চিনে সেভ করে ও চালিয়ে দেয় */
    private fun armPick() {
        hidePickCapture()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val fl = FrameLayout(this)
        fl.setBackgroundColor(0x33000000)
        fl.addView(TextView(this).apply {
            text = "যে বাটন/আইকন সেভ করতে চান সেটিতে ট্যাপ করুন"
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply { setColor(0xCC141830.toInt()); cornerRadius = 14 * d }
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        var dx = 0f; var dy = 0f
        fl.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY }
                MotionEvent.ACTION_UP -> {
                    hidePickCapture()
                    val x = dx.toInt(); val y = dy.toInt()
                    Thread { handlePick(x, y) }.start()
                }
            }
            true
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        wm.addView(fl, lp)
        pickCapture = fl
    }

    private fun handlePick(x: Int, y: Int) {
        Thread.sleep(250)
        val hits = allNodes().filter { rectOf(it).contains(x, y) }
        val best = hits.minByOrNull { val r = rectOf(it); r.width().toLong() * r.height() }
        if (best == null) { flash("ওখানে কোনো এলিমেন্ট পাইনি। আবার ＋ চেপে চেষ্টা করুন"); return }
        var target: AccessibilityNodeInfo? = best
        var depth = 0
        while (target != null && !(target.isClickable || target.isEditable || target.isCheckable) && depth < 6) { target = target.parent; depth++ }
        val t = target ?: best
        var label = fullLabel(t).take(80)
        if (label.isBlank()) label = fullLabel(best).take(80)
        if (label.isBlank()) for (i in 0 until minOf(t.childCount, 6)) {
            label = t.getChild(i)?.let { fullLabel(it).take(80) } ?: ""
            if (label.isNotBlank()) break
        }
        val id = t.viewIdResourceName ?: best.viewIdResourceName ?: ""
        val pkg = (t.packageName ?: "").toString()
        if (isBlocked(pkg)) { flash("নিরাপত্তার জন্য এই অ্যাপ সেভ করা যায় না"); return }
        if (pkg == launcherPkg() && label.isNotBlank()) {
            val apps = installedApps()
            val app = apps.firstOrNull { Engine.norm(it.label) == Engine.norm(label) } ?: Engine.resolveApp(label, apps, fuzzy = false)
            if (app != null) {
                addRec(Macros.Step("app", a = app.packageName, b = app.label))
                flash("সেভ: অ্যাপ খোলো — ${app.label}")
                launch(app.packageName)
                return
            }
        }
        val r = rectOf(t)
        addRec(Macros.Step("tap", a = label, b = "$pkg|$id", x = r.centerX(), y = r.centerY()))
        flash("সেভ: ${label.ifBlank { "(নামহীন এলিমেন্ট)" }}")
        if (t.isEditable) {
            t.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) tap(t)
        } else tap(t)
    }

    private fun showRawOverlay() {
        hideRawOverlay()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val v = RawView(this)
        v.setBackgroundColor(0x14FFFFFF)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        v.onGesture = { pts, dur -> onRawGesture(pts, dur) }
        wm.addView(v, lp)
        rawView = v
        rawLp = lp
    }

    private fun hideRawOverlay() {
        rawView?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        rawView = null
    }

    private fun setRawTouchable(t: Boolean) {
        val v = rawView ?: return
        val lp = rawLp ?: return
        lp.flags = if (t) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp) }
    }

    /** আঙুল ছাড়ার পর: ধরা পথটি রেকর্ডে রাখে এবং হুবহু অ্যাপে চালিয়ে দেয় */
    private fun onRawGesture(pts: List<Triple<Float, Float, Long>>, dur: Long) {
        if (pts.isEmpty()) return
        val m = resources.displayMetrics
        var use = pts
        if (use.size > 60) {
            val out = ArrayList<Triple<Float, Float, Long>>()
            val step = (use.size - 1).toDouble() / 59
            for (i in 0 until 60) out.add(use[Math.round(i * step).toInt()])
            use = out
        }
        val startUp = android.os.SystemClock.uptimeMillis() - dur
        val delay = (startUp - lastRecEnd).coerceIn(0L, 15000L)
        addRec(Macros.Step("gesture", a = Macros.encodePoints(use), b = delay.toString(), n = dur.toInt(), x = m.widthPixels, y = m.heightPixels))
        setRawTouchable(false)
        Thread {
            playGesture(use, dur)
            main.post {
                setRawTouchable(true)
                lastRecEnd = android.os.SystemClock.uptimeMillis()
            }
        }.start()
    }

    /** পথ ধরে আঙুল টেনে দেয় এবং শেষ হওয়া পর্যন্ত অপেক্ষা করে */
    private fun playGesture(pts: List<Triple<Float, Float, Long>>, dur: Long): Boolean {
        if (pts.isEmpty()) return false
        val path = Path()
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.first, p.second) else path.lineTo(p.first, p.second) }
        if (pts.size == 1) path.lineTo(pts[0].first, pts[0].second)
        val d = dur.coerceIn(30L, 20000L)
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, d)).build()
        val latch = CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val sent = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { ok.set(true); latch.countDown() }
            override fun onCancelled(gestureDescription: GestureDescription?) { latch.countDown() }
        }, null)
        if (!sent) return false
        latch.await(d + 2500, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    private fun overlaysTouchable(t: Boolean) {
        main.post {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            for ((v, lp) in listOf<Pair<View?, WindowManager.LayoutParams?>>(box to boxLp, bubble to bubbleLp)) {
                if (v == null || lp == null) continue
                lp.flags = if (t) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                runCatching { wm.updateViewLayout(v, lp) }
            }
        }
    }

    private fun launcherPkg(): String =
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName ?: ""

    private fun recordEvent(e: AccessibilityEvent) {
        val steps = recSteps ?: return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == packageName || pkg.contains("systemui") || pkg.contains("inputmethod") || pkg.contains("keyboard") || isBlocked(pkg)) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != recLastPkg && pkg != launcherPkg()) {
                    recLastPkg = pkg
                    val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                    addRec(Macros.Step("app", a = pkg, b = label))
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val src = e.source
                var label = ""
                var x = 0
                var y = 0
                if (src != null) {
                    if (src.isPassword) return
                    label = if (src.isEditable) "" else fullLabel(src).take(60)
                    if (label.isBlank() && !src.isEditable) {
                        for (i in 0 until minOf(src.childCount, 6)) {
                            val c = src.getChild(i) ?: continue
                            label = fullLabel(c).take(60)
                            if (label.isNotBlank()) break
                        }
                    }
                    val r = rectOf(src)
                    x = r.centerX(); y = r.centerY()
                } else label = e.text?.joinToString(" ")?.take(60) ?: ""
                addRec(Macros.Step("click", a = label, b = pkg, x = x, y = y))
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                var dy = if (Build.VERSION.SDK_INT >= 28) e.scrollDeltaY else 0
                if (dy == 0) dy = e.scrollY - recPrevY
                recPrevY = e.scrollY
                val now = System.currentTimeMillis()
                if (dy != 0) {
                    val dir = if (dy > 0) "down" else "up"
                    val last = steps.lastOrNull()
                    if (!(last != null && last.t == "scroll" && last.a == dir && now - recLastScrollAt < 900)) {
                        addRec(Macros.Step("scroll", a = dir))
                    }
                }
                recLastScrollAt = now
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (e.isPassword) return
                val text = e.text?.joinToString("") ?: ""
                if (text.isBlank()) return
                val last = steps.lastOrNull()
                if (last != null && last.t == "type") steps[steps.size - 1] = Macros.Step("type", a = text)
                else addRec(Macros.Step("type", a = text))
            }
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
        boxLp = lp
        box = b
        statusView = s
        buttonRow = row

        buildBubble(wm, density)
    }

    private fun buildBubble(wm: WindowManager, density: Float) {
        var size = (prefs().getInt("bsize", 44) * density).toInt()
        val m = resources.displayMetrics
        val v = TextView(this).apply {
            text = "🎤"
            textSize = prefs().getInt("bsize", 44) * 0.42f
            gravity = Gravity.CENTER
            alpha = prefs().getInt("balpha", 90) / 100f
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
                    else if (voiceOpen) cancelVoice()   // শোনার সময় আবার চাপলে মাইক বন্ধ
                    else startVoice()
                    true
                }
                else -> false
            }
        }
        v.visibility = View.GONE
        wm.addView(v, lp)
        bubble = v
        bubbleLp = lp
    }

    /** সেটিংসে চালু/বন্ধ বদলালে ডাকা হয় */
    fun refreshBubble() {
        main.post {
            val b = bubble ?: return@post
            b.visibility = if (prefs().getBoolean("bubble", true)) View.VISIBLE else View.GONE
            b.alpha = prefs().getInt("balpha", 90) / 100f
            val dp = prefs().getInt("bsize", 44)
            b.textSize = dp * 0.42f
            bubbleLp?.let {
                it.width = (dp * resources.displayMetrics.density).toInt()
                it.height = it.width
                runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(b, it) }
            }
        }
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

    fun info(text: String) {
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
