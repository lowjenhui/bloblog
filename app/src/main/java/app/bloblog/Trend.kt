package app.bloblog

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

data class Pt(val at: Long, val centi: Int)

enum class Range { DAY, WEEK, MONTH, M3, YEAR }

data class Axis(val lo: Double, val mid: Double, val hi: Double)

private const val DAY_MS = 86_400_000L
private const val WEEK_MS = 7 * DAY_MS

fun rangeStart(r: Range, nowMs: Long, zone: ZoneId): Long = when (r) {
    Range.DAY -> Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    Range.WEEK -> nowMs - 7 * DAY_MS
    Range.MONTH -> nowMs - 30 * DAY_MS
    Range.M3 -> nowMs - 90 * DAY_MS
    Range.YEAR -> nowMs - 365 * DAY_MS
}

/** Mean kg of points in (t - 7d, t], or null if none. */
internal fun avg7At(pts: List<Pt>, t: Long): Double? =
    pts.filter { it.at > t - WEEK_MS && it.at <= t }.map { it.centi / 100.0 }.average().takeIf { !it.isNaN() }

fun avg7Segments(pts: List<Pt>): List<List<Pair<Long, Double>>> {
    val sorted = pts.sortedBy { it.at }
    val out = mutableListOf<MutableList<Pair<Long, Double>>>()
    sorted.forEachIndexed { i, p ->
        if (i == 0 || p.at - sorted[i - 1].at > WEEK_MS) out.add(mutableListOf())
        out.last().add(p.at to avg7At(sorted, p.at)!!)
    }
    return out
}

fun axisFor(values: List<Double>, pad: Double = 0.3): Axis {
    val lo = floor((values.min() - pad) * 2) / 2
    val step = max(0.5, ceil(((values.max() + pad) - lo) / 2 * 2) / 2)
    return Axis(lo, lo + step, lo + 2 * step)
}

/** The line under the graph: how the 7-day average compares with the goal, without judging it. */
fun goalText(goalCenti: Int, avgKg: Double?): String {
    val goal = String.format(Locale.ROOT, "Goal %.2f kg", goalCenti / 100.0)
    if (avgKg == null) return goal
    val diff = avgKg - goalCenti / 100.0
    // the margin absorbs floating point: 63.05 - 63.0 is not exactly 0.05
    return goal + if (abs(diff) <= 0.05 + 1e-9) " · average at goal"
    else String.format(Locale.ROOT, " · average %.2f kg %s", abs(diff), if (diff > 0) "above" else "below")
}

/** The axis with the goal line on it, or null if fitting it would squash the graph to less than half. */
fun axisWithGoal(values: List<Double>, goalKg: Double): Axis? {
    val plain = axisFor(values)
    if (goalKg in plain.lo..plain.hi) return plain
    return axisFor(values + goalKg).takeIf { it.hi - it.lo <= 2 * (plain.hi - plain.lo) }
}

fun compareSeries(pts: List<Pt>, fromMs: Long, toMs: Long, zone: ZoneId): List<Pair<LocalDate, Double?>> {
    val first = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
    val last = Instant.ofEpochMilli(toMs).atZone(zone).toLocalDate()
    val days = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    val avgs = days.map { d -> avg7At(pts, d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1) }
    val base = avg7At(pts, fromMs) ?: avgs.firstOrNull { it != null }
    return days.zip(avgs) { d, a -> d to if (a == null || base == null) null else a - base }
}

fun summaryLine(name: String, kg: Double?, changeKg: Double?, past: Boolean): String {
    if (kg == null) return "$name has no weigh-ins in this range."
    val change = if (changeKg == null || abs(changeKg) < 0.05) "no change"
    else String.format(Locale.ROOT, "%s %.2f kg", if (changeKg < 0) "down" else "up", abs(changeKg))
    return String.format(Locale.ROOT, "%s %s %.2f kg, %s.", name, if (past) "was at" else "is at", kg, change)
}

fun initials(name: String): String {
    val words = name.trim().split(Regex("\\s+"))
    val s = if (words.size > 1) "${words[0].first()}${words[1].first()}" else words[0].take(2)
    return s.uppercase(Locale.ROOT)
}

fun monthChipGroups(months: List<YearMonth>): List<Pair<Int, List<YearMonth>>> =
    months.groupBy { it.year }.toList()
