package app.bloblog

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val HOP = SnoreRules.HOP

/** Hops held until the test lets them go, so it can look at a recording partway. */
private class Gate(val hop: Int) {
    val reached = CountDownLatch(1)
    val open = CountDownLatch(1)
}

private class FakeMic : Mic {
    @Volatile var hops = 0
    var failAt = Int.MAX_VALUE
    var silencedHops = IntRange.EMPTY
    var amplitude: (Int) -> Int = { 1000 }
    val gates = mutableListOf<Gate>()
    @Volatile var closed = false

    fun gate(hop: Int) = Gate(hop).also { gates.add(it) }

    override fun read(into: ShortArray): Boolean {
        gates.firstOrNull { it.hop == hops }?.let { it.reached.countDown(); it.open.await(20, TimeUnit.SECONDS) }
        if (hops == failAt) return false
        val a = amplitude(hops)
        for (i in into.indices) into[i] = (if (i % 2 == 0) a else -a).toShort()
        hops++
        return true
    }

    override val silenced get() = hops - 1 in silencedHops
    override fun close() { closed = true }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnoreServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: Db
    private lateinit var mic: FakeMic
    private var snoreAt = setOf<Int>()
    private var scored = 0
    private var scoringFailsAt = Int.MAX_VALUE
    private var recogniserClosed = false
    private val realMic = SnoreService.newMic
    private val realRecogniser = SnoreService.newRecogniser
    private var startId = 0

    private inner class FakeRecogniser : Recogniser, java.io.Closeable {
        override fun scores(piece: FloatArray): Scores {
            if (scored == scoringFailsAt) throw IllegalStateException("scoring failed")
            return Scores(if (scored++ in snoreAt) 0.9f else 0f, 0f)
        }
        override fun close() { recogniserClosed = true }
    }

    @Before fun fresh() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db"); File(context.filesDir, "snores").deleteRecursively()
        db = Db.get(context)
        mic = FakeMic()
        SnoreService.newMic = { mic }
        SnoreService.newRecogniser = { FakeRecogniser() }
        SnoreService.runningNap = null
        SnoreService.problem = null
        ShadowPowerManager.reset()
    }

    @After fun restore() {
        mic.gates.forEach { it.open.countDown() }
        finish()
        SnoreService.newMic = realMic
        SnoreService.newRecogniser = realRecogniser
    }

    private fun startIntent(who: Long) = Intent(context, SnoreService::class.java).putExtra(SnoreService.EXTRA_WHO, who)
    private fun stopIntent() = Intent(context, SnoreService::class.java).setAction(SnoreService.ACTION_STOP)

    private fun start(who: Long = 1): ServiceController<SnoreService> =
        Robolectric.buildService(SnoreService::class.java).create().also { it.command(startIntent(who)) }

    private fun ServiceController<SnoreService>.command(intent: Intent) = get().onStartCommand(intent, 0, ++startId)

    private fun Gate.await() = assertTrue("recording never reached hop $hop", reached.await(20, TimeUnit.SECONDS))

    /** Waits for the recording thread, then runs what it handed back to the main thread. */
    private fun finish() {
        SnoreService.worker?.let { it.join(120_000); assertFalse("recording thread still running", it.isAlive) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun stopAt(gate: Gate, service: ServiceController<SnoreService>) {
        gate.await()
        service.command(stopIntent())
        gate.open.countDown()
        finish()
    }

    private fun wakeLock(): PowerManager.WakeLock = ShadowPowerManager.getLatestWakeLock()
    private fun ms(hops: Int) = hops * HOP * 1000L / SnoreRules.SAMPLE_RATE
    private val Nap.length get() = endedAt - startedAt

    private fun assertOver(service: ServiceController<SnoreService>) {
        assertNull(SnoreService.runningNap)
        assertFalse(wakeLock().isHeld)
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test fun recordsAndSavesNap() {
        snoreAt = setOf(10)
        val gate = mic.gate(200)
        val before = System.currentTimeMillis()
        val service = start(who = BOTH)
        val id = SnoreService.runningNap!!
        assertEquals(id, db.naps().single().id)
        gate.await()
        assertTrue(wakeLock().isHeld)
        stopAt(gate, service)

        val nap = db.naps().single()
        assertEquals(BOTH, nap.who)
        assertTrue(nap.startedAt >= before)
        assertEquals(NapEnd.STOPPED, nap.end)
        assertEquals(ms(201), nap.length)
        assertEquals(975L, nap.snoreMs)
        assertEquals(0L, nap.blockedMs)
        val clip = db.clips(id).single()
        assertEquals(SnoreRules.CLIP, ClipStore(context, db).read(clip)!!.size)
        assertNull(SnoreService.problem)
        assertTrue(mic.closed)
        assertTrue(recogniserClosed)
        assertOver(service)
    }

    @Test fun stopMidSnoreKeepsTheShortClip() {
        snoreAt = setOf(150)
        val gate = mic.gate(153)
        stopAt(gate, start())
        val clip = db.clips(db.naps().single().id).single()
        val from = 150 * HOP - SnoreRules.LEAD.toInt()
        assertEquals(154 * HOP - from, ClipStore(context, db).read(clip)!!.size)
    }

    @Test fun replacedClipLeavesTheStore() {
        // eleven sounds, each louder than the last: only ten are kept
        mic.amplitude = { hop -> if (hop >= 30 && (hop - 30) % 32 < 2) 2000 + (hop - 30) / 32 * 500 else 100 }
        val gate = mic.gate(30 + 11 * 32)
        stopAt(gate, start())
        val id = db.naps().single().id
        assertEquals(10, db.clips(id).size)
        assertEquals(10, File(context.filesDir, "snores/$id").listFiles()!!.size)
        assertEquals(0, db.naps().single().clipsDeleted)
    }

    @Test fun thinningAClipThatWasNotSaved() {
        snoreAt = List(121) { 10 + it * 62 }.toSet() // just over 30 s apart
        fun from(k: Int) = (10L + k * 62) * HOP - SnoreRules.LEAD
        // a folder in the second clip's place, so it can't be saved; id 1 is the first nap's
        assertTrue(File(context.filesDir, "snores/1/${from(1)}.wav/x").mkdirs())
        val before = mic.gate(1_000)
        val after = mic.gate(10 + 120 * 62 + 30)
        val service = start()
        before.await()
        val id = SnoreService.runningNap!!
        assertEquals(1L, id)
        // the fourth is already gone, as when the space limit took it
        val store = ClipStore(context, db)
        store.remove(db.clips(id).single { it.file.endsWith("/${from(3)}.wav") }.id)
        before.open.countDown()
        stopAt(after, service)

        assertEquals(NapEnd.STOPPED, db.naps().single().end)
        assertEquals(List(61) { "snores/$id/${from(2 * it)}.wav" }, db.clips(id).map { it.file })
        assertEquals(61, File(context.filesDir, "snores/$id").listFiles()!!.count { it.isFile })
        assertOver(service)
    }

    @Test fun secondStartIgnored() {
        val gate = mic.gate(200)
        val service = start(who = 1)
        val id = SnoreService.runningNap
        gate.await()
        service.command(startIntent(2))
        assertEquals(id, SnoreService.runningNap)
        assertEquals(1L, db.naps().single().who)
        assertFalse(shadowOf(service.get()).isStoppedBySelf)
        stopAt(gate, service)
        assertEquals(1, db.naps().size)
        assertEquals(ms(201), db.naps().single().length)
    }

    @Test fun stopsAtTwelveHours() {
        val service = start()
        finish()
        val nap = db.naps().single()
        assertEquals(NapEnd.LIMIT, nap.end)
        assertEquals(12L * 60 * 60 * 1000, SnoreRules.MAX_NAP_MS)
        assertTrue(nap.length >= SnoreRules.MAX_NAP_MS)
        assertTrue(nap.length < SnoreRules.MAX_NAP_MS + 500)
        assertOver(service)
    }

    @Test fun failedMicEndsAsInterrupted() {
        mic.failAt = 200
        val service = start()
        finish()
        val nap = db.naps().single()
        assertEquals(NapEnd.INTERRUPTED, nap.end)
        assertEquals(ms(200), nap.length)
        assertNull(SnoreService.problem)
        assertOver(service)
    }

    @Test fun failedScoringEndsAsInterrupted() {
        scoringFailsAt = 150
        val service = start()
        finish()
        assertEquals(NapEnd.INTERRUPTED, db.naps().single().end)
        assertTrue(db.naps().single().length >= SnoreRules.MIN_NAP_MS)
        assertOver(service)
    }

    @Test fun shortNapDeleted() {
        snoreAt = setOf(10)
        val gate = mic.gate(100)
        val service = start()
        val id = SnoreService.runningNap!!
        stopAt(gate, service)
        assertTrue(db.naps().isEmpty())
        assertTrue(db.clips(id).isEmpty())
        assertFalse(File(context.filesDir, "snores/$id").exists())
        assertEquals(Problem.TOO_SHORT, SnoreService.problem)
        assertOver(service)
    }

    @Test fun justUnderOneMinuteIsDeleted() {
        stopAt(mic.gate(122), start())
        assertTrue(db.naps().isEmpty())
        assertEquals(Problem.TOO_SHORT, SnoreService.problem)
    }

    @Test fun justOverOneMinuteIsKept() {
        // 124 hops are the first past a minute; stopping during the last one still finishes it
        stopAt(mic.gate(123), start())
        assertEquals(ms(124), db.naps().single().length)
    }

    @Test fun shortNapWithFailedMic() = endsWithNoNap { mic.failAt = 50 }
    @Test fun micThatWontOpen() = endsWithNoNap { SnoreService.newMic = { throw IllegalStateException("busy") } }
    @Test fun recogniserThatWontOpen() = endsWithNoNap { SnoreService.newRecogniser = { throw UnsatisfiedLinkError("no engine") } }

    private fun endsWithNoNap(breakIt: () -> Unit) {
        breakIt()
        val service = start()
        finish()
        assertTrue(db.naps().isEmpty())
        assertEquals(Problem.NO_MICROPHONE, SnoreService.problem)
        assertOver(service)
    }

    @Test fun refusedForegroundStartKeepsNothing() {
        val service = Robolectric.buildService(SnoreService::class.java).create()
        shadowOf(service.get()).setThrowInStartForeground(SecurityException("no microphone permission"))
        service.command(startIntent(1))
        finish()
        assertTrue(db.naps().isEmpty())
        assertNull(SnoreService.runningNap)
        assertEquals(Problem.NO_MICROPHONE, SnoreService.problem)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertEquals(0, mic.hops)
    }

    @Test fun destroyedServiceEndsAsInterrupted() {
        val gate = mic.gate(200)
        val service = start()
        gate.await()
        service.destroy() // returns while the recording thread is still in a read
        assertNotNull(SnoreService.runningNap)
        gate.open.countDown()
        finish()
        assertEquals(NapEnd.INTERRUPTED, db.naps().single().end)
        assertNull(SnoreService.runningNap)
        assertFalse(wakeLock().isHeld)
    }

    @Test fun silencedMicCountsAsBlocked() {
        mic.silencedHops = 50 until 70
        val gate = mic.gate(200)
        stopAt(gate, start())
        assertEquals(ms(20), db.naps().single().blockedMs)
    }

    @Test fun savesEveryMinute() {
        val first = mic.gate(130)
        val second = mic.gate(250)
        val service = start()
        first.await()
        db.naps().single().let { assertEquals(ms(124), it.length); assertNull(it.end) }
        first.open.countDown()
        second.await()
        db.naps().single().let { assertEquals(ms(247), it.length); assertNull(it.end) }
        stopAt(second, service)
    }

    @Test fun wakeLockReleasedOnEveryEnding() {
        val endings: List<() -> Unit> = listOf(
            { stopAt(mic.gate(200), start()) },
            { stopAt(mic.gate(10), start()) },
            { mic.failAt = 200; start(); finish() },
            { scoringFailsAt = scored; start(); finish() },
            { SnoreService.newMic = { throw IllegalStateException() }; start(); finish() },
            { start(); finish() }, // twelve hours
        )
        for (ending in endings) {
            mic = FakeMic(); SnoreService.newMic = { mic }; scoringFailsAt = Int.MAX_VALUE
            ShadowPowerManager.reset()
            ending()
            assertFalse(wakeLock().isHeld)
            assertNull(SnoreService.runningNap)
        }
    }

    @Test fun notificationHasStop() {
        val gate = mic.gate(1)
        val service = start()
        val shadow = shadowOf(service.get())
        val n = shadow.lastForegroundNotification
        assertEquals("Listening for snores", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(n.channelId)
        assertEquals("snoring", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        val stop = n.actions.single()
        assertEquals("Stop", stop.title.toString())
        val sent = shadowOf(stop.actionIntent)
        assertTrue(sent.isService)
        assertEquals(SnoreService.ACTION_STOP, sent.savedIntent.action)
        assertEquals(SnoreService::class.java.name, sent.savedIntent.component!!.className)
        stopAt(gate, service)
    }

    @Test fun startAndStopGoThroughTheService() {
        val app = shadowOf(context as Application)
        SnoreService.stop(context) // nothing recording
        assertNull(app.nextStartedService)
        SnoreService.start(context, 2)
        assertEquals(2L, app.nextStartedService.getLongExtra(SnoreService.EXTRA_WHO, -1))
        SnoreService.runningNap = 1
        SnoreService.stop(context)
        assertEquals(SnoreService.ACTION_STOP, app.nextStartedService.action)
        SnoreService.runningNap = null
    }

    @Test fun strayStopJustStopsTheService() {
        val service = Robolectric.buildService(SnoreService::class.java).create()
        service.command(stopIntent())
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(db.naps().isEmpty())
        assertNull(SnoreService.problem)
    }

    @Test fun hopIsFilledFromShortReads() {
        val into = ShortArray(10)
        val asked = mutableListOf<Pair<Int, Int>>()
        assertTrue(fillHop(into) { offset, size -> asked.add(offset to size); minOf(4, size) })
        assertEquals(listOf(0 to 10, 4 to 6, 8 to 2), asked)
        var reads = 0
        assertFalse(fillHop(into) { _, _ -> if (reads++ == 0) 4 else -6 }) // an error code
        assertFalse(fillHop(into) { _, _ -> 0 })
    }

    @Test fun manifestDeclaresMicrophoneType() {
        val service = context.packageManager.getServiceInfo(ComponentName(context, SnoreService::class.java), 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
        assertFalse(service.exported)
        val asked = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toList()
        assertTrue(asked.containsAll(listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_MICROPHONE, Manifest.permission.WAKE_LOCK)))
    }
}
