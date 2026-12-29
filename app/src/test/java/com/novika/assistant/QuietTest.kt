package com.novika.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class QuietTest {
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        Calendar.getInstance().apply { clear(); set(y, mo, d, h, mi, 0) }.timeInMillis

    private fun s(start: Int, end: Int, days: Int = Quiet.ALL_DAYS, enabled: Boolean = true) =
        Quiet.S(1, "t", start, end, days, enabled, true, true, true, 30)

    @Test fun overnightWindow() {
        val q = s(22 * 60, 6 * 60)
        assertTrue(Quiet.activeAt(q, at(2026, 11, 29, 23, 0)))
        assertTrue(Quiet.activeAt(q, at(2026, 11, 30, 5, 59)))
        assertFalse(Quiet.activeAt(q, at(2026, 11, 30, 6, 0)))
        assertFalse(Quiet.activeAt(q, at(2026, 11, 30, 12, 0)))
    }

    @Test fun daytimeWindowAndDisabled() {
        val q = s(13 * 60, 14 * 60)
        assertTrue(Quiet.activeAt(q, at(2026, 11, 29, 13, 30)))
        assertFalse(Quiet.activeAt(q, at(2026, 11, 29, 14, 0)))
        assertFalse(Quiet.activeAt(s(13 * 60, 14 * 60, enabled = false), at(2026, 11, 29, 13, 30)))
    }

    @Test fun overnightUsesStartDay() {
        // শুধু শুক্রবার (বিট ৫): শুক্র রাত ২২:০০ থেকে শনি ০৬:০০ পর্যন্ত
        val q = s(22 * 60, 6 * 60, days = 1 shl 5)
        // ২০২৬-১২-২৫ শুক্রবার
        assertTrue(Quiet.activeAt(q, at(2026, 11, 25, 23, 0)))
        assertTrue(Quiet.activeAt(q, at(2026, 11, 26, 2, 0)))
        assertFalse(Quiet.activeAt(q, at(2026, 11, 26, 23, 0)))
    }

    @Test fun nextBoundary() {
        val q = listOf(s(22 * 60, 6 * 60))
        val t = Quiet.nextBoundary(q, at(2026, 11, 29, 12, 0))
        assertEquals(at(2026, 11, 29, 22, 0), t)
        val t2 = Quiet.nextBoundary(q, at(2026, 11, 29, 23, 0))
        assertEquals(at(2026, 11, 30, 6, 0), t2)
        assertEquals(Long.MAX_VALUE, Quiet.nextBoundary(emptyList(), 0L))
    }
}
