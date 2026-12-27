package app.bloblog

import android.content.Context
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The paired scale. Once set, only its packets count. */
object ScalePrefs {
    private val SCALE_ID = Regex("[0-9a-f]{12}")
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun get(c: Context): String? = prefs(c).getString("scale_id", null)
    fun set(c: Context, id: String) = prefs(c).edit().putString("scale_id", id).apply()

    /** Pairs the only scale ever saved. Tried once: later the owner chooses on Find your scale. */
    fun autoPair(c: Context, db: Db) {
        if (get(c) != null || prefs(c).getBoolean("scale_autopair_done", false)) return
        val only = db.scaleIds().singleOrNull()
        prefs(c).edit().putBoolean("scale_autopair_done", true).apply()
        if (only != null && SCALE_ID.matches(only)) set(c, only)
    }
}

/** The Scale line in Settings. [lastAt] is when the last weigh-in was caught. */
fun scaleStatus(state: Scanner.State, lastAt: Long?, nowMs: Long, zone: ZoneId): String {
    val status = when (state) {
        Scanner.State.LISTENING -> "Listening"
        Scanner.State.BLUETOOTH_OFF -> "Not listening: Bluetooth is off"
        Scanner.State.NO_PERMISSION -> "Not listening: Bluetooth isn't allowed"
        Scanner.State.FAILED -> "Not listening: reopen Blob-log to try again"
    }
    if (lastAt == null) return "$status · no weigh-ins caught yet"
    fun fmt(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
    val at = Instant.ofEpochMilli(lastAt).atZone(zone)
    val today = at.toLocalDate() == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val day = if (today) "today" else fmt("EEE d MMM").format(at)
    return "$status · last weigh-in caught $day at ${fmt("HH:mm").format(at)}"
}
