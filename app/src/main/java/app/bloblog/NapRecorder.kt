package app.bloblog

import app.bloblog.SnoreRules.Companion.BOOST_TARGET_RMS
import app.bloblog.SnoreRules.Companion.CLIP
import app.bloblog.SnoreRules.Companion.HELD
import app.bloblog.SnoreRules.Companion.HOP
import app.bloblog.SnoreRules.Companion.MAX_GAIN
import app.bloblog.SnoreRules.Companion.PIECE
import app.bloblog.SnoreRules.Companion.SAMPLE_RATE
import app.bloblog.SnoreRules.Companion.SILENCE_DB
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** [piece] is one piece of sound, -1..1. */
fun interface Recogniser { fun scores(piece: FloatArray): Scores }

interface ClipSink {
    fun save(spec: ClipSpec, pcm: ShortArray)
    fun remove(spec: ClipSpec)
}

/** Takes a nap's sound half a second at a time, holding only the latest few seconds. */
class NapRecorder(private val recogniser: Recogniser, private val sink: ClipSink) {
    private val rules = SnoreRules()
    private val ring = ShortArray(HELD)
    private var heard = 0L // samples, blocked ones included
    private var blockedSamples = 0L
    private var lastBlocked = true // no first half of a piece yet

    val heardMs: Long get() = heard * 1000 / SAMPLE_RATE
    val blockedMs: Long get() = blockedSamples * 1000 / SAMPLE_RATE
    val snoreMs: Long get() = rules.snoreMs

    fun hop(samples: ShortArray, blocked: Boolean) {
        require(samples.size == HOP)
        // a phone call gives silence, not an error
        if (blocked || samples.all { it == 0.toShort() }) {
            act(rules.blocked(heard + HOP)) // before moving on, so clips stop at the block
            heard += HOP
            blockedSamples += HOP
            lastBlocked = true
            return
        }
        for (i in samples.indices) ring[((heard + i) % HELD).toInt()] = samples[i]
        heard += HOP
        if (!lastBlocked) score(heard - PIECE)
        lastBlocked = false
    }

    fun finish() = act(rules.finish())

    private fun score(start: Long) {
        val piece = copy(start, PIECE)
        var sum = 0.0
        for (s in piece) sum += (s / 32768.0) * (s / 32768.0)
        val rms = sqrt(sum / PIECE).toFloat()
        val loudness = max(20 * log10(rms), SILENCE_DB)
        // quiet snores are missed unless boosted; the saved sound stays as recorded
        val gain = (BOOST_TARGET_RMS / rms).coerceIn(1f, MAX_GAIN)
        val boosted = FloatArray(PIECE) { (piece[it] / 32768f * gain).coerceIn(-1f, 1f) }
        act(rules.add(start, recogniser.scores(boosted), loudness))
    }

    private fun copy(from: Long, length: Int) = ShortArray(length) { ring[((from + it) % HELD).toInt()] }

    private fun act(decisions: List<Decision>) = decisions.forEach {
        when (it) {
            is Decision.Save -> {
                it.replaces?.let(sink::remove)
                // shorter if the nap stopped or was blocked first
                sink.save(it.spec, copy(it.spec.from, minOf(CLIP.toLong(), heard - it.spec.from).toInt()))
            }
        }
    }
}
