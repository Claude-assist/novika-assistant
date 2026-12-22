package com.novika.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandsTest {
    private val apps = listOf(
        Commands.App("WhatsApp", "com.whatsapp"),
        Commands.App("YouTube", "com.google.android.youtube"),
        Commands.App("Camera", "com.transsion.camera")
    )

    private fun open(said: String) = Commands.findApp(said, apps)?.packageName

    @Test fun banglaNames() {
        assertEquals("com.whatsapp", open("হোয়াটসঅ্যাপ খোলো"))
        assertEquals("com.google.android.youtube", open("হেই নোভিকা ইউটিউব ওপেন করো"))
        assertEquals("com.google.android.youtube", open("ইউটিউবটা খুলে দাও।"))
    }

    @Test fun englishNames() {
        assertEquals("com.whatsapp", open("WhatsApp খোলো"))
        assertEquals("com.transsion.camera", open("open camera"))
    }

    @Test fun missingApp() {
        assertNull(open("ফেসবুক খোলো"))
        assertNull(open("খোলো"))
    }

    @Test fun openWord() {
        assertTrue(Commands.isOpenCommand("ক্যামেরা চালু করো"))
        assertFalse(Commands.isOpenCommand("আজ কেমন আছো"))
    }

    @Test fun yesNo() {
        assertTrue(Commands.isYes("হ্যাঁ"))
        assertTrue(Commands.isYes("হ্যাঁ পাঠাও"))
        assertTrue(Commands.isYes("yes"))
        assertFalse(Commands.isYes("না"))
        assertFalse(Commands.isYes("না পাঠিও না"))
        assertFalse(Commands.isYes("কিছু একটা"))
    }

    @Test fun localCommands() {
        assertEquals(Commands.Local.SCROLL_UP, Commands.local("স্ক্রল আপ"))
        assertEquals(Commands.Local.SCROLL_UP, Commands.local("scroll up"))
        assertEquals(Commands.Local.SCROLL_DOWN, Commands.local("স্ক্রল ডাউন"))
        assertEquals(Commands.Local.SCROLL_DOWN, Commands.local("ফেসবুকে নিচে স্ক্রল করো"))
        assertEquals(Commands.Local.LOCK, Commands.local("ফোন লক করো"))
        assertEquals(Commands.Local.LOCK, Commands.local("স্ক্রিন অফ করো"))
        assertEquals(Commands.Local.VOL_UP, Commands.local("ভলিউম বাড়াও"))
        assertEquals(Commands.Local.VOL_UP, Commands.local("ভলিউম আপ"))
        assertEquals(Commands.Local.VOL_DOWN, Commands.local("ভলিউম কমাও"))
        assertEquals(Commands.Local.TORCH_ON, Commands.local("টর্চ জ্বালাও"))
        assertEquals(Commands.Local.TORCH_OFF, Commands.local("টর্চ নেভাও"))
        assertEquals(Commands.Local.BACK, Commands.local("পেছনে যাও"))
        assertEquals(Commands.Local.HOME, Commands.local("হোমে যাও"))
        assertEquals(Commands.Local.SCREENSHOT, Commands.local("স্ক্রিনশট নাও"))
    }

    @Test fun localDoesNotStealRealTasks() {
        assertNull(Commands.local("ইউটিউব খোলো"))
        assertNull(Commands.local("হোয়াটসঅ্যাপ খুলে রাহিমকে লেখো আমি আসছি"))
        assertNull(Commands.local("ফেসবুকে পোস্ট করো আজ আমি অনেক খুশি"))
    }

    @Test fun stopWord() {
        assertTrue(Commands.isStop("থামো"))
        assertFalse(Commands.isStop("ইউটিউব খোলো"))
    }

    @Test fun wakeWord() {
        assertEquals("স্ক্রল ডাউন", Commands.stripWake("নোভিকা স্ক্রল ডাউন"))
        assertEquals("স্ক্রল ডাউন", Commands.stripWake("হেই নোভিকা, স্ক্রল ডাউন"))
        assertEquals("", Commands.stripWake("নোভিকা"))
        assertNull(Commands.stripWake("স্ক্রল ডাউন"))
        assertNull(Commands.stripWake("আমি আজ বাজারে গিয়েছিলাম নোভিকা"))
    }

    @Test fun exactOpen() {
        assertEquals("com.google.android.youtube", Commands.openExact("ইউটিউব খোলো", apps)?.packageName)
        assertEquals("com.google.android.youtube", Commands.openExact("ইউটিউবটা খোলো", apps)?.packageName)
        assertNull(Commands.openExact("হোয়াটসঅ্যাপ খুলে রাহিমকে লেখো", apps))
    }

    @Test fun timer() {
        assertEquals(300, Commands.timerSeconds("৫ মিনিটের টাইমার"))
        assertEquals(600, Commands.timerSeconds("দশ মিনিটের টাইমার সেট করো"))
        assertEquals(3600, Commands.timerSeconds("১ ঘণ্টার টাইমার"))
        assertNull(Commands.timerSeconds("টাইমার"))
    }

    @Test fun clickTarget() {
        assertEquals("সেন্ড", Commands.clickTarget("সেন্ড চাপো"))
        assertEquals("ইউটিউব", Commands.clickTarget("ক্লিক করো ইউটিউব"))
        assertNull(Commands.clickTarget("ইউটিউব খোলো"))
    }

    @Test fun infoCommands() {
        assertEquals(Commands.Local.TIME, Commands.local("কয়টা বাজে"))
        assertEquals(Commands.Local.BATTERY, Commands.local("ব্যাটারি কত"))
        assertEquals(Commands.Local.WIFI, Commands.local("ওয়াইফাই"))
        assertEquals(Commands.Local.SCROLL_TOP, Commands.local("একদম টপে যাও"))
    }
}
