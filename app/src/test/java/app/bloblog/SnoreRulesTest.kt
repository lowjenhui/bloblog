package app.bloblog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoreRulesTest {
    private val rules = SnoreRules()
    private val saves = mutableListOf<Decision.Save>()
    private var next = 0L

    private val quiet = -50f

    private fun add(start: Long, snore: Float = 0f, speech: Float = 0f, loud: Float = quiet) {
        rules.add(start, Scores(snore, speech), loud).forEach { saves.add(it as Decision.Save) }
    }

    /** Pieces one after another, up to but not including [to]. */
    private fun quietUntil(to: Long) {
        while (next < to) { add(next); next += HOP }
    }

    private fun piece(snore: Float = 0f, speech: Float = 0f, loud: Float = quiet) {
        add(next, snore, speech, loud)
        next += HOP
    }

    private fun end() = rules.finish().forEach { saves.add(it as Decision.Save) }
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

    @Test fun sixtyClipsThenMinutesStillCount() {
        repeat(61) { add(it * 500_000L, snore = 1f) }
        end()
        assertEquals(60, saves.size)
        assertEquals(61 * 975L, rules.snoreMs)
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
