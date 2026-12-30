package com.novika.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private val apps = listOf(
        Commands.App("Facebook", "com.facebook.katana"),
        Commands.App("WhatsApp", "com.whatsapp"),
        Commands.App("YouTube", "com.google.android.youtube"),
        Commands.App("Camera", "com.transsion.camera"),
        Commands.App("Gallery", "com.transsion.gallery"),
        Commands.App("Pathao", "com.pathao.user"),
        Commands.App("Daraz", "com.daraz.android"),
        Commands.App("Calculator", "com.transsion.calculator"),
        Commands.App("Settings", "com.android.settings"),
        Commands.App("Messenger", "com.facebook.orca")
    )

    private fun p(s: String) = Engine.parse(s, apps)
    private fun open(s: String) = (p(s) as? Engine.Cmd.OpenApp)?.app?.packageName

    @Test fun skeletonMatchesAcrossScripts() {
        assertEquals(Engine.skeleton("Facebook"), Engine.skeleton("ফেসবুক"))
        assertEquals(Engine.skeleton("Pathao"), Engine.skeleton("পাঠাও"))
        assertEquals(Engine.skeleton("Daraz"), Engine.skeleton("দারাজ"))
        assertEquals(Engine.skeleton("YouTube"), Engine.skeleton("ইউটিউব"))
        assertEquals(Engine.skeleton("WhatsApp"), Engine.skeleton("হোয়াটসঅ্যাপ"))
        assertEquals(Engine.skeleton("Send"), Engine.skeleton("সেন্ড"))
    }

    @Test fun openAppBothOrders() {
        assertEquals("com.facebook.katana", open("ফেসবুক ওপেন করো"))
        assertEquals("com.facebook.katana", open("open facebook"))
        assertEquals("com.facebook.katana", open("ওপেন ফেসবুক"))
        assertEquals("com.facebook.katana", open("ফেইসবুক খোলো"))
        assertEquals("com.transsion.camera", open("ক্যামেরা খোলো"))
        assertEquals("com.transsion.gallery", open("গ্যালারি ওপেন"))
        assertEquals("com.pathao.user", open("পাঠাও খোলো"))
        assertEquals("com.daraz.android", open("দারাজ ওপেন করো"))
        assertEquals("com.transsion.calculator", open("ক্যালকুলেটর খোলো"))
        assertEquals("com.google.android.youtube", open("ইউটিউব"))
    }

    @Test fun searchAndPlay() {
        val s = p("ইউটিউবে আরিজিত সিং সার্চ করো") as Engine.Cmd.Search
        assertEquals("আরিজিত সিং", s.query)
        assertEquals("com.google.android.youtube", s.app?.packageName)
        val s2 = p("search lofi songs") as Engine.Cmd.Search
        assertEquals("lofi songs", s2.query.replace("songs", "songs"))
        assertNull(s2.app)
        val pl = p("ইউটিউবে তুমি আমার প্লে করো") as Engine.Cmd.Play
        assertEquals("তুমি আমার", pl.title)
        assertEquals("com.google.android.youtube", pl.app?.packageName)
        val pl2 = p("play despacito") as Engine.Cmd.Play
        assertEquals("despacito", pl2.title)
        assertTrue(p("গুগলে বাংলাদেশের রাজধানী সার্চ করো") is Engine.Cmd.Web)
    }

    @Test fun messages() {
        val m = p("রাহিমকে হোয়াটসঅ্যাপে লেখো আমি আসছি") as Engine.Cmd.Message
        assertEquals("রাহিম", m.who)
        assertEquals("আমি আসছি", m.text)
        assertEquals(false, m.sms)
        val m2 = p("রাহিমকে এসএমএস পাঠাও কাল দেখা হবে") as Engine.Cmd.Message
        assertEquals(true, m2.sms)
        assertEquals("কাল দেখা হবে", m2.text)
        val m3 = p("send message to rahim I am coming") as Engine.Cmd.Message
        assertEquals("rahim", m3.who)
        assertEquals("I am coming", m3.text)
        val mm = p("রাহিমকে মেসেঞ্জারে লেখো হ্যালো") as Engine.Cmd.Message
        assertEquals("messenger", mm.app)
        assertEquals("রাহিম", mm.who)
        val mm2 = p("মেসেঞ্জারে রাহিমকে লেখো হ্যালো") as Engine.Cmd.Message
        assertEquals("messenger", mm2.app)
        assertEquals("রাহিম", mm2.who)
    }

    @Test fun directMessageSpacedKe() {
        val a = p("Whatsapp msg আকাশ কে বলো Hi") as Engine.Cmd.Message
        assertEquals("আকাশ", a.who)
        assertEquals("Hi", a.text)
        assertEquals("whatsapp", a.app)
        val b = p("whatsapp msg akash কে বলো hi") as Engine.Cmd.Message
        assertEquals("akash", b.who)
        assertEquals("hi", b.text)
        val c = p("হোয়াটসঅ্যাপ মেসেজ রাহিম কে বলো আমি আসছি") as Engine.Cmd.Message
        assertEquals("রাহিম", c.who)
        assertEquals("আমি আসছি", c.text)
        val d = p("msg আকাশ কে বলো hi") as Engine.Cmd.Message
        assertEquals("আকাশ", d.who)
        assertEquals("hi", d.text)
    }

    @Test fun callsAndNavigation() {
        assertEquals("রাহিম", (p("রাহিমকে কল করো") as Engine.Cmd.Call).who)
        assertEquals("rahim", (p("call rahim") as Engine.Cmd.Call).who)
        assertEquals("01711223344", (p("০১৭১১২২৩৩৪৪ এ কল করো") as Engine.Cmd.Call).who)
        assertEquals("মিরপুর", (p("মিরপুর ডিরেকশন") as Engine.Cmd.Navigate).place)
    }

    @Test fun numbersAndClicks() {
        assertEquals(5, (p("৫ চাপো") as Engine.Cmd.ClickNumber).n)
        assertEquals(3, (p("click 3") as Engine.Cmd.ClickNumber).n)
        assertTrue(p("নম্বর দেখাও") is Engine.Cmd.ShowNumbers)
        assertTrue(p("নম্বর বন্ধ") is Engine.Cmd.HideNumbers)
        assertEquals("সেন্ড", (p("সেন্ড চাপো") as Engine.Cmd.Click).target)
    }

    @Test fun matchAcrossScripts() {
        val labels = listOf("Search", "Send", "More options", "Like", "Reply to Rahim")
        assertEquals(1, Engine.Match.best("সেন্ড", labels))
        assertEquals(3, Engine.Match.best("লাইক", labels))
        assertEquals(0, Engine.Match.best("সার্চ", labels))
        assertEquals(-1, Engine.Match.best("ডাউনলোড", labels))
        val titles = listOf("Despacito ft Daddy Yankee 7 years ago", "Arijit Singh live concert 2 views", "other")
        assertEquals(1, Engine.Match.bestTitle("arijit singh", titles))
    }

    @Test fun toolsAndExtras() {
        assertEquals("উত্তর ৩৫", (p("৫ গুণ ৭ কত") as Engine.Cmd.Info).text)
        assertEquals("উত্তর ১২", (p("১০ plus ২") as Engine.Cmd.Info).text)
        assertEquals(Engine.Cmd.Alarm(7, 30), p("সকাল ৭:৩০ এ অ্যালার্ম দাও"))
        assertEquals(Engine.Cmd.Alarm(19, 0), p("সন্ধ্যা ৭টায় অ্যালার্ম"))
        assertEquals(Engine.Cmd.Media("playpause"), p("গান থামাও"))
        assertEquals(Engine.Cmd.Media("next"), p("পরের গান"))
        assertEquals(Engine.Cmd.Brightness(0, 100), p("ব্রাইটনেস ফুল"))
        assertEquals(Engine.Cmd.Brightness(-20, null), p("ব্রাইটনেস কমাও"))
        assertEquals(Engine.Cmd.Ringer("vibrate"), p("ভাইব্রেট মোড"))
        assertEquals(Engine.Cmd.Copy, p("কপি"))
        assertEquals(Engine.Cmd.Enter, p("enter"))
        assertTrue(p("টাইপ করো hello world") is Engine.Cmd.Type)
    }

    @Test fun existingCommandsStillWork() {
        assertEquals(Engine.Cmd.Local(Commands.Local.SCROLL_DOWN), p("স্ক্রল ডাউন"))
        assertEquals(Engine.Cmd.Local(Commands.Local.SCROLL_UP), p("scroll up"))
        assertEquals(Engine.Cmd.Local(Commands.Local.BACK), p("পেছনে যাও"))
        assertEquals(Engine.Cmd.Local(Commands.Local.LOCK), p("ফোন লক করো"))
        assertNotNull(p("ওয়াইফাই বন্ধ করো") as Engine.Cmd.Tile)
    }

    @Test fun translateScreenCommand() {
        assertEquals(Engine.Cmd.TranslateScreen, p("ট্রান্সলেট স্ক্রিন"))
        assertEquals(Engine.Cmd.TranslateScreen, p("translate screen"))
        assertEquals(Engine.Cmd.TranslateScreen, p("স্ক্রিন অনুবাদ করো"))
        assertEquals(Engine.Cmd.ReadScreen, p("স্ক্রিন পড়ো"))
    }

    @Test fun realTasksFallThroughToAi() {
        assertNull(p("ফেসবুকে একটা পোস্ট করো যে আজ আমি খুব খুশি"))
        assertNull(p("আমার সবচেয়ে বেশি ব্যাটারি কোন অ্যাপ খরচ করছে সেটা বের করো"))
    }

    @Test fun chatCallsAndNav() {
        assertEquals(Engine.Cmd.Call("রাহিম", "whatsapp", true), p("হোয়াটসঅ্যাপে রাহিমকে ভিডিও কল করো"))
        assertEquals(Engine.Cmd.Call("রাহিম", "whatsapp", false), p("রাহিমকে হোয়াটসঅ্যাপ অডিও কল করো"))
        assertEquals(Engine.Cmd.Call("rahim", "messenger", false), p("call rahim on messenger"))
        assertEquals(Engine.Cmd.Call("রাহিম", null, false), p("রাহিমকে কল করো"))
        val n1 = p("open my facebook profile") as Engine.Cmd.AppNav
        assertEquals("profile", n1.target)
        assertEquals("reels", (p("ফেসবুক রিলস") as Engine.Cmd.AppNav).target)
        assertEquals("notifications", (p("ফেসবুক নোটিফিকেশন") as Engine.Cmd.AppNav).target)
        assertEquals("menu", (p("ফেসবুক মেনু") as Engine.Cmd.AppNav).target)
        assertEquals("post", (p("ফেসবুক পোস্ট") as Engine.Cmd.AppNav).target)
    }

    @Test fun numberModeAndWords() {
        assertTrue(p("শো নাম্বার") is Engine.Cmd.ShowNumbers)
        assertTrue(p("ক্লোজ নাম্বার") is Engine.Cmd.HideNumbers)
        fun nm(s: String) = (Engine.parse(s, apps, true) as? Engine.Cmd.ClickNumber)?.n
        assertEquals(5, nm("5"))
        assertEquals(7, nm("সেভেন"))
        assertEquals(8, nm("এইট"))
        assertEquals(3, nm("তিন"))
        assertEquals(6, nm("ছয়"))
        assertEquals(25, nm("পঁচিশ"))
        assertEquals(4, nm("four"))
        assertEquals(21, nm("twenty one"))
        assertEquals(9, nm("click 9"))
    }

    @Test fun timerControl() {
        assertEquals(Engine.Cmd.TimerCtl("pause"), p("টাইমার থামাও"))
        assertEquals(Engine.Cmd.TimerCtl("resume"), p("টাইমার কন্টিনিউ করো"))
        assertEquals(Engine.Cmd.TimerCtl("cancel"), p("টাইমার বন্ধ করো"))
        assertEquals(Engine.Cmd.TimerCtl("cancel"), p("stop timer"))
    }

    @Test fun nameVariants() {
        val v = Engine.latinVariants("আকাশ")
        assertTrue(v.toString(), "Akash" in v)
        assertTrue(Engine.latinVariants("রহিম").toString(), "Rahim" in Engine.latinVariants("রহিম"))
        assertEquals(Engine.skeleton("Akash"), Engine.skeleton("আকাশ"))
    }

    @Test fun qaScore() {
        assertEquals(1.0, QA.score("তোমার নাম কী", "তোমার নাম কী"), 0.001)
        assertTrue(QA.score("তোমার নাম কী", "আচ্ছা তোমার নাম কী বলো") >= 0.5)
        assertTrue(QA.score("তোমার নাম কী", "ফেসবুক খোলো") < 0.5)
        assertTrue(QA.score("what is your name", "what is the name") >= 0.5)
    }

    @Test fun nextPrev() {
        assertEquals(Engine.Cmd.Next(true), p("next"))
        assertEquals(Engine.Cmd.Next(true), p("নেক্সট"))
        assertEquals(Engine.Cmd.Next(false), p("previous"))
        assertEquals(Engine.Cmd.Media("next"), p("পরের গান"))
    }

    @Test fun macroTriggerMatch() {
        val trig = "আমার মা কে Whatsap এ অডিও কল দাও"
        assertTrue(QA.score(trig, "মাকে হোয়াটসঅ্যাপে অডিও কল দাও") >= 0.5)
        assertTrue(QA.score(trig, "ফেসবুক খোলো") < 0.5)
    }

    @Test fun whatsappCallsAreNotMessages() {
        val a = p("Whatsapp call Cat") as Engine.Cmd.Call
        assertEquals("cat", a.who); assertEquals("whatsapp", a.app); assertEquals(false, a.video)
        val b = p("whatsapp video call cat") as Engine.Cmd.Call
        assertEquals("cat", b.who); assertEquals(true, b.video); assertEquals("whatsapp", b.app)
        val c = p("whatsapp audio call cat") as Engine.Cmd.Call
        assertEquals("cat", c.who); assertEquals(false, c.video); assertEquals("whatsapp", c.app)
        val d = p("Whatsap call Cat") as Engine.Cmd.Call
        assertEquals("cat", d.who); assertEquals("whatsapp", d.app)
        val e = p("ক্যাটকে হোয়াটসঅ্যাপে ভিডিও কল করো") as Engine.Cmd.Call
        assertEquals("ক্যাট", e.who); assertEquals(true, e.video)
        val f = p("Cat কে Whatsapp এ কল দাও") as Engine.Cmd.Call
        assertEquals("cat", f.who); assertEquals("whatsapp", f.app)
    }

    @Test fun messageTextBeforeVerb() {
        val a = p("Whatsapp msg Cat কে Hi বলো") as Engine.Cmd.Message
        assertEquals("cat", a.who); assertEquals("Hi", a.text); assertEquals("whatsapp", a.app)
        val b = p("রাহিমকে আমি আসছি বলো") as Engine.Cmd.Message
        assertEquals("রাহিম", b.who); assertEquals("আমি আসছি", b.text)
        val c = p("Cat কে হোয়াটসঅ্যাপে hello বলো") as Engine.Cmd.Message
        assertEquals("cat", c.who); assertEquals("hello", c.text)
        assertNull((p("রাহিমকে কল করো") as? Engine.Cmd.Message))
    }

    @Test fun nicknameMatching() {
        assertEquals(100, Nicknames.score("Cat", "cat"))
        assertTrue(Nicknames.score("Cat", "ক্যাট") >= 88)
        assertTrue(Nicknames.score("Cat", "ক্যাটকে") >= 80)
        assertEquals(0, Nicknames.score("Cat", "Rahim"))
        val list = listOf(Nicknames.N("Cat", "Akash Rahman", "01711223344"), Nicknames.N("মা", "Mother", "01811223344"))
        assertEquals("Akash Rahman", Nicknames.find(list, "ক্যাট")?.name)
        assertEquals("Mother", Nicknames.find(list, "মা")?.name)
        assertEquals("Mother", Nicknames.find(list, "মাকে")?.name)
        assertNull(Nicknames.find(list, "রাহিম"))
    }
}
