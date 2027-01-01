package app.bloblog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoreRulesTest {
    private val rules = SnoreRules()
    private val saves = mutableListOf<Decision.Save>()
    private val removed = mutableListOf<ClipSpec>()
    private val decisions = mutableListOf<Decision>() // in the order they came
    private var next = 0L

    private val quiet = -50f

    private fun add(start: Long, snore: Float = 0f, speech: Float = 0f, loud: Float = quiet) {
        take(rules.add(start, Scores(snore, speech), loud))
    }

    private fun take(out: List<Decision>) = out.forEach {
        decisions.add(it)
        when (it) {
            is Decision.Save -> saves.add(it)
            is Decision.Remove -> removed.add(it.spec)
        }
    }

    /** One snore per start, each far enough from the next for its clip to be decided. */
    private fun snores(starts: List<Long>) = starts.forEach { add(it, snore = 1f) }
    private fun every(spacing: Long, n: Int) = List(n) { 32_000 + it * spacing }
    private fun kept() = saves.map { it.spec }.filter { s -> removed.none { it === s } }.map { it.from }

    /** Pieces one after another, up to but not including [to]. */
    private fun quietUntil(to: Long) {
        while (next < to) { add(next); next += HOP }
    }

    private fun piece(snore: Float = 0f, speech: Float = 0f, loud: Float = quiet) {
        add(next, snore, speech, loud)
        next += HOP
    }

    private fun end() = take(rules.finish())
    private fun kinds(k: ClipKind) = saves.filter { it.spec.kind == k }

    @Test fun scoreAtLimitIsSnore() {
        add(0, snore = 0.29f)
        assertEquals(0L, rules.snoreMs)
        add(HOP.toLong(), snore = 0.3f)
        assertEquals(975L, rules.snoreMs)
    }

    @Test fun gapOfTenSecondsJoins() {
        add(0, snore = 1f)
        add(15_600 + 160_000, snore = 1f)
        assertEquals((15_600 + 160_000 + 15_600) / 16L, rules.snoreMs)
    }

    @Test fun longerGapSplits() {
        add(0, snore = 1f)
        add(15_600 + 160_001, snore = 1f)
        assertEquals(2 * 975L, rules.snoreMs)
    }

    @Test fun openStretchCounts() {
        add(0, snore = 1f)
        add(HOP.toLong(), snore = 1f)
        assertEquals((HOP + 15_600) / 16L, rules.snoreMs)
    }

    @Test fun clipStartsTwoSecondsBeforeAndWaitsForItsTenSeconds() {
        quietUntil(100L * HOP)
        piece(snore = 0.8f, loud = -20f)
        val from = 100L * HOP - 32_000
        // the last piece overlapping the clip starts just before its end
        quietUntil(from + 160_000 - HOP)
        assertEquals(0, saves.size)
        quietUntil(from + 160_000)
        val s = saves.single().spec
        assertEquals(from, s.from)
        assertEquals(ClipKind.SNORE, s.kind)
        assertEquals(0.8f, s.score)
        assertEquals(-20f, s.loudness)
        assertNull(saves.single().replaces)
    }

    @Test fun clipsThirtySecondsApart() {
        while (next < 65L * 16_000) piece(snore = 1f)
        end()
        assertEquals(3, saves.size)
        saves.zipWithNext().forEach { (a, b) -> assertTrue(b.spec.from - a.spec.from >= 480_000) }
    }

    @Test fun clipsExactlyThirtySecondsApartBothKept() {
        add(32_000, snore = 1f)
        add(32_000 + 479_999, snore = 1f)
        add(32_000 + 480_000, snore = 1f)
        end()
        assertEquals(listOf(0L, 480_000L), saves.map { it.spec.from })
    }

    @Test fun hundredAndTwentyClipsThenThinned() {
        snores(every(500_000, 120))
        end()
        assertEquals(120, saves.size)
        assertEquals(0, removed.size)
        decisions.clear()
        add(32_000 + 120 * 500_000L, snore = 1f)
        end()
        // a minute apart now: every other one goes, then the new one is saved
        assertEquals(List(60) { saves[2 * it + 1].spec }, removed)
        assertTrue(decisions.dropLast(1).all { it is Decision.Remove })
        assertSame(saves.last(), decisions.last())
        assertEquals(List(61) { it * 1_000_000L }, kept())
    }

    @Test fun gapDoublesUntilOneGoes() {
        // 3 min 7.5 s apart: gaps of 1 and 2 minutes drop nothing, 4 does
        snores(every(3_000_000, 121))
        end()
        assertEquals(List(61) { it * 6_000_000L }, kept())
        assertEquals(240L * 16_000, rules.clipGap)
    }

    @Test fun newGapAppliesAfterwards() {
        snores(every(500_000, 121))
        end()
        val last = kept().last()
        saves.clear()
        add(last + 32_000 + 959_999, snore = 1f)
        end()
        assertEquals(0, saves.size)
        add(last + 32_000 + 960_000, snore = 1f)
        end()
        assertEquals(last + 960_000, saves.single().spec.from)
    }

    @Test fun newClipCanBeTheOneToGo() {
        val first = every(1_000_000, 120)
        snores(first)
        add(first.last() + 500_000, snore = 1f)
        end()
        assertEquals(120, saves.size)
        assertEquals(0, removed.size)
        // the spacing is counted from the last clip kept
        add(first.last() + 960_000, snore = 1f)
        end()
        assertEquals(first.last() - 32_000 + 960_000, saves.last().spec.from)
    }

    @Test fun thinnedClipsSpanTheNight() {
        val night = 12L * 60 * 60 * 16_000
        val kept = mutableListOf<ClipSpec>()
        while (next < night) {
            for (d in rules.add(next, Scores(1f, 0f), quiet)) when (d) {
                is Decision.Save -> kept.add(d.spec)
                is Decision.Remove -> assertTrue(kept.remove(d.spec))
            }
            assertTrue(kept.size <= 120)
            next += HOP
        }
        assertTrue(kept.last().from >= night - 10L * 60 * 16_000)
        assertEquals(0L, kept.first().from)
        kept.zipWithNext().forEach { (a, b) -> assertTrue(b.from - a.from <= 2 * rules.clipGap) }
    }

    @Test fun minutesKeepCountingWhenThinned() {
        snores(every(500_000, 130))
        end()
        assertTrue(removed.isNotEmpty())
        assertEquals(130 * 975L, rules.snoreMs)
    }

    @Test fun speechRejectsClipAndFreesTheSlot() {
        quietUntil(100L * HOP)
        piece(snore = 1f)
        piece(speech = 0.3f)
        quietUntil(125L * HOP)
        assertEquals(0, saves.size)
        piece(snore = 1f)
        end()
        assertEquals(125L * HOP - 32_000, saves.single().spec.from)
    }

    @Test fun speechBeforeTheSnoreRejectsToo() {
        quietUntil(96L * HOP)
        piece(speech = 0.9f)
        quietUntil(100L * HOP)
        piece(snore = 1f)
        end()
        assertEquals(0, saves.size)
    }

    @Test fun speechBelowLimitOrOutsideClipIsFine() {
        quietUntil(90L * HOP)
        piece(speech = 0.9f)
        quietUntil(100L * HOP)
        piece(snore = 1f, speech = 0.29f)
        quietUntil(125L * HOP)
        piece(speech = 0.9f)
        assertEquals(1, saves.size)
    }

    @Test fun otherSoundNeedsTenDecibels() {
        quietUntil(30L * HOP)
        piece(loud = -40.1f)
        quietUntil(70L * HOP)
        end()
        assertEquals(0, saves.size)
        piece(loud = -40f)
        end()
        assertEquals(-40f, saves.single().spec.loudness)
        assertEquals(ClipKind.OTHER, saves.single().spec.kind)
    }

    @Test fun otherSoundDecidedAfterTenQuietSeconds() {
        quietUntil(30L * HOP)
        val at = next
        piece(loud = -20f)
        quietUntil(at + 15_600 + 160_000)
        assertEquals(0, saves.size)
        piece()
        assertEquals(at - 32_000, saves.single().spec.from)
    }

    @Test fun louderWaitingSoundTakesOver() {
        quietUntil(30L * HOP)
        piece(loud = -30f)
        piece(loud = -20f)
        piece(loud = -25f)
        end()
        assertEquals(-20f, saves.single().spec.loudness)
    }

    @Test fun otherSoundNearSnoreDropped() {
        for (i in 0 until 30) add(i * HOP.toLong())
        add(300_000, snore = 1f)
        add(300_000 + 15_600 + 144_000, loud = -20f) // 9 s after a snore
        end()
        assertEquals(0, kinds(ClipKind.OTHER).size)
        add(900_000, loud = -20f)
        add(900_000 + 15_600 + 144_000, snore = 1f) // 9 s before a snore
        end()
        assertEquals(0, kinds(ClipKind.OTHER).size)
    }

    @Test fun otherSoundTenSecondsFromSnoreKept() {
        for (i in 0 until 30) add(i * HOP.toLong())
        add(300_000, snore = 1f)
        add(300_000 + 15_600 + 160_000, loud = -20f)
        add(300_000 + 2 * (15_600 + 160_000), snore = 1f)
        end()
        assertEquals(1, kinds(ClipKind.OTHER).size)
    }

    @Test fun louderOtherReplacesQuietest() {
        quietUntil(30L * HOP)
        fun sound(loud: Float) { piece(loud = loud); quietUntil(next + 200_000) }
        val levels = listOf(-20f, -22f, -30f, -21f, -23f, -24f, -25f, -26f, -27f, -28f)
        levels.forEach { sound(it) }
        assertEquals(10, saves.size)
        sound(-30f) // not louder than the quietest
        assertEquals(10, saves.size)
        sound(-10f)
        assertEquals(11, saves.size)
        assertSame(saves[2].spec, saves.last().replaces)
        sound(-10f) // the next quietest goes now
        assertSame(saves[9].spec, saves.last().replaces)
    }

    @Test fun noOtherSoundsBeforeBackgroundKnown() {
        quietUntil(19L * HOP)
        piece(loud = -10f)
        end()
        assertEquals(0, saves.size)
        piece(loud = -10f)
        end()
        assertEquals(1, saves.size)
    }

    @Test fun backgroundIsTheLastMinuteOnly() {
        while (next < 130L * HOP) piece(loud = -20f)
        while (next < 250L * HOP) piece(loud = -50f)
        end()
        saves.clear()
        piece(loud = -40f)
        end()
        assertEquals(1, saves.size)
    }

    private companion object {
        const val HOP = 7_800
    }
}
