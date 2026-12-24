package com.novika.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract

/** কন্টাক্ট থেকে নাম মিলিয়ে নম্বর বের করে (বাংলা/ইংরেজি নাম, ধ্বনি মিলিয়ে)। */
object Contacts {
    data class C(val name: String, val number: String)

    fun allowed(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun find(ctx: Context, who: String): C? {
        if (!allowed(ctx)) return null
        val q = Engine.norm(who)
        if (q.isEmpty()) return null
        val qsk = Engine.skeleton(who)
        val qTokens = q.split(" ")
        var best: C? = null
        var bestScore = 0
        runCatching {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val num = c.getString(1) ?: continue
                    val n = Engine.norm(name)
                    val nTokens = n.split(" ")
                    val nsk = Engine.skeleton(name)
                    var s = 0
                    if (n == q) s = 100
                    else if (nTokens.containsAll(qTokens)) s = 88
                    else if (qsk.length >= 3 && nsk == qsk) s = 82
                    else if (qsk.length >= 3 && nTokens.any { Engine.skeleton(it) == qsk }) s = 74
                    else if (qsk.length >= 4 && nsk.length >= 4 && Engine.lev(nsk, qsk) <= 1) s = 68
                    else if (q.length >= 3 && n.startsWith(q)) s = 66
                    if (s > bestScore) { bestScore = s; best = C(name, num) }
                }
            }
        }
        return if (bestScore >= 66) best else null
    }

    /** বাংলাদেশের নম্বর → আন্তর্জাতিক ফরম্যাট (শুধু অঙ্ক) */
    fun intl(number: String): String {
        var d = number.filter { it.isDigit() }
        if (d.startsWith("00")) d = d.drop(2)
        if (d.startsWith("0") && d.length == 11) d = "88$d"
        return d
    }
}
