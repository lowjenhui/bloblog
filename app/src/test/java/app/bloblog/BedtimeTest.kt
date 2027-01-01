package app.bloblog

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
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
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BedtimeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val realClock = Bedtime.clock
    private val realMic = SnoreService.newMic
    private val singapore = ZoneId.of("Asia/Singapore")
    private val half10 = LocalTime.of(22, 30)
    private var now = at(1, 20, 0)

    private fun at(day: Int, hour: Int, minute: Int, zone: ZoneId = singapore): ZonedDateTime =
        LocalDateTime.of(2027, 3, day, hour, minute).atZone(zone)

    @Before fun fresh() {
        Db.resetForTests(); app.deleteDatabase("bloblog.db")
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        SnoreService.runningNap = null
        Bedtime.clock = { now }
    }

    @After fun restore() {
        Bedtime.clock = realClock
        SnoreService.newMic = realMic
        SnoreService.runningNap = null
        SnoreService.problem = null
    }

    private fun scheduled() = shadowOf(alarms).scheduledAlarms
    private fun due(): Long = scheduled().single().triggerAtMs
    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()
    private fun shown(): Notification? = shadowOf(notifications).getNotification(Bedtime.NOTIFICATION_ID)
    private fun dismiss() = notifications.cancel(Bedtime.NOTIFICATION_ID)
    /** The alarm is delivered at [time]. */
    private fun ring(time: ZonedDateTime) {
        now = time
        val intent = shadowOf(scheduled().single().operation).savedIntent
        BedtimeReceiver().onReceive(app, intent)
    }
    private fun broadcast(action: String) = BedtimeReceiver().onReceive(app, Intent(action))

    @Test fun nextBedtimeLaterToday() {
        assertEquals(at(1, 22, 30), nextBedtime(at(1, 20, 0), half10))
        assertEquals(at(1, 22, 30), nextBedtime(at(1, 22, 29), half10))
    }

    @Test fun nextBedtimeTomorrow() {
        assertEquals(at(2, 22, 30), nextBedtime(at(1, 22, 30), half10)) // always after now
        assertEquals(at(2, 22, 30), nextBedtime(at(1, 23, 0), half10))
    }

    @Test fun nextBedtimeAcrossClockChange() {
        val london = ZoneId.of("Europe/London")
        fun london(month: Int, day: Int, hour: Int, minute: Int) = LocalDateTime.of(2027, month, day, hour, minute).atZone(london)
        // still 22:30 by the clock, 23 hours later
        assertEquals(london(3, 28, 22, 30), nextBedtime(london(3, 27, 23, 0), half10))
        // 01:30 doesn't happen on 28 March: an hour later
        assertEquals(london(3, 28, 2, 30), nextBedtime(london(3, 28, 0, 0), LocalTime.of(1, 30)))
        // 01:30 happens twice on 31 October: only the first counts
        val first = nextBedtime(london(10, 31, 0, 0), LocalTime.of(1, 30))
        assertEquals(london(10, 31, 1, 30), first)
        assertEquals(london(11, 1, 1, 30), nextBedtime(first.plusMinutes(15), LocalTime.of(1, 30)))
    }

    @Test fun offByDefault() {
        assertNull(Bedtime.get(app))
        Bedtime.schedule(app)
        assertTrue(scheduled().isEmpty())
    }

    @Test fun setSchedulesOneAlarm() {
        Bedtime.set(app, half10)
        assertEquals(half10, Bedtime.get(app))
        Bedtime.schedule(app)
        Bedtime.schedule(app)
        val alarm = scheduled().single()
        assertEquals(ms(at(1, 22, 30)), alarm.triggerAtMs)
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertTrue(alarm.isAllowWhileIdle)
        Bedtime.set(app, LocalTime.of(19, 0))
        assertEquals(ms(at(2, 19, 0)), due())
    }

    @Test fun turnOffCancels() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        Bedtime.set(app, null)
        assertNull(Bedtime.get(app))
        assertTrue(scheduled().isEmpty())
        assertNull(shown())
    }

    @Test fun reminderShownAndNextSet() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        val n = shown()!!
        assertEquals("Record tonight?", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Tap to listen for snores.", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(3 * 60 * 60_000L, n.timeoutAfter)
        assertTrue(n.flags and Notification.FLAG_AUTO_CANCEL != 0)
        val channel = notifications.getNotificationChannel(n.channelId)
        assertEquals("bedtime", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun lateAlarmStillReminds() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 40))
        assertNotNull(shown())
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun openingTheAppKeepsAnAlarmThatIsLate() {
        Bedtime.set(app, half10)
        now = at(1, 22, 35)
        Bedtime.schedule(app)
        assertEquals(ms(at(1, 22, 30)), due())
        ring(at(1, 22, 40))
        assertNotNull(shown())
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun alarmAfterMidnight() {
        Bedtime.set(app, LocalTime.of(23, 55))
        ring(at(2, 0, 5))
        assertNotNull(shown())
        assertEquals(ms(at(2, 23, 55)), due())
        dismiss()
        ring(at(2, 23, 55))
        assertNotNull(shown())
    }

    @Test fun noStaleReminderAtBreakfast() {
        Bedtime.set(app, half10)
        now = at(2, 7, 0)
        alarms.cancelAll() // the phone was off
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(ms(at(2, 22, 30)), due())
        assertNull(shown())
    }

    @Test fun alarmOverAnHourLateIsNotShown() {
        Bedtime.set(app, half10)
        ring(at(1, 23, 31))
        assertNull(shown())
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun settingATimeJustPastWaitsForTomorrow() {
        now = at(1, 22, 45)
        Bedtime.set(app, half10)
        Bedtime.schedule(app)
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun notShownWhileRecording() {
        Bedtime.set(app, half10)
        SnoreService.runningNap = 1
        ring(at(1, 22, 30))
        assertNull(shown())
        assertEquals(ms(at(2, 22, 30)), due())
        SnoreService.runningNap = null
        Bedtime.schedule(app) // doesn't come back for tonight once the recording stops
        assertEquals(ms(at(2, 22, 30)), due())
    }

    @Test fun goesWhenRecordingStarts() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        SnoreService.newMic = { throw IllegalStateException("no microphone here") }
        val service = Robolectric.buildService(SnoreService::class.java).create()
        service.get().onStartCommand(Intent(app, SnoreService::class.java).putExtra(SnoreService.EXTRA_WHO, 1L), 0, 1)
        assertNull(shown())
        SnoreService.worker!!.join(20_000)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun reminderStartsThroughTheScreen() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        val tap = shadowOf(shown()!!.contentIntent)
        assertTrue(tap.isActivity)
        assertEquals(SnoreActivity::class.java.name, tap.savedIntent.component!!.className)
        assertTrue(tap.savedIntent.getBooleanExtra(SnoreActivity.EXTRA_START, false))
        assertTrue(tap.savedIntent.filterEquals(SnoreActivity.startIntent(app)))
    }

    @Test fun setAgainAfterBootUpdateAndZoneChange() {
        Bedtime.set(app, half10)
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            alarms.cancelAll()
            BootReceiver().onReceive(app, Intent(action))
            assertEquals(ms(at(1, 22, 30)), due())
        }
        val tokyo = ZoneId.of("Asia/Tokyo")
        now = now.withZoneSameInstant(tokyo)
        broadcast(Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(ms(at(1, 22, 30, tokyo)), due())
        now = at(1, 23, 0, tokyo) // the clock was put forward, before the alarm's time in this zone
        alarms.cancelAll()
        broadcast(Intent.ACTION_TIME_CHANGED)
        assertEquals(ms(at(1, 22, 30, tokyo)), due()) // under an hour late: it still comes
        now = at(3, 9, 0, tokyo)
        broadcast(Intent.ACTION_TIME_CHANGED)
        assertEquals(ms(at(3, 22, 30, tokyo)), due())
    }

    @Test fun onlyItsOwnActionsDoAnything() {
        Bedtime.set(app, half10)
        alarms.cancelAll()
        now = at(1, 22, 30)
        broadcast("something.else")
        BootReceiver().onReceive(app, Intent(Intent.ACTION_TIME_CHANGED))
        assertTrue(scheduled().isEmpty())
        assertNull(shown())
    }

    @Test fun noSecondReminderSameEvening() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        dismiss()
        now = at(1, 22, 31)
        Bedtime.schedule(app)
        broadcast(Intent.ACTION_TIME_CHANGED)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        Bedtime.set(app, half10) // the same time again
        assertEquals(ms(at(2, 22, 30)), due())
        // flown west: 22:30 comes round again on the same day
        val dubai = ZoneId.of("Asia/Dubai")
        now = at(1, 21, 0, dubai)
        broadcast(Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(ms(at(2, 22, 30, dubai)), due())
        assertNull(shown())
    }

    @Test fun newTimeTheSameEveningReminds() {
        Bedtime.set(app, half10)
        ring(at(1, 22, 30))
        dismiss()
        now = at(1, 22, 45)
        Bedtime.set(app, LocalTime.of(23, 0))
        assertEquals(ms(at(1, 23, 0)), due())
        ring(at(1, 23, 0))
        assertNotNull(shown())
    }

    @Test fun manifest() {
        assertFalse(app.packageManager.getReceiverInfo(ComponentName(app, BedtimeReceiver::class.java), 0).exported)
        for (action in listOf(Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            val found = app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), 0)
            assertEquals(BedtimeReceiver::class.java.name, found.single().activityInfo.name)
        }
        val asked = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!
        assertFalse(asked.any { "EXACT_ALARM" in it })
    }

    @Test fun openingHomeSetsTheAlarm() {
        Db.get(app).addPerson("Alex", 7000, isMe = true)
        Bedtime.set(app, half10)
        alarms.cancelAll() // force-stopped
        Robolectric.buildActivity(MainActivity::class.java).setup()
        assertEquals(ms(at(1, 22, 30)), due())
    }
}
