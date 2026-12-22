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
}
