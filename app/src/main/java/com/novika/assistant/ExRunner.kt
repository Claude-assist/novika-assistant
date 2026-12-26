package com.novika.assistant

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.telecom.TelecomManager
import java.time.LocalDate
import java.util.Calendar
import kotlin.random.Random

/** Extras.parse-এর কমান্ডগুলো চালায় (কাজের থ্রেডে)। */
object ExRunner {
    private fun bn(n: Int) = Calendars.bn(n)
    private fun bnS(s: String) = s.map { if (it in '0'..'9') Calendars.BN_DIGITS[it - '0'] else it }.joinToString("")
    private fun money(d: Double) = bnS(if (d == Math.floor(d)) d.toLong().toString() else String.format("%.1f", d))

    private val SETTINGS = mapOf(
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "battery" to "android.settings.BATTERY_SAVER_SETTINGS",
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "date" to Settings.ACTION_DATE_SETTINGS,
        "defaultapps" to Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "nfc" to Settings.ACTION_NFC_SETTINGS,
        "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "language" to Settings.ACTION_LOCALE_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS,
        "privacy" to Settings.ACTION_PRIVACY_SETTINGS,
        "notifications" to "android.settings.NOTIFICATION_SETTINGS",
        "hotspot" to Settings.ACTION_WIRELESS_SETTINGS,
        "data" to Settings.ACTION_DATA_ROAMING_SETTINGS,
        "apps" to Settings.ACTION_APPLICATION_SETTINGS
    )
    private val SETTINGS_BN = mapOf(
        "wifi" to "ওয়াইফাই", "bluetooth" to "ব্লুটুথ", "battery" to "ব্যাটারি", "storage" to "স্টোরেজ", "display" to "ডিসপ্লে",
        "sound" to "সাউন্ড", "date" to "তারিখ ও সময়", "defaultapps" to "ডিফল্ট অ্যাপ", "developer" to "ডেভেলপার অপশন",
        "location" to "লোকেশন", "nfc" to "এনএফসি", "airplane" to "এয়ারপ্লেন মোড", "accessibility" to "অ্যাক্সেসিবিলিটি",
        "language" to "ভাষা", "security" to "সিকিউরিটি", "privacy" to "প্রাইভেসি", "notifications" to "নোটিফিকেশন",
        "hotspot" to "হটস্পট/নেটওয়ার্ক", "data" to "মোবাইল ডেটা", "apps" to "অ্যাপস"
    )

    private fun openSettings(s: NovikaService, key: String) {
        val acts = listOfNotNull(SETTINGS[key], Settings.ACTION_SETTINGS)
        for (a in acts) {
            val ok = runCatching { s.startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) { s.info("${SETTINGS_BN[key] ?: key} সেটিংস খুলছি"); return }
        }
        s.flash("সেটিংস খোলা গেল না")
    }

    private fun prayerText(a: String): String {
        val t = Calendars.prayer(LocalDate.now())
        fun hm(x: Double) = Calendars.clockText(x)
        return when (a) {
            "fajr" -> "ফজরের ওয়াক্ত শুরু ${hm(t.fajr)}"
            "sehri" -> "সেহরির শেষ সময় ${hm(t.fajr)}, ফজর শুরুর আগেই শেষ করুন"
            "sunrise" -> "সূর্যোদয় ${hm(t.sunrise)}"
            "dhuhr" -> "জোহরের ওয়াক্ত শুরু ${hm(t.dhuhr)}"
            "asr" -> "আসরের ওয়াক্ত শুরু ${hm(t.asr)}"
            "maghrib" -> "মাগরিবের ওয়াক্ত শুরু ${hm(t.maghrib)}"
            "iftar" -> "ইফতারের সময় ${hm(t.maghrib)}"
            "sunset" -> "সূর্যাস্ত ${hm(t.maghrib)}"
            "isha" -> "এশার ওয়াক্ত শুরু ${hm(t.isha)}"
            "next" -> {
                val c = Calendar.getInstance()
                val nowH = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0
                val next = listOf("ফজর" to t.fajr, "জোহর" to t.dhuhr, "আসর" to t.asr, "মাগরিব" to t.maghrib, "এশা" to t.isha).firstOrNull { it.second > nowH }
                if (next != null) "পরের নামাজ ${next.first}, ${hm(next.second)} (ঢাকার হিসাব)" else "আজকের সব নামাজ শেষ। কাল ফজর ${hm(t.fajr)}"
            }
            else -> Calendars.prayerList(t).joinToString("। ") { "${it.first} ${hm(it.second)}" } + "। (ঢাকার হিসাবে, স্থানীয় সময়সূচির সঙ্গে ১-২ মিনিট তফাত হতে পারে)"
        }
    }

    fun run(s: NovikaService, c: Engine.Cmd.Ex) {
        val now = System.currentTimeMillis()
        when (c.kind) {
            "settings" -> openSettings(s, c.a)
            "date" -> s.info(Calendars.fullDateText(LocalDate.now()))
            "prayer" -> s.info(prayerText(c.a))
            "storage" -> {
                val st = StatFs(Environment.getDataDirectory().path)
                val free = st.availableBytes / 1e9
                val total = st.totalBytes / 1e9
                s.info("স্টোরেজ খালি ${bnS(String.format("%.1f", free))} জিবি, মোট ${bnS(String.format("%.0f", total))} জিবি")
            }
            "charging" -> {
                val bm = s.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                s.info((if (bm.isCharging) "হ্যাঁ, চার্জ হচ্ছে" else "না, চার্জ হচ্ছে না") + "। ব্যাটারি ${bn(p)} শতাংশ")
            }
            "net" -> {
                val cm = s.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                val txt = when {
                    caps == null -> "ইন্টারনেট নেই"
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "নেটওয়ার্কে সংযুক্ত, কিন্তু ইন্টারনেট চলছে না"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "হ্যাঁ, ওয়াইফাইতে ইন্টারনেট আছে"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "হ্যাঁ, মোবাইল ডেটায় ইন্টারনেট আছে"
                    else -> "হ্যাঁ, ইন্টারনেট আছে"
                }
                s.info(txt)
            }
            "number" -> {
                var found: Contacts.C? = null
                for (f in Engine.forms(c.a)) { found = s.resolveNumber(f); if (found != null) break }
                if (found == null) s.flash("“${c.a}” নামে কন্টাক্ট বা ডাকনাম পাইনি")
                else s.info("${found.name}-এর নম্বর ${found.number.filter { it.isDigit() || it == '+' }.map { if (it in '0'..'9') Calendars.BN_DIGITS[it - '0'] else it }.joinToString(" ")}")
            }
            "coin" -> s.info(if (Random.nextBoolean()) "হেড" else "টেল")
            "dice" -> s.info("ছক্কার ঘুঁটি: ${bn(Random.nextInt(1, 7))}")
            "rand" -> {
                val lo = c.a.toIntOrNull() ?: 1
                val hi = c.n.toInt().coerceAtLeast(lo)
                s.info("র‍্যান্ডম সংখ্যা ${bn(Random.nextInt(lo, hi + 1))}")
            }

            // ---- নোট
            "note_add" -> { Stores.add(s, "notes", Stores.Item(c.a, now)); s.info("নোট করলাম: ${c.a}") }
            "note_read" -> readList(s, "notes", "নোট")
            "note_del" -> { val l = Stores.load(s, "notes"); if (l.isEmpty()) s.info("কোনো নোট নেই") else { l.removeAt(l.size - 1); Stores.save(s, "notes", l); s.info("শেষ নোট মুছলাম") } }
            "note_clear" -> clearList(s, "notes", "নোট")

            // ---- বাজার
            "shop_add" -> { Stores.add(s, "shop", Stores.Item(c.a, now)); s.info("বাজার তালিকায় যোগ করলাম: ${c.a}") }
            "shop_read" -> readList(s, "shop", "বাজার তালিকা")
            "shop_clear" -> clearList(s, "shop", "বাজার তালিকা")

            // ---- কাজের তালিকা
            "todo_add" -> { Stores.add(s, "todo", Stores.Item(c.a, now)); s.info("কাজের তালিকায় যোগ করলাম: ${c.a}") }
            "todo_read" -> readList(s, "todo", "কাজের তালিকা")
            "todo_clear" -> clearList(s, "todo", "কাজের তালিকা")
            "todo_done" -> {
                val l = Stores.load(s, "todo")
                val i = c.n.toInt() - 1
                if (i !in l.indices) s.info("${bn(c.n.toInt())} নম্বর কাজ নেই")
                else { l[i] = l[i].copy(done = true); Stores.save(s, "todo", l); s.info("হয়ে গেছে: ${l[i].text}") }
            }

            // ---- খরচ
            "exp_add" -> {
                Stores.add(s, "exp", Stores.Item(c.a, now, c.n))
                val today = Stores.sum(Stores.load(s, "exp"), Stores.startOfDay(now), now + 1)
                s.info("খরচ লিখলাম: ${c.a} ${money(c.n)} টাকা। আজ মোট ${money(today)} টাকা")
            }
            "exp_del" -> { val l = Stores.load(s, "exp"); if (l.isEmpty()) s.info("কোনো খরচ নেই") else { val x = l.removeAt(l.size - 1); Stores.save(s, "exp", l); s.info("শেষ খরচ মুছলাম: ${x.text} ${money(x.amt)} টাকা") } }
            "exp_total" -> {
                val l = Stores.load(s, "exp")
                val d0 = Stores.startOfDay(now)
                val (from, to, name) = when (c.a) {
                    "month" -> Triple(Stores.startOfMonth(now), now + 1, "এই মাসে")
                    "yesterday" -> Triple(Stores.startOfDay(now, -1), d0, "গতকাল")
                    "week" -> Triple(Stores.startOfDay(now, -6), now + 1, "এই সপ্তাহে")
                    else -> Triple(d0, now + 1, "আজ")
                }
                s.info("$name মোট খরচ ${money(Stores.sum(l, from, to))} টাকা")
            }

            // ---- কল কন্ট্রোল
            "answer", "endcall" -> {
                if (s.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
                    s.flash("অনুমতি দিন: নোভিকা অ্যাপ → সেটআপ → কল ধরা/কাটা")
                    return
                }
                val tm = s.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("MissingPermission")
                val ok = runCatching {
                    if (c.kind == "answer") { tm.acceptRingingCall(); true }
                    else if (Build.VERSION.SDK_INT >= 28) tm.endCall() else false
                }.getOrDefault(false)
                s.flash(if (ok) (if (c.kind == "answer") "কল ধরলাম" else "কল কাটলাম") else "এটা করা গেল না")
            }
            "speaker" -> {
                val am = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                @Suppress("DEPRECATION") run { am.isSpeakerphoneOn = c.a == "on" }
                s.flash(if (c.a == "on") "স্পিকার চালু" else "স্পিকার বন্ধ")
            }
            "mic" -> {
                val am = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.isMicrophoneMute = c.a == "mute"
                s.flash(if (c.a == "mute") "মাইক মিউট করলাম" else "মাইক চালু করলাম")
            }
            "volpct" -> {
                val am = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, (c.n.toInt() * max / 100).coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
                s.flash("ভলিউম ${bn(c.n.toInt())} শতাংশ")
            }

            // ---- মোড
            "mode" -> {
                val (name, phrases) = when (c.a) {
                    "sleep" -> "ঘুমের মোড" to listOf("ব্রাইটনেস 10", "ডিস্টার্ব চালু")
                    "study" -> "পড়ার মোড" to listOf("ব্রাইটনেস 40", "আই কেয়ার চালু")
                    "out" -> "বাইরের মোড" to listOf("নরমাল মোড", "ব্রাইটনেস 80")
                    else -> "সাধারণ মোড" to listOf("ব্রাইটনেস 60", "ডিস্টার্ব বন্ধ")
                }
                s.flash("$name চালু করছি…")
                for (p in phrases) { s.runPhrase(p); Thread.sleep(900) }
                s.info("$name চালু হয়েছে")
            }

            // ---- নোটিফিকেশন
            "notif_on", "notif_off" -> {
                val on = c.kind == "notif_on"
                s.getSharedPreferences("novika", Context.MODE_PRIVATE).edit().putBoolean("notifRead", on).apply()
                if (on && !NotifService.enabled(s)) {
                    runCatching { s.startActivity(NotifService.settingsIntent()) }
                    s.flash("নোটিফিকেশন অ্যাক্সেসে Novika চালু করুন, তারপর আবার বলুন")
                } else s.info(if (on) "এখন থেকে নতুন মেসেজ ও কল পড়ে শোনাব" else "নোটিফিকেশন পড়া বন্ধ করলাম")
            }
            "notif_read" -> {
                if (!NotifService.enabled(s)) {
                    runCatching { s.startActivity(NotifService.settingsIntent()) }
                    s.flash("নোটিফিকেশন অ্যাক্সেসে Novika চালু করুন")
                    return
                }
                val l = NotifService.recentList().takeLast(5)
                if (l.isEmpty()) s.info("কোনো নতুন মেসেজ নেই")
                else s.info(l.joinToString("। ") { "${it.title}: ${it.text.take(100)}" })
            }
            "reply" -> {
                if (!NotifService.enabled(s)) { s.flash("আগে নোটিফিকেশন অ্যাক্সেস চালু করুন (সেটআপ)"); return }
                val who = NotifService.reply(s, c.a)
                if (who == null) s.info("উত্তর দেওয়ার মতো সাম্প্রতিক মেসেজ পাইনি") else s.info("$who-কে উত্তর পাঠালাম: ${c.a}")
            }

            // ---- আপডেট
            "update" -> {
                val cur = Updater.current(s)
                val r = Updater.latest()
                when {
                    r == null -> s.flash("আপডেট দেখা গেল না (ইন্টারনেট দেখুন)")
                    r.build > cur -> {
                        s.info("নতুন ভার্সন build-${r.build} আছে (আপনারটা build-$cur)। ডাউনলোড খুলছি")
                        runCatching { s.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                    else -> s.info("আপনার ভার্সনই সর্বশেষ (build-$cur)")
                }
            }
            "version" -> s.info("এটা Novika build-${Updater.current(s)}")

            // ---- জরুরি
            "sos" -> sos(s)

            // ---- রিমাইন্ডার
            "remind" -> {
                val r = Extras.remind(c.a, now)
                if (r == null) { s.info("কখন মনে করাব বুঝতে পারিনি। যেমন বলুন: ৫ মিনিট পরে মনে করিয়ে দাও চুলা বন্ধ করতে"); return }
                Reminders.add(s, r.text, r.at, false)
                val mins = ((r.at - now) / 60000).toInt()
                val whenTxt = when {
                    mins < 1 -> "এক মিনিটের মধ্যে"
                    mins < 60 -> "${bn(mins)} মিনিট পরে"
                    else -> {
                        val cal = Calendar.getInstance().apply { timeInMillis = r.at }
                        val day = if (Stores.startOfDay(r.at) == Stores.startOfDay(now)) "আজ" else if (Stores.startOfDay(r.at) == Stores.startOfDay(now, 1)) "কাল" else "${bn(cal.get(Calendar.DAY_OF_MONTH))}/${bn(cal.get(Calendar.MONTH) + 1)}"
                        "$day " + Calendars.clockText(cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0)
                    }
                }
                s.info("ঠিক আছে, $whenTxt মনে করিয়ে দেব: ${r.text}")
            }

            // ---- স্ক্রিন ও সম্পাদনা
            "again" -> s.repeatLast()
            "grid_on" -> s.gridOn()
            "grid_off" -> s.gridOff()
            "grid_long" -> s.gridTap(c.n.toInt(), "long")
            "grid_double" -> s.gridTap(c.n.toInt(), "double")
            "swipe" -> s.swipeSide(c.a == "left")
            "zoom" -> s.zoom(c.a == "in")
            "cut" -> s.editCut()
            "delword" -> s.editDelWord()
            "clip_read" -> {
                val cm = s.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val t = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(s)?.toString() }.getOrNull()
                if (t.isNullOrBlank()) s.flash("ক্লিপবোর্ড খালি বা পড়া গেল না") else s.info(t.take(300))
            }
            else -> s.flash("এই কাজটা চিনি না: ${c.kind}")
        }
    }

    private fun readList(s: NovikaService, key: String, name: String) {
        val l = Stores.load(s, key)
        if (l.isEmpty()) { s.info("$name খালি"); return }
        val shown = if (key == "notes") l.takeLast(8) else l
        val offset = l.size - shown.size
        val txt = shown.withIndex().joinToString("। ") { (i, it) -> "${bn(i + 1 + offset)}. ${it.text}" + if (it.done) " (হয়েছে)" else "" }
        s.info("$name: $txt")
    }

    private fun clearList(s: NovikaService, key: String, name: String) {
        if (Stores.load(s, key).isEmpty()) { s.info("$name আগে থেকেই খালি"); return }
        if (!Commands.isYes(s.ask("পুরো $name মুছব? হ্যাঁ বা না বলুন"))) { s.flash("মুছিনি"); return }
        Stores.save(s, key, emptyList())
        s.info("$name মুছে দিলাম")
    }

    private fun sos(s: NovikaService) {
        val prefs = s.getSharedPreferences("novika", Context.MODE_PRIVATE)
        val nums = (prefs.getString("sos_numbers", "") ?: "").split(",", " ", "\n").map { it.trim() }.filter { it.length >= 6 }
        if (nums.isEmpty()) { s.flash("আগে নোভিকা অ্যাপ → সেটআপে জরুরি নম্বর দিন"); return }
        if (s.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) { s.flash("এসএমএস অনুমতি দিন (সেটআপ)"); return }
        if (!Commands.isYes(s.ask("জরুরি বার্তা ${nums.size} জনকে পাঠাব? হ্যাঁ বা না বলুন"))) { s.flash("পাঠাইনি"); return }
        var link = ""
        if (s.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            val lm = s.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { runCatching { @Suppress("MissingPermission") lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
            if (loc != null) link = " আমার অবস্থান: https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
        }
        val msg = "জরুরি! আমার সাহায্য দরকার।$link"
        var sent = 0
        val sms = if (Build.VERSION.SDK_INT >= 31) s.getSystemService(android.telephony.SmsManager::class.java) else @Suppress("DEPRECATION") android.telephony.SmsManager.getDefault()
        for (n in nums) {
            val ok = runCatching { sms.sendMultipartTextMessage(n, null, sms.divideMessage(msg), null, null) }.isSuccess
            if (ok) sent++
        }
        s.info(if (sent > 0) "জরুরি বার্তা ${bn(sent)} জনকে পাঠালাম" + (if (link.isEmpty()) " (অবস্থান পাইনি)" else "") else "বার্তা পাঠানো গেল না")
    }
}
