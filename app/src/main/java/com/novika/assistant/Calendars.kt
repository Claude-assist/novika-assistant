package com.novika.assistant

import java.time.LocalDate
import java.time.chrono.HijrahDate
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** বাংলা তারিখ, হিজরি তারিখ ও নামাজের সময় — পুরোটা ফোনেই হিসাব হয়, ইন্টারনেট লাগে না। */
object Calendars {
    val BN_DIGITS = "০১২৩৪৫৬৭৮৯"
    fun bn(n: Int): String = n.toString().map { if (it in '0'..'9') BN_DIGITS[it - '0'] else it }.joinToString("")

    val WEEKDAYS = listOf("রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার")
    val GREG_MONTHS = listOf("জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই", "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর")
    val BN_MONTHS = listOf("বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন", "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র")
    val HIJRI_MONTHS = listOf("মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল", "জমাদিউস সানি", "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ")

    data class Bd(val year: Int, val month: Int, val day: Int)

    /** বাংলাদেশের সংশোধিত বাংলা সন: ১৪ এপ্রিল = ১ বৈশাখ */
    fun banglaDate(d: LocalDate): Bd {
        val y = d.year
        val start = if (!d.isBefore(LocalDate.of(y, 4, 14))) LocalDate.of(y, 4, 14) else LocalDate.of(y - 1, 4, 14)
        var rem = (d.toEpochDay() - start.toEpochDay()).toInt()
        val bnYear = start.year - 593
        // ফাল্গুন ২৯ দিন, লিপ ইয়ারে ৩০ (ফাল্গুন পড়ে পরের গ্রেগরিয়ান বছরের ফেব্রুয়ারি-মার্চে)
        val leap = java.time.Year.isLeap((start.year + 1).toLong())
        val lens = intArrayOf(31, 31, 31, 31, 31, 31, 30, 30, 30, 30, if (leap) 30 else 29, 30)
        var m = 0
        while (m < 11 && rem >= lens[m]) { rem -= lens[m]; m++ }
        return Bd(bnYear, m, rem + 1)
    }

    fun banglaText(d: LocalDate): String {
        val b = banglaDate(d)
        return "${bn(b.day)} ${BN_MONTHS[b.month]} ${bn(b.year)} বঙ্গাব্দ"
    }

    /** সৌদি (উম্মুল কুরা) হিসাব; বাংলাদেশে চাঁদ দেখার ওপর এক দিন পরে হতে পারে */
    fun hijriText(d: LocalDate): String? = runCatching {
        val h = HijrahDate.from(d)
        val y = h.get(java.time.temporal.ChronoField.YEAR)
        val m = h.get(java.time.temporal.ChronoField.MONTH_OF_YEAR)
        val day = h.get(java.time.temporal.ChronoField.DAY_OF_MONTH)
        "${bn(day)} ${HIJRI_MONTHS[m - 1]} ${bn(y)} হিজরি"
    }.getOrNull()

    fun fullDateText(d: LocalDate): String {
        val wd = WEEKDAYS[d.dayOfWeek.value % 7]
        val s = StringBuilder("আজ $wd, ${bn(d.dayOfMonth)} ${GREG_MONTHS[d.monthValue - 1]} ${bn(d.year)}। বাংলা ${banglaText(d)}")
        hijriText(d)?.let { s.append("। হিজরি ≈ $it") }
        return s.toString()
    }

    // ------------------------------------------------------------------ নামাজের সময়

    class Times(val fajr: Double, val sunrise: Double, val dhuhr: Double, val asr: Double, val maghrib: Double, val isha: Double)

    private fun rad(d: Double) = Math.toRadians(d)
    private fun dsin(d: Double) = sin(rad(d))
    private fun dcos(d: Double) = cos(rad(d))
    private fun dtan(d: Double) = tan(rad(d))
    private fun darcsin(x: Double) = Math.toDegrees(asin(x))
    private fun darccos(x: Double) = Math.toDegrees(acos(x))
    private fun darccot(x: Double) = Math.toDegrees(atan(1.0 / x))
    private fun darctan2(y: Double, x: Double) = Math.toDegrees(atan2(y, x))
    private fun fixAngle(a: Double): Double { val r = a - 360.0 * floor(a / 360.0); return r }
    private fun fixHour(a: Double): Double { val r = a - 24.0 * floor(a / 24.0); return r }

    private fun julian(year0: Int, month0: Int, day: Int): Double {
        var year = year0
        var month = month0
        if (month <= 2) { year -= 1; month += 12 }
        val a = floor(year / 100.0)
        val b = 2 - a + floor(a / 4.0)
        return floor(365.25 * (year + 4716)) + floor(30.6001 * (month + 1)) + day + b - 1524.5
    }

    private class Sun(val decl: Double, val eqt: Double)

    private fun sunPosition(jd: Double): Sun {
        val d = jd - 2451545.0
        val g = fixAngle(357.529 + 0.98560028 * d)
        val q = fixAngle(280.459 + 0.98564736 * d)
        val l = fixAngle(q + 1.915 * dsin(g) + 0.020 * dsin(2 * g))
        val e = 23.439 - 0.00000036 * d
        val ra = darctan2(dcos(e) * dsin(l), dcos(l)) / 15.0
        val eqt = q / 15.0 - fixHour(ra)
        val decl = darcsin(dsin(e) * dsin(l))
        return Sun(decl, eqt)
    }

    /**
     * সময় ঘণ্টায় (স্থানীয় সময়, যেমন 5.25 = ৫:১৫)। ফজর/ইশা ১৮° (করাচি পদ্ধতি), আসর হানাফি (ছায়া ২ গুণ)।
     * ডিফল্ট ঢাকা।
     */
    fun prayer(date: LocalDate, lat: Double = 23.8103, lon: Double = 90.4125, tz: Double = 6.0,
               fajrAngle: Double = 18.0, ishaAngle: Double = 18.0, asrFactor: Double = 2.0): Times {
        val jd = julian(date.year, date.monthValue, date.dayOfMonth) - lon / (15.0 * 24.0)
        fun midDay(t: Double) = fixHour(12.0 - sunPosition(jd + t).eqt)
        fun angleTime(angle: Double, t: Double, ccw: Boolean = false): Double {
            val decl = sunPosition(jd + t).decl
            val noon = midDay(t)
            val x = (-dsin(angle) - dsin(decl) * dsin(lat)) / (dcos(decl) * dcos(lat))
            val h = darccos(x.coerceIn(-1.0, 1.0)) / 15.0
            return if (ccw) noon - h else noon + h
        }
        fun asrTime(t: Double): Double {
            val decl = sunPosition(jd + t).decl
            val angle = -darccot(asrFactor + dtan(abs(lat - decl)))
            return angleTime(angle, t)
        }
        var fajr = 5.0; var sunrise = 6.0; var dhuhr = 12.0; var asr = 13.0; var sunset = 18.0; var isha = 18.0
        repeat(2) {
            fajr = angleTime(fajrAngle, fajr / 24.0, ccw = true)
            sunrise = angleTime(0.833, sunrise / 24.0, ccw = true)
            dhuhr = midDay(dhuhr / 24.0)
            asr = asrTime(asr / 24.0)
            sunset = angleTime(0.833, sunset / 24.0)
            isha = angleTime(ishaAngle, isha / 24.0)
        }
        val shift = tz - lon / 15.0
        return Times(fajr + shift, sunrise + shift, dhuhr + shift + 1.0 / 60, asr + shift, sunset + shift + 1.0 / 60, isha + shift)
    }

    /** 5.25 → "ভোর ৫টা ১৫ মিনিট" */
    fun clockText(h: Double): String {
        var total = Math.round(fixHour(h) * 60).toInt()
        val hh = (total / 60) % 24
        val mm = total % 60
        val period = when (hh) { in 3..5 -> "ভোর"; in 6..11 -> "সকাল"; in 12..14 -> "দুপুর"; in 15..16 -> "বিকাল"; in 17..18 -> "সন্ধ্যা"; else -> "রাত" }
        val h12 = if (hh % 12 == 0) 12 else hh % 12
        return "$period ${bn(h12)}টা" + (if (mm > 0) " ${bn(mm)} মিনিট" else "")
    }

    /** "আসর" ইত্যাদি → ওয়াক্তের নাম ও সময় */
    fun prayerList(t: Times): List<Pair<String, Double>> = listOf(
        "ফজর" to t.fajr, "সূর্যোদয়" to t.sunrise, "জোহর" to t.dhuhr, "আসর" to t.asr, "মাগরিব" to t.maghrib, "এশা" to t.isha
    )
}
