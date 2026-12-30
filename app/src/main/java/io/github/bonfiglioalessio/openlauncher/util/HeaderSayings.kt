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
 * Whether the header saying has to move onto its own line under the date instead of
 * staying inline after the date/battery segment.
 *
 * True when the inline form (separator + saying) does not fit in the space left on the
 * date line, i.e. [dateWidth] + [sayingWithSeparatorWidth] exceeds [maxWidth]. An exact fit
 * stays inline. When [maxWidth] is zero (no room, or the width is not known yet) the inline
 * form is never used, so the saying goes on its own line; a date line that is already wider
 * than the container always pushes the saying down.
 *
 * All three widths must be in the same unit (pixels).
 */
fun headerSayingNeedsOwnLine(
    dateWidth: Int,
    sayingWithSeparatorWidth: Int,
    maxWidth: Int,
): Boolean {
    if (maxWidth <= 0) return true
    if (dateWidth < 0 || sayingWithSeparatorWidth < 0) return true
    return dateWidth.toLong() + sayingWithSeparatorWidth.toLong() > maxWidth.toLong()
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
