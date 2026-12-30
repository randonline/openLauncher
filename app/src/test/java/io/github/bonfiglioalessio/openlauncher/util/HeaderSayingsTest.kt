package io.github.bonfiglioalessio.openlauncher.util

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeaderSayingsTest {
    @Test
    fun parseDropsBlankLinesAndTrims() {
        assertEquals(
            listOf("always and never", "stay curious"),
            parseHeaderSayings("  always and never \n\n   \n stay curious  \n"),
        )
        assertTrue(parseHeaderSayings("").isEmpty())
        assertTrue(parseHeaderSayings("   \n \n").isEmpty())
        assertTrue(parseHeaderSayings(null).isEmpty())
    }

    @Test
    fun normalizeJoinsCleanLines() {
        assertEquals("one\ntwo", normalizeHeaderSayings(" one \n\n two "))
        assertEquals("", normalizeHeaderSayings(" \n "))
    }

    @Test
    fun cycleIdsRoundTripAndUnknownFallsBackToUnlock() {
        HeaderSayingsCycle.entries.forEach { cycle ->
            assertEquals(cycle, HeaderSayingsCycle.fromId(cycle.id))
        }
        assertEquals(HeaderSayingsCycle.ON_UNLOCK, HeaderSayingsCycle.fromId(null))
        assertEquals(HeaderSayingsCycle.ON_UNLOCK, HeaderSayingsCycle.fromId("bogus"))
        assertEquals("on_unlock", HeaderSayingsCycle.ON_UNLOCK.id)
        assertEquals("hourly", HeaderSayingsCycle.HOURLY.id)
        assertEquals("daily", HeaderSayingsCycle.DAILY.id)
        assertEquals("manual", HeaderSayingsCycle.MANUAL.id)
    }

    private fun index(
        cycle: HeaderSayingsCycle,
        count: Int = 3,
        nowMs: Long = 0L,
        day: Long = 0L,
        unlocks: Int = 0,
        taps: Int = 0,
    ) = resolveHeaderSayingIndex(cycle, count, nowMs, day, unlocks, taps)

    @Test
    fun emptyListHasNoIndex() {
        HeaderSayingsCycle.entries.forEach { cycle ->
            assertEquals(-1, index(cycle, count = 0))
        }
    }

    @Test
    fun onUnlockAdvancesOncePerReturnAndWraps() {
        val c = HeaderSayingsCycle.ON_UNLOCK
        assertEquals(0, index(c, unlocks = 0))
        assertEquals(1, index(c, unlocks = 1))
        assertEquals(2, index(c, unlocks = 2))
        assertEquals(0, index(c, unlocks = 3))
        // Time does not matter in this mode.
        assertEquals(1, index(c, unlocks = 1, nowMs = 99_000_000L, day = 500L))
    }

    @Test
    fun hourlyUsesEpochHour() {
        val c = HeaderSayingsCycle.HOURLY
        val hour = 3_600_000L
        assertEquals(0, index(c, nowMs = 0L))
        assertEquals(1, index(c, nowMs = hour + 5L))
        assertEquals(2, index(c, nowMs = 2 * hour))
        assertEquals(0, index(c, nowMs = 3 * hour))
        assertEquals(0, index(c, nowMs = 3 * hour + hour - 1))
        // Unlock count is ignored in hourly mode.
        assertEquals(0, index(c, nowMs = 3 * hour, unlocks = 7))
    }

    @Test
    fun dailyUsesLocalCalendarDay() {
        val c = HeaderSayingsCycle.DAILY
        assertEquals(1, index(c, day = 10L))
        assertEquals(2, index(c, day = 11L))
        assertEquals(0, index(c, day = 12L))
        assertEquals(2, index(c, day = -1L))
    }

    @Test
    fun localEpochDayChangesAtLocalMidnight() {
        val brussels = ZoneId.of("Europe/Brussels")
        val beforeMidnight = ZonedDateTime.of(2026, 12, 28, 23, 59, 0, 0, brussels).toInstant().toEpochMilli()
        val afterMidnight = ZonedDateTime.of(2026, 12, 29, 0, 1, 0, 0, brussels).toInstant().toEpochMilli()
        assertEquals(localEpochDay(beforeMidnight, brussels) + 1, localEpochDay(afterMidnight, brussels))
        // 20:00 UTC is already the next day in Tokyo.
        val utcEvening = ZonedDateTime.of(2026, 12, 28, 20, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(localEpochDay(utcEvening, ZoneId.of("UTC")) + 1, localEpochDay(utcEvening, ZoneId.of("Asia/Tokyo")))
    }

    @Test
    fun manualOnlyMovesOnTap() {
        val c = HeaderSayingsCycle.MANUAL
        assertEquals(0, index(c, unlocks = 5, nowMs = 50 * 3_600_000L, day = 40L))
        assertEquals(1, index(c, taps = 1, unlocks = 5))
        assertEquals(0, index(c, taps = 3))
    }

    @Test
    fun tapShiftsEveryModeForward() {
        assertEquals(2, index(HeaderSayingsCycle.ON_UNLOCK, unlocks = 1, taps = 1))
        assertEquals(2, index(HeaderSayingsCycle.HOURLY, nowMs = 3_600_000L, taps = 1))
        assertEquals(0, index(HeaderSayingsCycle.DAILY, day = 11L, taps = 1))
        assertEquals(0, index(HeaderSayingsCycle.MANUAL, count = 1, taps = 9))
    }

    @Test
    fun headerSayingFitsInlineWhenWholeInlineFormFits() {
        assertFalse(headerSayingNeedsOwnLine(dateWidth = 300, sayingWithSeparatorWidth = 400, maxWidth = 1000))
        assertFalse(headerSayingNeedsOwnLine(dateWidth = 300, sayingWithSeparatorWidth = 699, maxWidth = 1000))
    }

    @Test
    fun headerSayingStaysInlineOnExactFit() {
        assertFalse(headerSayingNeedsOwnLine(dateWidth = 400, sayingWithSeparatorWidth = 600, maxWidth = 1000))
        assertFalse(headerSayingNeedsOwnLine(dateWidth = 0, sayingWithSeparatorWidth = 1000, maxWidth = 1000))
    }

    @Test
    fun headerSayingOverflowGoesOnOwnLine() {
        assertTrue(headerSayingNeedsOwnLine(dateWidth = 400, sayingWithSeparatorWidth = 601, maxWidth = 1000))
        assertTrue(headerSayingNeedsOwnLine(dateWidth = 1200, sayingWithSeparatorWidth = 300, maxWidth = 1000))
        assertTrue(headerSayingNeedsOwnLine(dateWidth = 600, sayingWithSeparatorWidth = 600, maxWidth = 1000))
    }

    @Test
    fun headerSayingZeroWidthCannotStayInline() {
        assertTrue(headerSayingNeedsOwnLine(dateWidth = 0, sayingWithSeparatorWidth = 0, maxWidth = 0))
        assertTrue(headerSayingNeedsOwnLine(dateWidth = 300, sayingWithSeparatorWidth = 400, maxWidth = 0))
    }

    @Test
    fun headerSayingWidthsDoNotOverflowIntRange() {
        assertFalse(
            headerSayingNeedsOwnLine(
                dateWidth = Int.MAX_VALUE / 2,
                sayingWithSeparatorWidth = Int.MAX_VALUE / 2,
                maxWidth = Int.MAX_VALUE,
            ),
        )
        assertTrue(
            headerSayingNeedsOwnLine(
                dateWidth = Int.MAX_VALUE / 2,
                sayingWithSeparatorWidth = Int.MAX_VALUE / 2 + 10,
                maxWidth = Int.MAX_VALUE,
            ),
        )
    }
}
