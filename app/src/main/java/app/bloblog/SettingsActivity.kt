package app.bloblog

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private const val RESTORE_FAILED = "Couldn't restore the file. Nothing was changed."

/** Settings: People, Appearance, Scale and Data (spec §5.3). */
class SettingsActivity : ComponentActivity() {
    internal val rows = RowActions(this) {}
    private lateinit var col: LinearLayout
    private var fileName = ""
    private var scanState = Scanner.State.NO_PERMISSION // read on resume: render() must never start a scan
    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            // The picker may rename the file, and fileName is lost if the screen was recreated: ask for the real name.
            val (ok, name) = withContext(Dispatchers.IO) {
                val ok = runCatching { writeCsv(contentResolver, uri, weighInsCsv(Db.get(this@SettingsActivity), ZoneId.systemDefault())) }.isSuccess
                ok to if (ok) displayName(contentResolver, uri) else null
            }
            if (ok) rows.toast("Saved ${name ?: fileName}", R.drawable.blob_notebook) else rows.toast("Couldn't save the file. Try again.", null)
        }
    }

    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) startRestore(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })
    }

    override fun onResume() {
        super.onResume()
        scanState = Scanner.state(this)
        render() // here, so it's fresh after Find your scale
    }

    /** Reads the file and asks before adding anything. */
    internal fun startRestore(uri: Uri) {
        lifecycleScope.launch {
            val weighIns = withContext(Dispatchers.IO) {
                runCatching { parseWeighIns(readCsv(contentResolver, uri), ZoneId.systemDefault()) }
            }.getOrElse { return@launch restoreFailed("That isn't a Blob-log CSV. Nothing was restored.", it) }
            val summary = withContext(Dispatchers.IO) { runCatching { Db.get(this@SettingsActivity).previewRestore(weighIns) } }
                .getOrElse { return@launch restoreFailed(RESTORE_FAILED, it) }
            if (summary.added == 0) rows.toast("Nothing to restore. Those weigh-ins are already here.", null)
            else confirmRestore(summary, weighIns)
        }
    }

    private fun confirmRestore(summary: RestoreSummary, weighIns: List<CsvRow>) {
        MaterialAlertDialogBuilder(this)
            .setCustomTitle(stickerTitle(R.drawable.blob_notebook, restoreTitle(summary)))
            .setMessage(restoreBody(summary))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ -> restore(weighIns) }
            .show()
            .fillConfirm()
    }

    private fun restore(weighIns: List<CsvRow>) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    // The mode is set here too, so closing the screen meanwhile can't skip it.
                    Db.get(this@SettingsActivity).restore(weighIns)
                        .also { if (it.newPerson != null) ModePrefs.set(this@SettingsActivity, PeopleMode.DUO) }
                }
            }.onSuccess {
                render()
                rows.toast("Restored ${it.added} weigh-in${if (it.added == 1) "" else "s"}", R.drawable.blob_notebook)
            }.onFailure { restoreFailed(RESTORE_FAILED, it) }
        }
    }

    private fun restoreFailed(message: String, e: Throwable) {
        Log.w("Bloblog", "restore failed", e)
        rows.toast(message, null)
    }

    private fun render() {
        col.removeAllViews()
        val db = Db.get(this)
        val mode = ModePrefs.get(this, db)
        val people = db.activePeople(mode)
        col.addView(text("Settings", 16f, R.attr.bl_text, bold = true))

        col.addView(text("People", 16f, R.attr.bl_text, bold = true), lp(top = 24))
        val intro = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        intro.addView(ImageView(this).apply { setImageResource(R.drawable.blob_wave); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        intro.addView(text("Who steps on the scale. Weigh-ins are matched to the closest person.", 14f, R.attr.bl_text))
        col.addView(intro, lp(top = 8))
        col.addView(text("Who weighs in?", 12f, R.attr.bl_textMuted), lp(top = 12))
        col.addView(modeControl(mode, db), lp(top = 4))
        val hcAvailable = HealthConnect.client(this) != null
        people.forEachIndexed { i, p ->
            col.addView(personRow(p, db.startWeight(p.id), hcAvailable))
            if (i < people.lastIndex) col.addView(View(this).apply { fill(R.attr.bl_divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        if (mode == PeopleMode.DUO && people.size < 2) col.addView(text("+ Add person", 14f, R.attr.bl_onSelect).apply {
            gravity = Gravity.CENTER; fill(R.attr.bl_select, 20, inset = true)
            setOnClickListener { editPerson(null) }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })
        // The per-mode note explains the People section, so it sits under the people list.
        col.addView(text(if (mode == PeopleMode.SOLO) "Weigh-ins far from your weight are held back and ask “Whose?”, so guests and bags never reach Health Connect."
            else "Weigh-ins are matched to the closest person. Only the person marked (Me) is sent to Health Connect.", 12f, R.attr.bl_textMuted), lp(top = 12))

        col.addView(text("Appearance", 16f, R.attr.bl_text, bold = true), lp(top = 32))
        val match = ThemePrefs.matchPhone(this)
        col.addView(themeRow(null, "Match phone", "Light by day, Dark when the phone is in dark mode", match))
        if (match) col.addView(lightChips())
        for ((t, desc) in listOf(AppTheme.COLOURFUL to "Blob colours and a soft gradient", AppTheme.CALM to "Neutral greys with soft blob colours", AppTheme.DARK to "Easy on the eyes at night")) {
            col.addView(themeRow(t, t.name.lowercase().replaceFirstChar { it.uppercase() }, desc, !match && t == ThemePrefs.get(this)))
        }

        col.addView(text("Scale", 16f, R.attr.bl_text, bold = true), lp(top = 32))
        col.addView(text(scaleStatus(scanState, db.lastCaughtAt(), System.currentTimeMillis(), ZoneId.systemDefault()), 14f, R.attr.bl_text), lp(top = 8))
        col.addView(text(if (ScalePrefs.get(this) != null) "Use a different scale ›" else "Find your scale ›", 14f, R.attr.bl_text).apply {
            gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48)
            background = tapBackground()
            setOnClickListener { startActivity(Intent(this@SettingsActivity, FindScaleActivity::class.java)) }
        }, lp(top = 4))

        col.addView(text("Data", 16f, R.attr.bl_text, bold = true), lp(top = 32))
        col.addView(dataRow(R.drawable.blob_notebook, "Download weigh-ins (CSV)", "Everyone's weigh-ins, one row each.") {
            fileName = "blob-log-${LocalDate.now()}.csv"; save.launch(fileName)
        }, lp(top = 8))
        col.addView(View(this).apply { fill(R.attr.bl_divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        // Any type: Drive and others label CSV files inconsistently.
        col.addView(dataRow(null, "Restore weigh-ins (CSV)", "Adds weigh-ins from a downloaded file.") { open.launch(arrayOf("*/*")) })
    }

    /** A row in Data. With no [sticker] the text still lines up with the row above. */
    private fun dataRow(sticker: Int?, title: String, caption: String, onClick: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56)
        isClickable = true; background = tapBackground()
        setOnClickListener { onClick() }
        addView(ImageView(this@SettingsActivity).apply {
            if (sticker != null) setImageResource(sticker); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        addView(LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 14f, R.attr.bl_text))
            addView(text(caption, 12f, R.attr.bl_textMuted))
        })
    }

    private fun tapBackground() = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }

    private fun modeControl(mode: PeopleMode, db: Db) = LinearLayout(this).apply {
        fill(R.attr.bl_surfaceGrey, 20, inset = true)
        for ((m, label) in listOf(PeopleMode.SOLO to "Just me", PeopleMode.DUO to "Two people")) {
            val sel = m == mode
            addView(text(label, 14f, if (sel) R.attr.bl_onSelect else R.attr.bl_onGrey).apply {
                gravity = Gravity.CENTER
                if (sel) fill(R.attr.bl_select, 20, inset = true)
                setOnClickListener { if (!sel) switchTo(m, db) }
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
    }

    /** Spec §5.8 "Switching". */
    private fun switchTo(m: PeopleMode, db: Db) {
        if (m == PeopleMode.SOLO) {
            val second = db.people().firstOrNull { !it.isMe } ?: run { ModePrefs.set(this, m); return render() }
            return confirmSolo(second.name)
        }
        if (db.people().size < 2) return editPerson(null) // Cancel leaves Just me
        ModePrefs.set(this, m)
        val second = db.people().first { !it.isMe }
        db.backfill(second.id).takeIf { it > 0 }?.let { rows.showMatched(it, second.name) }
        render()
    }

    private fun confirmSolo(name: String) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setCustomTitle(stickerTitle(R.drawable.blob_question, "Switch to Just me?"))
            .setMessage("$name's weigh-ins will be held back, and you'll be asked \"Whose?\" for each one. Their weigh-ins so far are kept.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Switch") { _, _ -> ModePrefs.set(this, PeopleMode.SOLO); render() }
            .show()
        dialog.fillConfirm()
    }

    private fun personRow(p: Person, startCenti: Int, hcAvailable: Boolean): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(16), 0, dp(16))
            setOnClickListener { editPerson(p) }
        }
        row.addView(text(initials(p.name), 14f, p.textAttr(), bold = true).apply {
            gravity = Gravity.CENTER; fill(if (p.order == 0) R.attr.bl_ownerTint else R.attr.bl_secondTint, 20)
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lines.addView(text(p.name + if (p.isMe) " (Me)" else "", 16f, R.attr.bl_text).apply {
            if (p.isMe) text = android.text.SpannableStringBuilder(p.name).append(" (Me)").also {
                it.setSpan(android.text.style.ForegroundColorSpan(token(R.attr.bl_textMuted)), p.name.length, it.length, 0)
            }
        })
        lines.addView(text(when { !p.isMe -> "Saved in Blob-log only"; hcAvailable -> "Sent to Health Connect"; else -> "Health Connect isn't available on this phone" }, 12f, R.attr.bl_textMuted))
        val goal = p.goalCenti?.let { " · Goal %.2f kg".format(Locale.ROOT, it / 100.0) }.orEmpty()
        lines.addView(text("Started at %.2f kg".format(Locale.ROOT, startCenti / 100.0) + goal, 12f, R.attr.bl_textMuted))
        row.addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(text("›", 18f, R.attr.bl_textMuted))
        return row
    }

    /** [t] null is the Match phone row. */
    private fun themeRow(t: AppTheme?, title: String, desc: String, selected: Boolean): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { if (t == null) ThemePrefs.setMatchPhone(this@SettingsActivity, true) else ThemePrefs.set(this@SettingsActivity, t); recreate() }
        }
        row.addView(RadioButton(this).apply { isChecked = selected; isClickable = false })
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lines.addView(text(title, 16f, R.attr.bl_text))
        lines.addView(text(desc, 12f, R.attr.bl_textMuted))
        row.addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
        if (t == null) { row.addView(halfDot(), LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) }); return row }
        val themed = ContextThemeWrapper(this, t.style) // dots show that theme's colours on any background
        for (attr in listOf(R.attr.bl_select, R.attr.bl_ownerDot, R.attr.bl_secondDot)) {
            row.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(themed.token(attr)); setStroke(dp(1), themed.token(R.attr.bl_divider))
                }
            }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) })
        }
        return row
    }

    /** Left half white, right half Dark's background: the Light and Dark themes in one dot. */
    private fun halfDot() = object : View(this) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: android.graphics.Canvas) {
            val w = dp(1).toFloat(); val r = android.graphics.RectF(w / 2, w / 2, width - w / 2, height - w / 2)
            p.style = android.graphics.Paint.Style.FILL
            p.color = 0xFFFFFFFF.toInt(); canvas.drawArc(r, 90f, 180f, true, p)
            p.color = 0xFF16131D.toInt(); canvas.drawArc(r, -90f, 180f, true, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = w; p.color = token(R.attr.bl_divider)
            canvas.drawOval(r, p)
        }
    }

    private fun lightChips() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(text("Light theme:", 13f, R.attr.bl_textMuted), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(30); marginEnd = dp(8) })
        for (t in listOf(AppTheme.COLOURFUL, AppTheme.CALM)) {
            addView(text(t.name.lowercase().replaceFirstChar { it.uppercase() }, 14f, R.attr.bl_text).apply {
                gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0)
                fill(if (t == ThemePrefs.lightTheme(this@SettingsActivity)) R.attr.bl_ownerTint else R.attr.bl_divider, 16, inset = true)
                setOnClickListener { ThemePrefs.setLightTheme(this@SettingsActivity, t); recreate() }
            }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
        }
    }

    private fun editPerson(p: Person?) = personDialog(p, onSaved = { n, matched ->
        if (matched > 0) rows.showMatched(matched, n)
        render()
    })

    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun text(t: String, size: Float, attr: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(token(attr))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
}
