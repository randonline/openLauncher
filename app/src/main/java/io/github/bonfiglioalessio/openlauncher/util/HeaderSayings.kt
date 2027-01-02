package io.github.bonfiglioalessio.openlauncher.util

import java.time.Instant
import java.time.ZoneId

/** Longest stored sayings text; keeps a pasted book out of DataStore and backups. */
const val MAX_HEADER_SAYINGS_LENGTH = 4000

/** One saying per line; blank lines are dropped and each saying is trimmed. */
fun parseHeaderSayings(raw: String?): List<String> =
    raw.orEmpty()
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

/** Cleans the text before it is stored: trims each line, drops blank lines, caps the length. */
fun normalizeHeaderSayings(raw: String?): String {
    val joined = parseHeaderSayings(raw).joinToString("\n")
    if (joined.length <= MAX_HEADER_SAYINGS_LENGTH) return joined
    val cut = joined.take(MAX_HEADER_SAYINGS_LENGTH)
    val lastBreak = cut.lastIndexOf('\n')
    return if (lastBreak > 0) cut.substring(0, lastBreak) else cut
}

/** Local calendar day number (days since 1970-01-01 in [zone]), so "daily" changes at local midnight. */
fun localEpochDay(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toEpochDay()

/**
 * Whether a single-line header saying fits to the right of the clock.
 *
 * All widths must be in the same unit (pixels). Returns false when the width is unbounded or
 * invalid, so callers fall back to the full-width wrapped line instead of clipping. An exact
 * fit stays beside the clock.
 */
fun headerSayingFitsBesideClock(
    clockWidth: Int,
    sayingWithSeparatorWidth: Int,
    gapWidth: Int,
    maxWidth: Int,
): Boolean {
    if (maxWidth <= 0) return false
    if (clockWidth < 0 || sayingWithSeparatorWidth < 0 || gapWidth < 0) return false
    val requiredWidth = clockWidth.toLong() + gapWidth.toLong() + sayingWithSeparatorWidth.toLong()
    return requiredWidth <= maxWidth.toLong()
}

/**
 * Index of the saying to show, or -1 when there are none.
 *
 * [unlockAdvances] counts returns to Home (used by [HeaderSayingsCycle.ON_UNLOCK]);
 * [tapAdvances] counts taps on the saying and shifts every mode forward.
 */
fun resolveHeaderSayingIndex(
    cycle: HeaderSayingsCycle,
    sayingCount: Int,
    nowMs: Long,
    localEpochDay: Long,
    unlockAdvances: Int,
    tapAdvances: Int,
): Int {
    if (sayingCount <= 0) return -1
    val base = when (cycle) {
        HeaderSayingsCycle.ON_UNLOCK -> unlockAdvances.toLong()
        HeaderSayingsCycle.HOURLY -> Math.floorDiv(nowMs, 3_600_000L)
        HeaderSayingsCycle.DAILY -> localEpochDay
        HeaderSayingsCycle.MANUAL -> 0L
    }
    return Math.floorMod(base + tapAdvances.toLong(), sayingCount.toLong()).toInt()
}
