package app.bloblog

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.Closeable

/** [read] fills [into] with the next sound, or returns false: the microphone failed. */
interface Mic : Closeable {
    fun read(into: ShortArray): Boolean
    val silenced: Boolean
}

/** Why the last start or stop kept nothing. */
enum class Problem { TOO_SHORT, NO_MICROPHONE }

/** Calls [read] with the place and room left until [into] is full. Zero or an error code means failure. */
internal inline fun fillHop(into: ShortArray, read: (offset: Int, size: Int) -> Int): Boolean {
    var filled = 0
    while (filled < into.size) {
        val n = read(filled, into.size - filled)
        if (n <= 0) return false
        filled += n
    }
    return true
}

@SuppressLint("MissingPermission") // refused: the constructor throws, and the service says it has no microphone
private class DeviceMic : Mic {
    private val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, // no automatic level changes
        SnoreRules.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(
            AudioRecord.getMinBufferSize(SnoreRules.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            2 * SnoreRules.SAMPLE_RATE * Short.SIZE_BYTES, // 2 s
        ),
    )

    @Volatile override var silenced = false
        private set

    // Android gives a silenced app zeros rather than an error, e.g. during a call
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            silenced = configs.any { it.clientAudioSessionId == record.audioSessionId && it.isClientSilenced }
        }
    }

    init {
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone not opened" }
            record.registerAudioRecordingCallback({ it.run() }, callback)
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone not recording" }
            silenced = record.activeRecordingConfiguration?.isClientSilenced == true
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    override fun read(into: ShortArray) = fillHop(into) { offset, size -> record.read(into, offset, size) }

    override fun close() {
        runCatching { record.unregisterAudioRecordingCallback(callback) }
        runCatching { record.stop() }
        record.release()
    }
}

/**
 * Records one nap while showing a notification. One thread reads and scores; starting and ending
 * happen on the main thread, so [runningNap] never disagrees with what the screens see.
 */
class SnoreService : Service() {
    private class Session(val napId: Long, val startedAt: Long, val wakeLock: PowerManager.WakeLock) {
        @Volatile var stop: NapEnd? = null // set to ask the thread to end
    }

    private var session: Session? = null
    private var lastStartId = 0
    private var destroyed = false
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            session.let { if (it == null) stopSelfResult(startId) else it.stop = NapEnd.STOPPED }
        } else {
            begin(intent)
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent?) {
        // every start of a foreground service has to show the notification, even one that is ignored
        val shown = runCatching {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }.onFailure { Log.w(TAG, "Not allowed to record", it) }.isSuccess
        if (session != null) return
        // another instance's thread is still saving its nap
        if (runningNap != null) return end()
        problem = null
        if (!shown || intent == null) {
            problem = Problem.NO_MICROPHONE
            return end()
        }
        var lock: PowerManager.WakeLock? = null
        try {
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bloblog:nap")
            lock.setReferenceCounted(false)
            lock.acquire(SnoreRules.MAX_NAP_MS + 5 * 60_000)
            val now = System.currentTimeMillis()
            val s = Session(Db.get(this).startNap(intent.getLongExtra(EXTRA_WHO, BOTH), now), now, lock)
            session = s
            runningNap = s.napId
            Bedtime.dismiss(this)
            SnoreTile.refresh(this)
            worker = Thread({ record(s) }, "nap").also { it.start() }
        } catch (e: Exception) {
            Log.w(TAG, "Nap not started", e)
            lock?.release()
            session = null
            runningNap = null
            SnoreTile.refresh(this)
            problem = Problem.NO_MICROPHONE
            end()
        }
    }

    private fun end() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId) // stays if a newer start is on its way
    }

    /** The recording thread, from opening the microphone to the saved nap. */
    private fun record(s: Session) {
        val app = applicationContext
        val db = Db.get(app)
        val store = ClipStore(app, db)
        val clipIds = HashMap<ClipSpec, Long>()
        var mic: Mic? = null
        var recogniser: Recogniser? = null
        var recorder: NapRecorder? = null
        var failed = false
        var reason = NapEnd.INTERRUPTED
        try {
            val scorer = newRecogniser(app).also { recogniser = it }
            val source = newMic(app).also { mic = it }
            val nap = NapRecorder(
                scorer,
                object : ClipSink {
                    override fun save(spec: ClipSpec, pcm: ShortArray) {
                        store.save(s.napId, s.startedAt, spec, pcm)?.let { clipIds[spec] = it }
                    }

                    override fun remove(spec: ClipSpec) {
                        clipIds.remove(spec)?.let(store::remove)
                    }
                },
            ).also { recorder = it }
            val hop = ShortArray(SnoreRules.HOP)
            var nextSave = SAVE_EVERY_MS
            while (true) {
                val asked = s.stop
                if (asked != null) {
                    reason = asked
                    break
                }
                if (!source.read(hop)) {
                    failed = true
                    break
                }
                nap.hop(hop, source.silenced)
                if (nap.heardMs >= SnoreRules.MAX_NAP_MS) {
                    reason = NapEnd.LIMIT
                    break
                }
                if (nap.heardMs >= nextSave) {
                    db.updateNap(s.napId, nap.heardMs, nap.snoreMs, nap.blockedMs, null)
                    nextSave += SAVE_EVERY_MS
                }
            }
        } catch (e: Throwable) { // a missing native library is an Error
            Log.w(TAG, "Recording failed", e)
            failed = true
            reason = NapEnd.INTERRUPTED
        } finally {
            runCatching { mic?.close() }.onFailure { Log.w(TAG, "Microphone not closed", it) }
            runCatching { (recogniser as? Closeable)?.close() }.onFailure { Log.w(TAG, "Recogniser not closed", it) }
            var why: Problem? = null
            try {
                recorder?.finish()
                val heard = recorder?.heardMs ?: 0
                val snore = recorder?.snoreMs ?: 0
                val blocked = recorder?.blockedMs ?: 0
                val clips = db.clips(s.napId)
                val snores = clips.filter { it.kind == ClipKind.SNORE }.map { it.score } // saved clips only
                Log.i(TAG, "Nap $reason: ${heard / 1000} s, snoring %.1f min, ".format(snore / 60_000.0) +
                    "${snores.size} snore and ${clips.size - snores.size} other clips, " +
                    "blocked ${blocked / 1000} s, snore scores ${snores.minOrNull()} to ${snores.maxOrNull()}")
                if (heard < SnoreRules.MIN_NAP_MS) {
                    store.deleteNap(s.napId)
                    why = if (failed) Problem.NO_MICROPHONE else Problem.TOO_SHORT
                } else {
                    db.updateNap(s.napId, heard, snore, blocked, reason)
                }
            } catch (e: Exception) { // the screens close an unfinished nap at its last save
                Log.w(TAG, "Nap not saved", e)
            } finally {
                runCatching { s.wakeLock.release() } // throws if the timeout got there first
                main.post {
                    problem = why
                    runningNap = null
                    session = null
                    SnoreTile.refresh(app)
                    if (!destroyed) end()
                }
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        // not waited for: the thread saves the nap and lets go of the microphone by itself
        session?.let { if (it.stop == null) it.stop = NapEnd.INTERRUPTED }
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Snoring", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, SnoreService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        // one Snoring screen, however often the notification is tapped
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, SnoreActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentIntent(open)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Listening for snores")
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) // never recording unseen
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "Bloblog"
        private const val CHANNEL = "snoring"
        private const val NOTIFICATION_ID = Int.MAX_VALUE // weigh-in notifications use reading ids
        private const val SAVE_EVERY_MS = 60_000L
        internal const val EXTRA_WHO = "who"
        internal const val ACTION_STOP = "app.bloblog.STOP_NAP"

        /** The recording nap, or null. */
        @Volatile var runningNap: Long? = null

        /** Why the last start or stop kept nothing; the screen shows and clears it. */
        @Volatile var problem: Problem? = null

        /** Call from a screen, with the microphone already allowed. [who] is a person's id, or [BOTH]. */
        fun start(c: Context, who: Long) {
            c.startForegroundService(Intent(c, SnoreService::class.java).putExtra(EXTRA_WHO, who))
        }

        fun stop(c: Context) {
            if (runningNap == null) return
            c.startService(Intent(c, SnoreService::class.java).setAction(ACTION_STOP))
        }

        internal var newMic: (Context) -> Mic = { DeviceMic() }
        internal var newRecogniser: (Context) -> Recogniser = ::YamnetRecogniser
        @Volatile internal var worker: Thread? = null // for tests to wait on
    }
}
