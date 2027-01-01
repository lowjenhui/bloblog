package app.bloblog

import android.Manifest
import android.app.Application
import android.app.Notification
import java.time.LocalTime
import org.robolectric.util.ReflectionHelpers
import org.junit.Assert.assertSame
import android.content.DialogInterface
import android.app.TimePickerDialog
import android.app.StatusBarManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.Duration
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnoreActivityTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: Db
    private val realAdd = SnoreTile.requestAdd
    private val sdk = android.os.Build.VERSION.SDK_INT
    private val at = LocalDateTime.of(2026, 12, 31, 14, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Before fun fresh() {
        Db.resetForTests(); app.deleteDatabase("bloblog.db")
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        db = Db.get(app)
        db.addPerson("Alex", 7000, isMe = true)
        SnoreService.runningNap = null
        SnoreService.problem = null
        ShadowDialog.reset()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @After fun clean() {
        SnoreTile.requestAdd = realAdd
        ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", sdk)
        SnoreService.runningNap = null
        SnoreService.problem = null
    }

    private fun two() { db.addPerson("Sam Lee", 6000, isMe = false); ModePrefs.set(app, PeopleMode.DUO) }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun open(start: Boolean = false): ActivityController<SnoreActivity> {
        val intent = Intent(app, SnoreActivity::class.java)
        if (start) intent.putExtra(SnoreActivity.EXTRA_START, true)
        return Robolectric.buildActivity(SnoreActivity::class.java, intent).setup().also { idle() }
    }

    private fun views(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList()
        else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun ActivityController<SnoreActivity>.texts() = views(get().window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun ActivityController<SnoreActivity>.tap(label: String) {
        var v: View = views(get().window.decorView).first { it is TextView && it.text.toString() == label }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick(); idle()
    }

    private val dialog get() = ShadowDialog.getLatestDialog() as? AlertDialog
    private fun showing() = ShadowDialog.getShownDialogs().filter { it.isShowing }
    private fun dialogTexts() = views(dialog!!.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun dialogTap(label: String) {
        views(dialog!!.window!!.decorView).first { it is TextView && it.text.toString() == label }.performClick(); idle()
    }

    private fun started(): List<Intent> = generateSequence { shadowOf(app).nextStartedService }.toList()
    private fun whoStarted() = started().map { it.getLongExtra(SnoreService.EXTRA_WHO, -1) }

    private fun nap(who: Long = 1, start: Long = at, length: Long = 65 * 60_000L, snore: Long = 14 * 60_000L, end: NapEnd? = NapEnd.STOPPED): Long =
        db.startNap(who, start).also { db.updateNap(it, length, snore, 0, end) }

    private fun hhmm(ms: Long) = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    @Test fun textsForLengths() {
        assertEquals("0 min", minText(0))
        assertEquals("under 1 min", minText(1_000))
        assertEquals("under 1 min", minText(59_000))
        assertEquals("1 min", minText(60_000))
        assertEquals("59 min", minText(59 * 60_000L + 59_000))
        assertEquals("0 min", lengthText(59_000))
        assertEquals("1 min", lengthText(60_000))
        assertEquals("59 min", lengthText(59 * 60_000L + 59_000))
        assertEquals("1 h 00 min", lengthText(60 * 60_000L))
        assertEquals("1 h 05 min", lengthText(65 * 60_000L))
    }

    @Test fun snoringOverAnHour() {
        assertEquals("59 min", minText(59 * 60_000L + 59_999))
        assertEquals("1 h 00 min", minText(60 * 60_000L))
        assertEquals("1 h 35 min", minText(95 * 60_000L + 59_000))
        nap(length = 8 * 60 * 60_000L, snore = 95 * 60_000L)
        val c = open()
        assertTrue("Snoring 1 h 35 min" in c.texts())
        SnoreService.runningNap = nap(start = System.currentTimeMillis() - 2 * 60 * 60_000 - 5_000, length = 0, snore = 65 * 60_000L, end = null)
        idle(500)
        assertTrue("2 h 00 min · 1 h 05 min snoring" in c.texts())
    }

    @Test fun startAsksThenRecords() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val c = open()
        c.tap("Record snoring")
        assertTrue("Blob-log listens for snores while you sleep. It keeps short clips on this phone and throws the rest away. Make sure anyone sleeping near you is happy with that." in dialogTexts())
        assertNull(shadowOf(c.get()).lastRequestedPermission)
        c.tap("Record snoring") // a second tap adds no second dialog
        assertEquals(1, showing().size)
        dialogTap("Continue")
        val asked = shadowOf(c.get()).lastRequestedPermission
        assertEquals(Manifest.permission.RECORD_AUDIO, asked.requestedPermissions.single())
        assertTrue(started().isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        c.get().onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_GRANTED))
        idle()
        assertEquals(listOf(1L), whoStarted())
        c.tap("Record snoring") // still starting
        assertTrue(started().isEmpty())
    }

    @Test fun cancelFirstUseAsksNothing() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val c = open()
        c.tap("Record snoring")
        dialogTap("Cancel")
        assertNull(shadowOf(c.get()).lastRequestedPermission)
        assertTrue(started().isEmpty())
    }

    @Test fun twoPeopleAskWho() {
        two()
        val c = open()
        c.tap("Record snoring")
        c.tap("Record snoring")
        assertEquals(1, showing().size)
        val texts = dialogTexts()
        assertTrue(texts.containsAll(listOf("Who's sleeping?", "Alex", "Sam Lee", "Both of us", "Cancel")))
        assertTrue(started().isEmpty())
        dialogTap("Sam Lee")
        assertEquals(listOf(db.people()[1].id), whoStarted())
        assertTrue(showing().isEmpty())
    }

    @Test fun bothOfUs() {
        two()
        val c = open(start = true)
        dialogTap("Both of us")
        assertEquals(listOf(BOTH), whoStarted())
    }

    @Test fun cancelWhoRecordsNothing() {
        two()
        val c = open()
        c.tap("Record snoring")
        dialogTap("Cancel")
        assertTrue(started().isEmpty())
        c.tap("Record snoring") // can try again
        assertEquals(1, showing().size)
    }

    @Test fun justMeDoesNotAsk() {
        db.addPerson("Sam Lee", 6000, isMe = false); ModePrefs.set(app, PeopleMode.SOLO)
        val c = open()
        c.tap("Record snoring")
        assertTrue(showing().isEmpty())
        assertEquals(listOf(1L), whoStarted())
    }

    @Test fun refusalOffersSettings() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val c = open(start = true)
        dialogTap("Continue")
        val asked = shadowOf(c.get()).lastRequestedPermission
        c.get().onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        idle()
        assertTrue("Blob-log can't listen without the microphone." in dialogTexts())
        dialogTap("Open settings")
        val opened = shadowOf(c.get()).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package:app.bloblog", opened.dataString)
        assertTrue(started().isEmpty())
    }

    @Test fun rotationStartsOneNap() {
        val c = open(start = true)
        c.recreate(); idle()
        c.tap("Record snoring") // still starting
        assertEquals(1, started().size)
    }

    @Test fun rotationWhileAskingStartsNothingTwice() {
        two()
        val c = open(start = true)
        c.recreate(); idle()
        assertTrue(showing().isEmpty())
        assertTrue(started().isEmpty())
    }

    @Test fun recordingShowsStopAndMinutes() {
        val c = open()
        c.tap("Record snoring")
        started()
        val id = nap(start = System.currentTimeMillis() - 23 * 60_000 - 5_000, length = 23 * 60_000L, snore = 6 * 60_000L, end = null)
        SnoreService.runningNap = id
        idle(500) // followed quickly, not at the 5 s refresh
        assertTrue(c.texts().containsAll(listOf("Listening for snores", "Stop", "23 min · 6 min snoring", "Leave your phone near the bed, plugged in.")))
        assertFalse("Record snoring" in c.texts())
        db.updateNap(id, 24 * 60_000L, 8 * 60_000L, 0, null)
        idle(5_000)
        assertTrue("23 min · 8 min snoring" in c.texts())
        c.tap("Stop")
        assertEquals(SnoreService.ACTION_STOP, started().single().action)
        db.updateNap(id, 23 * 60_000L, 8 * 60_000L, 0, NapEnd.STOPPED)
        SnoreService.runningNap = null
        idle(500)
        assertTrue("Record snoring" in c.texts())
        assertFalse("Stop" in c.texts())
    }

    @Test fun noNaps() {
        assertTrue("Record a nap or a night to hear if you snore." in open().texts())
    }

    @Test fun napsNewestFirst() {
        two()
        nap(start = at - 86_400_000, who = 2, snore = 30_000)
        val newest = nap(start = at, who = 1)
        nap(start = at - 2 * 86_400_000, who = BOTH, snore = 0)
        val c = open()
        val rows = c.texts().filter { it.startsWith("Thu 31") || it.startsWith("Wed 30") || it.startsWith("Tue 29") || "Snoring " in it }
        assertEquals(listOf(
            "Thu 31 Dec · 14:10 · 1 h 05 min", "Alex · Snoring 14 min",
            "Wed 30 Dec · 14:10 · 1 h 05 min", "Sam Lee · Snoring under 1 min",
            "Tue 29 Dec · 14:10 · 1 h 05 min", "Both of us · Snoring 0 min",
        ), rows)
        c.tap("Alex · Snoring 14 min")
        val opened = shadowOf(c.get()).nextStartedActivity
        assertEquals(NapActivity::class.java.name, opened.component!!.className)
        assertEquals(newest, opened.getLongExtra(NapActivity.EXTRA_NAP_ID, 0))
    }

    @Test fun justMeListHasNoNamesAndToleratesMissingPeople() {
        nap(who = 99)
        assertTrue("Snoring 14 min" in open().texts())
        two()
        assertTrue("Snoring 14 min" in open().texts())
    }

    @Test fun staleNapReadsStoppedEarly() {
        val kept = nap(length = 38 * 60_000L, end = null)
        val short = nap(start = at + 1, length = 0, end = null)
        val c = open()
        assertTrue("Stopped early at ${hhmm(at + 38 * 60_000L)}" in c.texts())
        assertEquals(listOf(kept), db.naps().map { it.id })
        assertFalse(short in db.naps().map { it.id })
    }

    @Test fun limitIsSaid() {
        nap(end = NapEnd.LIMIT)
        assertTrue("Stopped after 12 hours." in open().texts())
    }

    @Test fun recordingNapIsLeftOpen() {
        val id = nap(length = 0, end = null)
        SnoreService.runningNap = id
        open()
        assertNull(db.naps().single().end)
    }

    @Test fun problemsShownOnce() {
        SnoreService.problem = Problem.TOO_SHORT
        val c = open()
        assertEquals("Too short to keep.", c.get().rows.lastMessage)
        assertNull(SnoreService.problem)
        SnoreService.problem = Problem.NO_MICROPHONE
        idle(500)
        assertEquals("Couldn't use the microphone. Try again.", c.get().rows.lastMessage)
        assertNull(SnoreService.problem)
    }

    @Test fun notificationOpensTheScreen() {
        val realMic = SnoreService.newMic
        SnoreService.newMic = { throw IllegalStateException("no microphone here") }
        val service = Robolectric.buildService(SnoreService::class.java).create()
        service.get().onStartCommand(Intent(app, SnoreService::class.java).putExtra(SnoreService.EXTRA_WHO, 1L), 0, 1)
        val n: Notification = shadowOf(service.get()).lastForegroundNotification // up until the main thread hears it failed
        SnoreService.worker!!.join(20_000)
        idle()
        SnoreService.newMic = realMic
        val intent = shadowOf(n.contentIntent).savedIntent
        assertEquals(SnoreActivity::class.java.name, intent.component!!.className)
        val flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(flags, intent.flags and flags)
    }

    private fun ActivityController<SnoreActivity>.tileTap() {
        pause().newIntent(SnoreActivity.startIntent(app)).resume(); idle() // as Android delivers it
    }

    @Test fun startWhileScreenIsOpen() {
        val c = open()
        assertTrue(started().isEmpty())
        c.tileTap()
        assertEquals(listOf(1L), whoStarted())
        c.tileTap() // a second tap
        c.recreate(); idle()
        assertTrue(started().isEmpty())
    }

    @Test fun startWhileScreenIsPausedWaitsUntilItIsOnScreen() {
        val c = open()
        c.pause().stop()
        c.newIntent(SnoreActivity.startIntent(app)); idle()
        assertTrue(started().isEmpty()) // not on screen yet
        c.restart().start().resume(); idle()
        assertEquals(listOf(1L), whoStarted())
    }

    @Test fun twoTapsAskOnce() {
        two()
        val c = open()
        c.tileTap()
        c.tileTap()
        assertEquals(1, showing().size)
        assertTrue("Who's sleeping?" in dialogTexts())
        dialogTap("Alex")
        assertEquals(listOf(1L), whoStarted())
    }

    @Test fun startWhileScreenIsOpenAsksForTheMicrophone() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val c = open()
        c.tileTap()
        assertTrue("Continue" in dialogTexts())
        assertTrue(started().isEmpty())
    }

    @Test fun startWhileRecordingDoesNothing() {
        two()
        SnoreService.runningNap = nap(length = 0, end = null)
        val c = open(start = true)
        c.tileTap()
        assertTrue(showing().isEmpty())
        assertTrue(started().isEmpty())
    }

    @Test fun reopenedFromRecentsDoesNotStart() {
        val intent = SnoreActivity.startIntent(app).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        Robolectric.buildActivity(SnoreActivity::class.java, intent).setup()
        idle()
        assertTrue(started().isEmpty())
    }

    @Test fun addRowOnlyOnAndroid13() {
        assertTrue("Add a Quick Settings button ›" in open().texts())
        ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 32)
        assertFalse("Add a Quick Settings button ›" in open().texts())
    }

    @Test fun addRowGoesOnceAdded() {
        var answer: ((Int) -> Unit)? = null
        SnoreTile.requestAdd = { _, done -> answer = done }
        val row = "Add a Quick Settings button ›"
        val c = open()
        c.tap(row)
        answer!!(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED); idle()
        assertTrue(row in c.texts())
        for (result in listOf(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED, StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)) {
            app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
            val screen = open()
            screen.tap(row)
            answer!!(result); idle()
            assertFalse(row in screen.texts())
            assertFalse(row in open().texts())
        }
    }

    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private fun picker() = ShadowDialog.getLatestDialog() as TimePickerDialog
    private fun pick(hour: Int, minute: Int) {
        picker().updateTime(hour, minute)
        picker().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
    }

    @Test fun reminderRowSetsChangesAndTurnsOff() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val c = open()
        assertTrue(c.texts().containsAll(listOf("Bedtime reminder", "Off")))
        c.tap("Bedtime reminder")
        assertEquals(22, shadowOf(picker()).hourOfDay)
        assertEquals(30, shadowOf(picker()).minute)
        pick(21, 5)
        assertEquals(LocalTime.of(21, 5), Bedtime.get(app))
        assertTrue("21:05" in c.texts())
        c.tap("Bedtime reminder")
        assertTrue(dialogTexts().containsAll(listOf("Change time", "Turn off", "Cancel")))
        dialogTap("Change time")
        assertEquals(21, shadowOf(picker()).hourOfDay)
        assertEquals(5, shadowOf(picker()).minute)
        pick(23, 0)
        assertTrue("23:00" in c.texts())
        c.tap("Bedtime reminder")
        dialogTap("Turn off")
        assertNull(Bedtime.get(app))
        assertTrue("Off" in c.texts())
    }

    @Test fun askingForNotificationsThenSetting() {
        val c = open()
        c.tap("Bedtime reminder")
        pick(22, 30)
        assertNull(Bedtime.get(app))
        val asked = shadowOf(c.get()).lastRequestedPermission
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, asked.requestedPermissions.single())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        c.get().onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_GRANTED))
        idle()
        assertEquals(LocalTime.of(22, 30), Bedtime.get(app))
        assertTrue("22:30" in c.texts())
    }

    @Test fun refusedNotificationsKeepItOff() {
        val message = "Turn on notifications to get a reminder."
        val c = open()
        c.tap("Bedtime reminder")
        pick(22, 30)
        val asked = shadowOf(c.get()).lastRequestedPermission
        c.get().onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        idle()
        assertNull(Bedtime.get(app))
        assertTrue("Off" in c.texts())
        assertEquals(message, c.get().rows.lastMessage)
        // allowed, but turned off for the app
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(false)
        val again = open()
        again.tap("Bedtime reminder")
        pick(22, 30)
        assertNull(Bedtime.get(app))
        assertEquals(message, again.get().rows.lastMessage)
        shadowOf(notifications).setNotificationsEnabled(true)
    }

    @Test fun rowsAreNotRebuiltWhileRecording() {
        SnoreService.runningNap = nap(start = System.currentTimeMillis() - 60_000, length = 0, end = null)
        val c = open()
        fun row() = views(c.get().window.decorView).first { it is TextView && it.text.toString() == "Bedtime reminder" }
        val before = row()
        idle(10_000)
        assertSame(before, row())
    }

    @Test fun tapTargetsAtLeast48dp() {
        two(); nap()
        val c = open(start = true)
        val dp = app.resources.displayMetrics.density
        val clickable = views(c.get().window.decorView).filter { it.hasOnClickListeners() } +
            views(dialog!!.window!!.decorView).filter { it.hasOnClickListeners() }
        assertTrue(clickable.size >= 6)
        for (v in clickable) assertTrue("${(v as? TextView)?.text} ${v.width}x${v.height}", v.height >= 48 * dp && v.width >= 48 * dp)
    }
}
