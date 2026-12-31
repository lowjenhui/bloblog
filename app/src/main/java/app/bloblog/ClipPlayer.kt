package app.bloblog

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private const val PEAK_DBFS = -3f
private const val MAX_BOOST_DB = 40f

/** Raises quiet sound so its peak is at [PEAK_DBFS], by at most [MAX_BOOST_DB]. Louder sound is left as it is. */
internal fun boost(pcm: ShortArray): ShortArray {
    val peak = pcm.maxOfOrNull { abs(it.toInt()) } ?: 0
    if (peak == 0) return pcm
    val target = 32768f * 10f.pow(PEAK_DBFS / 20)
    val gain = (target / peak).coerceIn(1f, 10f.pow(MAX_BOOST_DB / 20))
    if (gain == 1f) return pcm
    return ShortArray(pcm.size) { (pcm[it] * gain).roundToInt().coerceIn(-32768, 32767).toShort() }
}

/** Starts playing at once; closing stops it. */
private fun trackOutput(pcm: ShortArray): Closeable {
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(SnoreRules.SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
        .build()
    try {
        check(track.write(pcm, 0, pcm.size) == pcm.size) { "Clip not written" }
        track.play()
    } catch (e: Exception) {
        track.release()
        throw e
    }
    return Closeable {
        runCatching { track.stop() }
        track.release()
    }
}

/** Plays one clip at a time. Call from the main thread; [onChange] runs whenever [playing] changes. */
class ClipPlayer(
    private val scope: CoroutineScope,
    private val load: (SnoreClip) -> ShortArray?,
    private val onMissing: () -> Unit,
    private val onChange: () -> Unit,
) {
    /** The clip being played, or about to be. */
    var playing: Long? = null
        private set
    private var job: Job? = null
    private var output: Closeable? = null
    private val handler = Handler(Looper.getMainLooper())
    private val ended = Runnable { stop() }

    /** Plays [clip], or stops it if it is the one playing. */
    fun toggle(clip: SnoreClip) {
        val again = playing == clip.id
        stop()
        if (again) return
        playing = clip.id
        onChange()
        job = scope.launch {
            val pcm = withContext(io) { load(clip)?.takeIf { it.isNotEmpty() }?.let(::boost) }
            if (pcm == null) {
                stop()
                onMissing()
                return@launch
            }
            try {
                output = newOutput(pcm)
                handler.postDelayed(ended, pcm.size * 1000L / SnoreRules.SAMPLE_RATE + 300) // and a moment to drain
            } catch (e: Exception) {
                Log.w("Bloblog", "Clip not played", e)
                stop()
            }
        }
    }

    fun stop() {
        if (playing == null) return
        playing = null
        job?.cancel()
        handler.removeCallbacks(ended)
        runCatching { output?.close() }
        output = null
        onChange()
    }

    internal companion object {
        var newOutput: (ShortArray) -> Closeable = ::trackOutput
        var io: CoroutineDispatcher = Dispatchers.IO
    }
}
