package com.novika.assistant

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** নোটিফিকেশন পড়ে শোনানো, কল আসার ঘোষণা ও WhatsApp/Messenger-এ সরাসরি উত্তর (অফলাইন)। */
class NotifService : NotificationListenerService() {

    data class Msg(val key: String, val pkg: String, val title: String, val text: String, val time: Long, val reply: Notification.Action?)

    companion object {
        @Volatile var instance: NotifService? = null
        private val recent = ArrayList<Msg>()
        private val spoken = ArrayList<String>()
        @Volatile var lastReplyable: Msg? = null
        private val CHAT_PKGS = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "com.facebook.orca", "com.facebook.mlite",
            "com.google.android.apps.messaging", "com.android.mms", "org.telegram.messenger", "com.instagram.android"
        )

        fun enabled(ctx: Context): Boolean {
            val s = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return s.contains(ctx.packageName)
        }

        fun settingsIntent(): Intent = Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        @Synchronized fun recentList(): List<Msg> = recent.toList()

        /** সর্বশেষ মেসেজের নোটিফিকেশন থেকেই উত্তর পাঠায়। ফল: কাকে পাঠাল, না পারলে null */
        fun reply(ctx: Context, text: String): String? {
            val m = lastReplyable ?: return null
            val a = m.reply ?: return null
            val ri = a.remoteInputs ?: return null
            return runCatching {
                val intent = Intent()
                val b = Bundle()
                for (r in ri) b.putCharSequence(r.resultKey, text)
                RemoteInput.addResultsToIntent(ri, intent, b)
                a.actionIntent.send(ctx, 0, intent)
                m.title
            }.getOrNull()
        }
    }

    override fun onListenerConnected() { instance = this; Diag.init(this); Diag.log("notif", "নোটিফিকেশন লিসেনার চালু") }
    override fun onListenerDisconnected() { if (instance === this) instance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (sbn.packageName == packageName) return
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val prefs = getSharedPreferences("novika", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("notifRead", false)) {
            // বন্ধ থাকলেও সাম্প্রতিক তালিকা রাখি, যাতে "নোটিফিকেশন পড়ো" ও "উত্তর দাও" কাজ করে
        }

        // কল আসছে
        if (n.category == Notification.CATEGORY_CALL) {
            if (prefs.getBoolean("notifRead", false) && title.isNotBlank() && markSpoken("call:" + sbn.key)) {
                say("কল আসছে: $title")
            }
            return
        }
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (text.isBlank() && title.isBlank()) return
        val isChat = sbn.packageName in CHAT_PKGS || n.category == Notification.CATEGORY_MESSAGE
        if (!isChat) return

        var reply: Notification.Action? = null
        n.actions?.forEach { a ->
            if (reply == null && a.remoteInputs?.isNotEmpty() == true) reply = a
        }
        val msg = Msg(sbn.key, sbn.packageName, title, text, System.currentTimeMillis(), reply)
        synchronized(NotifService::class.java) {
            recent.add(msg)
            while (recent.size > 20) recent.removeAt(0)
        }
        if (reply != null) lastReplyable = msg
        if (prefs.getBoolean("notifRead", false) && markSpoken(sbn.key + "|" + text.hashCode())) {
            say("$title লিখেছে: ${text.take(160)}")
        }
    }

    @Synchronized private fun markSpoken(id: String): Boolean {
        if (id in spoken) return false
        spoken.add(id)
        while (spoken.size > 40) spoken.removeAt(0)
        return true
    }

    private fun say(t: String) {
        Diag.log("notif", t)
        val svc = NovikaService.instance
        if (svc != null) svc.speak(t) else Speaker.speak(this, t, 1)
    }
}
