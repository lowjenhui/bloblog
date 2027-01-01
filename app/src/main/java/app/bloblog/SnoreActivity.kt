package app.bloblog

import android.Manifest
import android.app.Dialog
import android.app.PendingIntent
import android.app.StatusBarManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val WHY_MICROPHONE = "Blob-log listens for snores while you sleep. It keeps short clips on this phone and throws the rest away. Make sure anyone sleeping near you is happy with that."
internal const val POLL_MS = 250L
private const val REFRESH_MS = 5_000L
private val DEFAULT_BEDTIME = LocalTime.of(22, 30) // where the picker starts
private val clockFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** Snoring time: whole minutes, rounded down, and from an hour up like [lengthText]. */
fun minText(ms: Long): String = if (ms in 1_000 until 60_000) "under 1 min" else lengthText(ms)

/** A nap's length. */
fun lengthText(ms: Long): String {
    val min = ms / 60_000
    return if (min < 60) "$min min" else "%d h %02d min".format(Locale.ROOT, min / 60, min % 60)
}

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.ENGLISH)
internal fun dayText(ms: Long): String = dayFmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
internal fun clockText(ms: Long): String = clockFmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** How the nap ended, if that needs saying. */
internal fun endText(nap: Nap): String? = when (nap.end) {
    NapEnd.INTERRUPTED -> "Stopped early at ${clockText(nap.endedAt)}"
    NapEnd.LIMIT -> "Stopped after 12 hours."
    NapEnd.STOPPED, null -> null
}

internal fun problemText(p: Problem) = when (p) {
    Problem.TOO_SHORT -> "Too short to keep."
    Problem.NO_MICROPHONE -> "Couldn't use the microphone. Try again."
}

/** Null for a person who is no longer there. */
internal fun whoText(who: Long, people: List<Person>): String? =
    if (who == BOTH) "Both of us" else people.firstOrNull { it.id == who }?.name

internal fun Context.label(s: String, size: Float, attr: Int, bold: Boolean = false) = TextView(this).apply {
    text = s; textSize = size; setTextColor(token(attr))
    if (bold) setTypeface(typeface, Typeface.BOLD)
}

/** A filled pill: 48 dp to tap, drawn 40. Minimum sizes, so large text isn't clipped. */
internal fun Context.pill(s: String, onClick: () -> Unit) = label(s, 14f, R.attr.bl_onSelect).apply {
    gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(48); setPadding(dp(16), dp(8), dp(16), dp(8))
    fill(R.attr.bl_select, 20, inset = true)
    setOnClickListener { onClick() }
}

/** A chip like the row sheet's tags; [showSelected] turns it on and off. */
internal fun ComponentActivity.choiceChip(s: String, selected: Boolean, onClick: () -> Unit) = label(s, 14f, R.attr.bl_onGrey).apply {
    gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(48); setPadding(dp(16), dp(8), dp(16), dp(8))
    showSelected(selected)
    setOnClickListener { onClick() }
}

internal fun TextView.showSelected(sel: Boolean) {
    isSelected = sel
    setTextColor(context.token(if (sel) R.attr.bl_onSelect else R.attr.bl_onGrey))
    fill(if (sel) R.attr.bl_select else R.attr.bl_surfaceGrey, 20, inset = true)
}

/** `←` and the screen's title. */
internal fun ComponentActivity.titleBar(title: String) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(label("←", 18f, R.attr.bl_text).apply {
        gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(48)
        contentDescription = "Back"
        setOnClickListener { finish() }
    })
    addView(label(title, 16f, R.attr.bl_text, bold = true).apply { isAccessibilityHeading = true },
        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
}

/** `Who's sleeping?`, with [current] shown as chosen. */
internal fun ComponentActivity.whoDialog(people: List<Person>, current: Long?, onPick: (Long) -> Unit): AlertDialog {
    lateinit var dialog: AlertDialog
    val chips = ChipGroup(this).apply { chipSpacingHorizontal = dp(8); chipSpacingVertical = 0 }
    for ((id, name) in people.map { it.id to it.name } + (BOTH to "Both of us")) {
        chips.addView(choiceChip(name, id == current) { dialog.dismiss(); onPick(id) })
    }
    val form = ScrollView(this).apply { setPadding(dp(24), dp(16), dp(24), 0); addView(chips) }
    dialog = MaterialAlertDialogBuilder(this)
        .setTitle("Who's sleeping?")
        .setView(form)
        .setNegativeButton("Cancel", null)
        .show()
    return dialog
}

/** Start and stop recording, and the naps so far. */
class SnoreActivity : ComponentActivity() {
    internal val rows = RowActions(this) {}
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var top: LinearLayout
    private lateinit var list: LinearLayout
    private var status: TextView? = null
    private var dialog: AlertDialog? = null
    private lateinit var extras: LinearLayout
    private var shownExtras: Extras? = null
    private var reminderDialog: Dialog? = null
    private var wanted: LocalTime? = null // the time to set once notifications are allowed
    private var asking = false // the system's microphone prompt is up
    private var starting = false // the service was asked, and hasn't answered
    private var startedAt = 0L
    private var shownRunning: Long? = null
    private var renderedAt = 0L
    private var shownList: List<NapRow>? = null

    private data class Extras(val bedtime: LocalTime?, val addTile: Boolean)
    private data class NapRow(val id: Long, val head: String, val line: String, val end: String?)

    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking = false
        if (granted) askWho() else refused()
    }

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val time = wanted ?: return@registerForActivityResult
        wanted = null
        if (granted && Bedtime.allowed(this)) setBedtime(time) else notificationsRefused()
    }

    private val poll = object : Runnable {
        override fun run() {
            follow()
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        super.onCreate(savedInstanceState)
        asking = savedInstanceState?.getBoolean("asking") == true
        starting = savedInstanceState?.getBoolean("starting") == true
        wanted = savedInstanceState?.getString("wanted")?.let(LocalTime::parse)
        startedAt = SystemClock.elapsedRealtime()
        if (savedInstanceState != null) intent.removeExtra(EXTRA_START) // acted on before the screen was rebuilt
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        extras = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(titleBar("Snoring"))
        col.addView(top, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(extras, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        setContentView(ScrollView(this).apply { id = android.R.id.list; fitsSystemWindows = true; addView(col) })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // acted on in onResume
    }

    /** `Record snoring` from Quick Settings, the reminder or Home: once, and only with the screen up. */
    override fun onResume() {
        super.onResume()
        if (!intent.getBooleanExtra(EXTRA_START, false)) return
        intent.removeExtra(EXTRA_START)
        // reopening from Recents brings the old intent back, and that is no tap
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 || asking) return
        dialog?.dismiss() // whatever was open, start afresh: never two of them
        reminderDialog?.dismiss()
        record()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("asking", asking)
        outState.putBoolean("starting", starting)
        wanted?.let { outState.putString("wanted", it.toString()) }
    }

    override fun onStart() {
        super.onStart()
        val db = Db.get(this)
        val store = ClipStore(this, db)
        db.closeInterruptedNaps(SnoreService.runningNap).forEach(store::deleteNap)
        render()
        poll.run()
    }

    override fun onStop() {
        handler.removeCallbacks(poll)
        super.onStop()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        reminderDialog?.dismiss()
        super.onDestroy()
    }

    /** Catches up with the service, which starts and stops a moment after it is asked. */
    private fun follow() {
        val running = SnoreService.runningNap
        val problem = SnoreService.problem
        if (starting && (running != null || problem != null || SystemClock.elapsedRealtime() - startedAt > REFRESH_MS)) {
            starting = false
        }
        if (running != shownRunning || (running != null && SystemClock.elapsedRealtime() - renderedAt >= REFRESH_MS)) render()
        if (problem != null) {
            SnoreService.problem = null
            rows.toast(problemText(problem), null)
        }
    }

    /** `Record snoring`: the microphone, then who, then record. */
    private fun record() {
        if (asking || starting || SnoreService.runningNap != null || dialog?.isShowing == true) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return askWho()
        dialog = MaterialAlertDialogBuilder(this)
            .setMessage(WHY_MICROPHONE)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> asking = true; microphone.launch(Manifest.permission.RECORD_AUDIO) }
            .show()
            .also { it.fillConfirm() }
    }

    private fun refused() {
        dialog = MaterialAlertDialogBuilder(this)
            .setMessage("Blob-log can't listen without the microphone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .show()
            .also { it.fillConfirm() }
    }

    private fun askWho() {
        val db = Db.get(this)
        val mode = ModePrefs.get(this, db)
        val people = db.activePeople(mode)
        if (mode == PeopleMode.DUO && people.size > 1) dialog = whoDialog(people, null, ::start)
        else people.firstOrNull()?.let { start(it.id) }
    }

    private fun start(who: Long) {
        if (starting || SnoreService.runningNap != null) return
        starting = true
        startedAt = SystemClock.elapsedRealtime()
        try {
            SnoreService.start(this, who)
        } catch (e: Exception) {
            Log.w("Bloblog", "Nap not started", e)
            SnoreService.problem = Problem.NO_MICROPHONE
        }
    }

    private fun render() {
        val db = Db.get(this)
        val naps = db.naps()
        val running = SnoreService.runningNap
        if (running != shownRunning || top.childCount == 0) buildTop(running != null)
        shownRunning = running
        renderedAt = SystemClock.elapsedRealtime()
        val nap = naps.firstOrNull { it.id == running }
        status?.text = "${lengthText(sinceStart(nap))} · ${minText(nap?.snoreMs ?: 0)} snoring"
        buildExtras()
        buildList(naps, db, running)
    }

    /** The reminder and the Quick Settings button, rebuilt only when they change. */
    private fun buildExtras() {
        val wanted = Extras(Bedtime.get(this), Build.VERSION.SDK_INT >= 33 && !SnoreTile.added(this))
        if (wanted == shownExtras) return
        shownExtras = wanted
        extras.removeAllViews()
        extras.addView(settingRow(::bedtimeTapped).apply {
            addView(label("Bedtime reminder", 14f, R.attr.bl_text), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(label(wanted.bedtime?.let(clockFmt::format) ?: "Off", 14f, R.attr.bl_textMuted))
        })
        if (!wanted.addTile) return
        extras.addView(View(this).apply { fill(R.attr.bl_divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        extras.addView(settingRow(::addTile).apply {
            addView(label("Add a Quick Settings button ›", 14f, R.attr.bl_text))
        })
    }

    private fun settingRow(onClick: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); setPadding(0, dp(12), 0, dp(12))
        obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { foreground = getDrawable(0); recycle() }
        setOnClickListener { onClick() }
    }

    private fun addTile() = SnoreTile.requestAdd(this) { result ->
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
            result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
        ) {
            SnoreTile.setAdded(this, true)
            buildExtras()
        }
    }

    private fun bedtimeTapped() {
        if (reminderDialog?.isShowing == true) return
        val time = Bedtime.get(this) ?: return pickTime(DEFAULT_BEDTIME)
        reminderDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Bedtime reminder")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Turn off") { _, _ -> setBedtime(null) }
            .setPositiveButton("Change time") { _, _ -> pickTime(time) }
            .show()
            .also { it.fillConfirm() }
    }

    private fun pickTime(from: LocalTime) {
        reminderDialog = TimePickerDialog(
            this, { _, hour, minute -> chosen(LocalTime.of(hour, minute)) },
            from.hour, from.minute, DateFormat.is24HourFormat(this),
        ).also { it.show() }
    }

    private fun chosen(time: LocalTime) {
        if (Bedtime.allowed(this)) return setBedtime(time)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            wanted = time
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else notificationsRefused()
    }

    private fun notificationsRefused() = rows.toast("Turn on notifications to get a reminder.", null)

    private fun setBedtime(time: LocalTime?) {
        Bedtime.set(this, time)
        buildExtras()
    }

    private fun sinceStart(nap: Nap?) = if (nap == null) 0 else (System.currentTimeMillis() - nap.startedAt).coerceAtLeast(0)

    private fun buildTop(recording: Boolean) {
        top.removeAllViews()
        status = null
        if (!recording) {
            top.addView(pill("Record snoring", ::record), LinearLayout.LayoutParams(-2, -2))
            return
        }
        // Large text stacks the button under its heading.
        val large = resources.configuration.fontScale > 1.3f
        val head = LinearLayout(this).apply {
            orientation = if (large) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (large) Gravity.START else Gravity.CENTER_VERTICAL
        }
        head.addView(label("Listening for snores", 16f, R.attr.bl_text, bold = true),
            if (large) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        head.addView(pill("Stop") { SnoreService.stop(this) }, LinearLayout.LayoutParams(-2, -2))
        top.addView(head)
        status = label("", 14f, R.attr.bl_text).also { top.addView(it) }
        top.addView(label("Leave your phone near the bed, plugged in.", 12f, R.attr.bl_textMuted),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }

    /** Rebuilt only when it changes, so TalkBack keeps its place during the refreshes. */
    private fun buildList(naps: List<Nap>, db: Db, running: Long?) {
        val duo = ModePrefs.get(this, db) == PeopleMode.DUO
        val people = db.people()
        val wanted = naps.map { n ->
            val length = if (n.id == running) sinceStart(n) else n.endedAt - n.startedAt
            val name = if (duo) whoText(n.who, people) else null
            NapRow(n.id, "${dayText(n.startedAt)} · ${lengthText(length)}",
                listOfNotNull(name, "Snoring ${minText(n.snoreMs)}").joinToString(" · "), endText(n))
        }
        if (wanted == shownList) return
        shownList = wanted
        list.removeAllViews()
        if (wanted.isEmpty()) list.addView(label("Record a nap or a night to hear if you snore.", 14f, R.attr.bl_textMuted))
        wanted.forEachIndexed { i, row ->
            list.addView(napRow(row))
            if (i < wanted.lastIndex) list.addView(View(this).apply { fill(R.attr.bl_divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        }
    }

    private fun napRow(row: NapRow) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); setPadding(0, dp(12), 0, dp(12))
        obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { foreground = getDrawable(0); recycle() }
        setOnClickListener {
            startActivity(Intent(this@SnoreActivity, NapActivity::class.java).putExtra(NapActivity.EXTRA_NAP_ID, row.id))
        }
        addView(LinearLayout(this@SnoreActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(row.head, 14f, R.attr.bl_text))
            addView(label(row.line, 14f, R.attr.bl_text))
            row.end?.let { addView(label(it, 12f, R.attr.bl_textMuted)) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(label("›", 18f, R.attr.bl_textMuted).apply { setPadding(dp(8), 0, 0, 0) })
    }

    companion object {
        const val EXTRA_START = "start"
        // its own action, so its PendingIntent isn't the recording notification's
        private const val ACTION_RECORD = "app.bloblog.RECORD"

        /** Opens this screen and starts recording, as a tap on `Record snoring` does. */
        fun startIntent(c: Context): Intent = Intent(c, SnoreActivity::class.java).setAction(ACTION_RECORD)
            .putExtra(EXTRA_START, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        internal fun startPendingIntent(c: Context): PendingIntent =
            PendingIntent.getActivity(c, 0, startIntent(c), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
