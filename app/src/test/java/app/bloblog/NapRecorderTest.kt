package app.bloblog

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class NapRecorderTest {
    private val heard = mutableListOf<FloatArray>()
    private val clips = mutableListOf<Pair<ClipSpec, ShortArray>>()
    private val removed = mutableListOf<ClipSpec>()
    private var snoreAt = setOf<Int>() // which scored pieces, counting from 0, snore
    private val rec = NapRecorder(
        { piece -> heard.add(piece); Scores(if (heard.size - 1 in snoreAt) 1f else 0f, 0f) },
        object : ClipSink {
            override fun save(spec: ClipSpec, pcm: ShortArray) { clips.add(spec to pcm) }
            override fun remove(spec: ClipSpec) { removed.add(spec) }
        },
    )
    private var pos = 0

    private fun ramp(i: Int) = (i % 32_000).toShort()

    private fun hops(n: Int, blocked: Boolean = false, sound: (Int) -> Short = ::ramp) = repeat(n) {
        rec.hop(ShortArray(7_800) { sound(pos + it) }, blocked)
        pos += 7_800
    }

    private fun rampFrom(from: Int, length: Int) = ShortArray(length) { ramp(from + it) }

    @Test fun clipStartsTwoSecondsBefore() {
        snoreAt = setOf(10)
        hops(40)
        val (spec, pcm) = clips.single()
        assertEquals(46_000L, spec.from)
        assertEquals(ramp(46_000), pcm[0])
    }

    @Test fun clipIsTenSeconds() {
        snoreAt = setOf(10)
        hops(40)
        assertArrayEquals(rampFrom(46_000, 160_000), clips.single().second)
    }

    @Test fun clipAtStartIsClamped() {
        snoreAt = setOf(1)
        hops(40)
        assertEquals(0L, clips.single().first.from)
        assertArrayEquals(rampFrom(0, 160_000), clips.single().second)
    }

    @Test fun stopMidSnoreSavesShortClip() {
        snoreAt = setOf(10)
        hops(13)
        assertEquals(0, clips.size)
        rec.finish()
        assertArrayEquals(rampFrom(46_000, 13 * 7_800 - 46_000), clips.single().second)
    }

    @Test fun silenceCountsAsBlocked() {
        hops(4)
        hops(2) { 0 }
        hops(2, blocked = true)
        assertEquals(4 * 7_800 / 16L, rec.blockedMs)
    }

    @Test fun blockedPiecesNotScored() {
        hops(4)
        assertEquals(3, heard.size)
        hops(1, blocked = true)
        hops(1)
        assertEquals(3, heard.size)
        hops(1)
        assertEquals(4, heard.size)
    }

    @Test fun blockCutsAWaitingClipShort() {
        snoreAt = setOf(10)
        hops(14)
        hops(60, blocked = true)
        assertArrayEquals(rampFrom(46_000, 14 * 7_800 - 46_000), clips.single().second)
    }

    @Test fun noClipReachingBackIntoABlock() {
        hops(20)
        hops(1, blocked = true)
        snoreAt = setOf(heard.size) // the first piece after the block
        hops(40)
        rec.finish()
        assertEquals(0, clips.size)
        assertTrue(rec.snoreMs > 0)
    }

    @Test fun laterSnoreAfterABlockStillGetsAClip() {
        hops(20)
        hops(1, blocked = true)
        snoreAt = setOf(heard.size, heard.size + 6)
        hops(40)
        // first piece after the block starts at 21 hops
        assertEquals(27 * 7_800 - 32_000L, clips.single().first.from)
    }

    @Test fun lateOtherSoundStillHasItsWholeClip() {
        hops(30) { if (it % 2 == 0) 100 else -100 }
        hops(2) { if (it % 2 == 0) 10_000 else -10_000 }
        hops(40) { if (it % 2 == 0) 100 else -100 }
        val (spec, pcm) = clips.single()
        assertEquals(ClipKind.OTHER, spec.kind)
        // loudest is the piece made of both loud hops
        assertEquals(30 * 7_800 - 32_000L, spec.from)
        assertEquals(160_000, pcm.size)
        assertEquals(10_000, abs(pcm[32_000].toInt()))
        assertEquals(100, abs(pcm[31_999].toInt()))
    }

    @Test fun replacedClipIsRemoved() {
        fun tone(a: Int): (Int) -> Short = { (if (it % 2 == 0) a else -a).toShort() }
        hops(30, sound = tone(100))
        for (i in 0..10) {
            hops(2, sound = tone(2_000 + i * 500))
            hops(30, sound = tone(100))
        }
        assertEquals(11, clips.size)
        assertEquals(listOf(clips[0].first), removed)
    }

    @Test fun thinnedClipsAreRemoved() {
        val saved = mutableListOf<ClipSpec>()
        var scored = 0
        // its own recogniser and sink: an hour of the shared ones' sound won't fit in memory
        val long = NapRecorder(
            { Scores(if (scored++ % 62 == 10 && scored <= 10 + 121 * 62) 1f else 0f, 0f) }, // just over 30 s apart
            object : ClipSink {
                override fun save(spec: ClipSpec, pcm: ShortArray) { saved.add(spec) }
                override fun remove(spec: ClipSpec) { removed.add(spec) }
            },
        )
        val sound = ShortArray(7_800) { 1000 }
        repeat(10 + 120 * 62 + 30) { long.hop(sound, false) }
        assertEquals(121, saved.size)
        assertEquals(List(60) { saved[2 * it + 1] }, removed)
    }

    @Test fun loudnessIsInDecibelsFullScale() {
        snoreAt = setOf(0)
        hops(30) { if (it % 2 == 0) 16_384 else -16_384 }
        assertEquals(-6.02f, clips.single().first.loudness, 0.01f)
    }

    @Test fun quietSoundBoostedForRecogniserOnly() {
        snoreAt = setOf(0)
        val quiet: (Int) -> Short = { if (it % 2 == 0) 33 else -33 } // RMS 0.001
        hops(30, sound = quiet)
        assertEquals(0.0318f, heard[0][0], 0.0002f)
        assertEquals(-0.0318f, heard[0][1], 0.0002f)
        assertArrayEquals(ShortArray(160_000) { quiet(it) }, clips.single().second)
    }

    @Test fun middlingSoundBoostedToTenthAndClipped() {
        // one full-scale sample in a quiet piece must not pass 1
        hops(2) { if (it == 0) 32_767 else if (it % 2 == 0) 328 else -328 }
        assertEquals(1f, heard[0][0])
    }

    @Test fun loudSoundNotReduced() {
        hops(2) { 16_384 }
        assertEquals(0.5f, heard[0][0])
    }

    @Test fun heardComesFromSamples() {
        hops(3)
        hops(1, blocked = true)
        assertEquals(4 * 7_800 / 16L, rec.heardMs)
    }
}
