package app.bloblog

enum class ClipKind { SNORE, OTHER }

class Scores(val snore: Float, val speech: Float)

/** A clip worth keeping. [from] is a sample count from the start of the nap; [loudness] is in dBFS. */
class ClipSpec(val from: Long, val kind: ClipKind, val score: Float, val loudness: Float)

sealed interface Decision {
    class Save(val spec: ClipSpec, val replaces: ClipSpec?) : Decision
    /** A saved snore clip thinned out to make room. */
    class Remove(val spec: ClipSpec) : Decision
}

/**
 * Which pieces of sound are snores, how long the snoring lasted and which clips to keep.
 * Pieces come in time order; blocked ones are left out and reported through [blocked].
 */
class SnoreRules {
    private class Waiting(val piece: Long, val spec: ClipSpec)

    private val speechHeard = ArrayDeque<Pair<Long, Float>>() // piece start to speech score
    private val background = ArrayDeque<Float>()
    private var waitingSnore: ClipSpec? = null
    private var waitingOther: Waiting? = null
    private val others = mutableListOf<ClipSpec>()
    private var snores = mutableListOf<ClipSpec>() // the snore clips still kept

    /** The least samples between the starts of two snore clips; doubles each time they are thinned. */
    var clipGap = CLIP_SPACING
        private set
    private var clearFrom = 0L // clips can't start before the end of the last block
    private var closedSamples = 0L
    private var stretchStart = 0L
    private var stretchEnd: Long? = null

    val snoreMs: Long
        get() = (closedSamples + (stretchEnd?.let { it - stretchStart } ?: 0)) * 1000 / SAMPLE_RATE

    fun add(start: Long, s: Scores, loudness: Float): List<Decision> {
        val out = mutableListOf<Decision>()
        speechHeard.addLast(start to s.speech)
        while (speechHeard.first().first < start - SPEECH_MEMORY) speechHeard.removeFirst()
        // a snore clip waits until every piece that overlaps it has been checked for speech
        waitingSnore?.let { if (start + HOP >= it.from + CLIP) decideSnore(out) }
        waitingOther?.let { if (start - (it.piece + PIECE) >= OTHER_FROM_SNORE) decideOther(out) }

        val from = maxOf(start - LEAD, 0)
        if (s.snore >= SNORE_SCORE) {
            waitingOther = null // if still waiting, it is too near this snore
            count(start)
            val spaced = snores.lastOrNull().let { it == null || from - it.from >= clipGap }
            if (waitingSnore == null && spaced && from >= clearFrom && !speechIn(from)) {
                waitingSnore = ClipSpec(from, ClipKind.SNORE, s.snore, loudness)
            }
        } else if (standsOut(loudness) && from >= clearFrom && !speechIn(from) &&
            stretchEnd.let { it == null || start - it >= OTHER_FROM_SNORE } &&
            waitingOther.let { it == null || loudness > it.spec.loudness }
        ) {
            waitingOther = Waiting(start, ClipSpec(from, ClipKind.OTHER, s.snore, loudness))
        }

        background.addLast(loudness)
        if (background.size > BACKGROUND_PIECES) background.removeFirst()
        return out
    }

    /** Sound is missing up to [to]: waiting clips are decided now, with what came before. */
    fun blocked(to: Long): List<Decision> = finish().also { clearFrom = to }

    fun finish(): List<Decision> = mutableListOf<Decision>().also {
        decideSnore(it)
        decideOther(it)
    }

    private fun count(start: Long) {
        val end = stretchEnd
        if (end == null || start - end > JOIN_GAP) {
            if (end != null) closedSamples += end - stretchStart
            stretchStart = start
        }
        stretchEnd = start + PIECE
    }

    private fun speechIn(from: Long) =
        speechHeard.any { (at, speech) -> speech >= SPEECH_SCORE && at < from + CLIP && at + PIECE > from }

    private fun standsOut(loudness: Float): Boolean {
        if (background.size < BACKGROUND_MIN) return false
        val sorted = background.sorted()
        val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        return loudness >= median + STANDS_OUT_DB
    }

    private fun decideSnore(out: MutableList<Decision>) {
        val spec = waitingSnore ?: return
        waitingSnore = null
        if (speechIn(spec.from)) return
        snores.add(spec)
        if (snores.size > MAX_SNORE_CLIPS) thin(spec, out)
        if (snores.last() === spec) out.add(Decision.Save(spec, null))
    }

    /** Doubles the gap until a clip goes: the earliest stays, then each one too close to the last kept is dropped. */
    private fun thin(new: ClipSpec, out: MutableList<Decision>) {
        val all = snores
        while (snores.size == all.size) {
            clipGap *= 2
            snores = mutableListOf<ClipSpec>().also { kept ->
                for (s in all) if (kept.isEmpty() || s.from - kept.last().from >= clipGap) kept.add(s)
            }
        }
        val kept = snores.toHashSet()
        // the new clip was never saved, so there is nothing to remove
        for (s in all) if (s !== new && s !in kept) out.add(Decision.Remove(s))
    }

    private fun decideOther(out: MutableList<Decision>) {
        val spec = waitingOther?.spec ?: return
        waitingOther = null
        if (speechIn(spec.from)) return
        var replaced: ClipSpec? = null
        if (others.size == MAX_OTHER_CLIPS) {
            val quietest = others.minBy { it.loudness }
            if (spec.loudness <= quietest.loudness) return
            others.remove(quietest)
            replaced = quietest
        }
        others.add(spec)
        out.add(Decision.Save(spec, replaced))
    }

    /** Every number in the design's rules. Times are in samples unless the name says otherwise. */
    companion object {
        const val SAMPLE_RATE = 16_000
        const val PIECE = 15_600
        const val HOP = PIECE / 2
        const val HELD = 15 * SAMPLE_RATE // sound kept in memory
        const val MAX_GAIN = 31.6f // 30 dB
        const val BOOST_TARGET_RMS = 0.1f
        const val SILENCE_DB = -100f

        const val SNORE_SCORE = 0.3f
        const val SPEECH_SCORE = 0.3f
        const val JOIN_GAP = 10L * SAMPLE_RATE

        const val CLIP = 10 * SAMPLE_RATE
        const val LEAD = 2L * SAMPLE_RATE
        const val CLIP_SPACING = 30L * SAMPLE_RATE
        const val MAX_SNORE_CLIPS = 120

        const val MAX_OTHER_CLIPS = 10
        const val OTHER_FROM_SNORE = 10L * SAMPLE_RATE
        const val STANDS_OUT_DB = 10f
        const val BACKGROUND_PIECES = 120
        const val BACKGROUND_MIN = 20

        const val MAX_CLIP_BYTES = 200_000_000L
        const val MIN_FREE_BYTES = 500_000_000L
        const val MAX_NAP_MS = 12L * 60 * 60 * 1000
        const val MIN_NAP_MS = 60_000L

        private const val SPEECH_MEMORY = 20L * SAMPLE_RATE // longer than any clip waits
    }
}
