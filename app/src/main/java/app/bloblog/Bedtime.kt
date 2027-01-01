package app.bloblog

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

private const val TIME = "bedtime"
private const val DUE = "bedtime_due" // when the pending alarm is meant for
private const val SHOWN = "bedtime_shown" // the date of the last reminder dealt with
private const val CHANNEL = "bedtime"
private val LATE = Duration.ofHours(1) // an alarm later than this says nothing

/** The first [time] after [now], by the clock in [now]'s zone. A time the clock skips comes that much later. */
internal fun nextBedtime(now: ZonedDateTime, time: LocalTime): ZonedDateTime {
    val today = ZonedDateTime.of(now.toLocalDate(), time, now.zone)
    return if (today.isAfter(now)) today else ZonedDateTime.of(now.toLocalDate().plusDays(1), time, now.zone)
}

/**
 * The daily `Record tonight?` reminder: one inexact alarm at a time, set again by each reminder, a
 * restart, an update, a change of clock or zone and by opening Home (force-stop clears alarms).
 * At most one for each local date.
 */
object Bedtime {
    internal const val NOTIFICATION_ID = Int.MAX_VALUE - 1 // Int.MAX_VALUE is the recording's
    internal const val ACTION_REMIND = "app.bloblog.BEDTIME"
    internal var clock: () -> ZonedDateTime = { ZonedDateTime.now() }

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Null: off. */
    fun get(c: Context): LocalTime? = prefs(c).getString(TIME, null)?.let(LocalTime::parse)

    fun set(c: Context, time: LocalTime?) {
        val edit = prefs(c).edit()
        // a newly chosen time may remind again the same evening
        if (time != get(c)) edit.remove(DUE).remove(SHOWN)
        if (time == null) edit.remove(TIME) else edit.putString(TIME, time.toString())
        edit.apply()
        if (time == null) dismiss(c)
        schedule(c)
    }

    fun schedule(c: Context) {
        val alarms = c.getSystemService(AlarmManager::class.java)
        val time = get(c) ?: return alarms.cancel(alarm(c))
        val now = clock()
        val shown = prefs(c).getString(SHOWN, null)?.let(LocalDate::parse)
        val due = prefs(c).getLong(DUE, 0).takeIf { stillToCome(it, now, time, shown) } ?: run {
            var next = nextBedtime(now, time)
            if (next.toLocalDate() == shown) next = nextBedtime(next, time)
            next.toInstant().toEpochMilli()
        }
        prefs(c).edit().putLong(DUE, due).apply()
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, alarm(c))
    }

    /** Alarms can be some minutes late: one that is due and not yet delivered is left to come. */
    private fun stillToCome(due: Long, now: ZonedDateTime, time: LocalTime, shown: LocalDate?): Boolean {
        val late = Duration.between(Instant.ofEpochMilli(due), now.toInstant())
        if (late.isNegative || late > LATE) return false // a future one is worked out again
        val date = Instant.ofEpochMilli(due).atZone(now.zone).toLocalDate()
        return date != shown && ZonedDateTime.of(date, time, now.zone).toInstant().toEpochMilli() == due
    }

    /** The alarm arrived. */
    internal fun remind(c: Context) {
        if (get(c) == null) return
        val now = clock()
        val due = prefs(c).getLong(DUE, 0)
        val late = Duration.between(Instant.ofEpochMilli(due), now.toInstant())
        if (due > 0 && !late.isNegative) {
            val edit = prefs(c).edit().remove(DUE)
            if (late <= LATE) {
                // the date it was meant for, which after midnight isn't today
                val date = Instant.ofEpochMilli(due).atZone(now.zone).toLocalDate()
                if (date.toString() != prefs(c).getString(SHOWN, null) && SnoreService.runningNap == null) show(c)
                edit.putString(SHOWN, date.toString())
            }
            edit.apply()
        }
        schedule(c)
    }

    /** Whether a reminder would be seen. */
    fun allowed(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = c.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun dismiss(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)

    private fun show(c: Context) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bedtime reminder", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(NOTIFICATION_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile_snore)
            .setContentTitle("Record tonight?")
            .setContentText("Tap to listen for snores.")
            .setContentIntent(SnoreActivity.startPendingIntent(c))
            .setAutoCancel(true)
            .setTimeoutAfter(Duration.ofHours(3).toMillis())
            .build())
    }

    private fun alarm(c: Context) = PendingIntent.getBroadcast(
        c, 0, Intent(c, BedtimeReceiver::class.java).setAction(ACTION_REMIND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** The alarm, and a change of clock or zone. Not exported: only this app and the system reach it. */
class BedtimeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Bedtime.ACTION_REMIND -> Bedtime.remind(context)
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> Bedtime.schedule(context)
        }
    }
}
