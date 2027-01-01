package app.bloblog

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * One nap: whose it is, its minutes and its clips.
 * A plain ScrollView is enough for at most 130 clips, and marking or labelling changes views in place,
 * so the scroll position stays.
 */
class NapActivity : ComponentActivity() {
    internal val rows = RowActions(this) {}
    private var napId = 0L
    private lateinit var col: LinearLayout
    private lateinit var player: ClipPlayer
    private var dialog: AlertDialog? = null
    private var clips = listOf<SnoreClip>()
    private var loudest: Long? = null
    private var labelling = false
    private val playButtons = HashMap<Long, TextView>()
    private val headings = HashMap<ClipKind, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        super.onCreate(savedInstanceState)
        napId = intent.getLongExtra(EXTRA_NAP_ID, 0)
        val store = ClipStore(this, Db.get(this))
        player = ClipPlayer(lifecycleScope, store::read, { rows.toast("This clip isn't on this phone.", null) }) {
            playButtons.forEach { (id, view) -> showPlaying(view, clips.first { it.id == id }) }
        }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        // the id lets the scroll position survive rotation
        setContentView(ScrollView(this).apply { id = android.R.id.list; fitsSystemWindows = true; addView(col) })
        render()
    }

    override fun onStart() {
        super.onStart()
        render() // the recording may have added clips, or ended
    }

    override fun onStop() {
        player.stop()
        super.onStop()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun render() {
        val db = Db.get(this)
        val nap = db.naps().firstOrNull { it.id == napId } ?: return finish()
        val duo = ModePrefs.get(this, db) == PeopleMode.DUO
        labelling = duo && nap.who == BOTH
        clips = db.clips(napId)
        loudest = clips.filter { it.kind == ClipKind.SNORE }.maxByOrNull { it.loudness }?.id
        col.removeAllViews()
        playButtons.clear()
        headings.clear()

        col.addView(titleBar(dayText(nap.startedAt)))
        if (duo) col.addView(whoRow(nap, db.people()), top(8))
        col.addView(label("Snoring ${minText(nap.snoreMs)}", 14f, R.attr.bl_text), top(8))
        for (line in listOfNotNull(
            endText(nap),
            "Microphone was blocked for ${minText(nap.blockedMs)}".takeIf { nap.blockedMs >= 1_000 },
            "Clips were deleted to save space.".takeIf { nap.clipsDeleted > 0 },
            "Not enough space to save clips.".takeIf { nap.clipsSkipped > 0 },
            "No snores heard.".takeIf { nap.snoreMs == 0L },
        )) col.addView(label(line, 14f, R.attr.bl_textMuted), top(4))

        section(ClipKind.SNORE, db)
        section(ClipKind.OTHER, db)

        if (nap.id != SnoreService.runningNap) col.addView(label("🗑 Delete recording", 14f, R.attr.bl_text).apply {
            gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48)
            setOnClickListener { confirmDelete() }
        }, top(24))
    }

    private fun top(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(dp) }

    private fun whoRow(nap: Nap, people: List<Person>) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(label(whoText(nap.who, people).orEmpty(), 16f, R.attr.bl_text, bold = true),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        addView(pill("Change") {
            if (dialog?.isShowing == true) return@pill
            dialog = whoDialog(people, nap.who) { Db.get(this@NapActivity).setNapWho(napId, it); render() }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun section(kind: ClipKind, db: Db) {
        val mine = clips.filter { it.kind == kind }
        if (mine.isEmpty()) return
        val heading = label("", 16f, R.attr.bl_text, bold = true).apply { isAccessibilityHeading = true }
        headings[kind] = heading
        col.addView(heading, top(24))
        showHeading(kind)
        val people = db.people()
        mine.forEachIndexed { i, clip ->
            col.addView(clipRow(clip, people), top(4))
            if (i < mine.lastIndex) col.addView(View(this).apply { fill(R.attr.bl_divider) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(4) })
        }
    }

    private fun showHeading(kind: ClipKind) {
        val mine = clips.filter { it.kind == kind }
        val wrong = mine.count { it.marked }
        val labelled = if (labelling && kind == ClipKind.SNORE) mine.count { it.who != null } else 0
        headings[kind]?.text = listOfNotNull(
            "${if (kind == ClipKind.SNORE) "Snores" else "Other sounds"} (${mine.size})",
            "$wrong marked wrong".takeIf { wrong > 0 },
            "$labelled labelled".takeIf { labelled > 0 },
        ).joinToString(" · ")
    }

    /** Reads the clips again after a mark or a label, and updates the headings in place. */
    private fun changed() {
        clips = Db.get(this).clips(napId)
        headings.keys.forEach(::showHeading)
    }

    private fun showPlaying(view: TextView, clip: SnoreClip) {
        val playing = player.playing == clip.id
        val loud = clip.id == loudest
        view.text = "${if (playing) "■" else "▶"} ${clockText(clip.at)}" + if (loud) "   loudest" else ""
        view.contentDescription = "${if (playing) "Stop" else "Play"} ${clockText(clip.at)}" + if (loud) ", loudest" else ""
    }

    private fun clipRow(clip: SnoreClip, people: List<Person>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val play = label("", 14f, R.attr.bl_text).apply {
            gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); minWidth = dp(48)
            setOnClickListener { player.toggle(clip) }
        }
        playButtons[clip.id] = play
        showPlaying(play, clip)
        var marked = clip.marked
        val mark = choiceChip(if (clip.kind == ClipKind.SNORE) "Not a snore" else "That was a snore", marked) {}
        mark.setOnClickListener {
            marked = !marked
            Db.get(this).markClip(clip.id, marked)
            mark.showSelected(marked)
            changed()
        }
        // Large text puts the mark under the time.
        val large = resources.configuration.fontScale > 1.3f
        row.addView(LinearLayout(this).apply {
            orientation = if (large) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (!large) gravity = Gravity.CENTER_VERTICAL
            addView(play, if (large) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(mark, LinearLayout.LayoutParams(-2, -2))
        })
        if (labelling && clip.kind == ClipKind.SNORE) row.addView(labelChips(clip, people))
        return row
    }

    /** Who this snore was. Tapping the chosen one again clears it. */
    private fun labelChips(clip: SnoreClip, people: List<Person>) = ChipGroup(this).apply {
        chipSpacingHorizontal = dp(8); chipSpacingVertical = 0
        var who = clip.who
        val chips = mutableListOf<Pair<Long, TextView>>()
        for ((id, name) in people.map { it.id to it.name } + (BOTH to "Both")) {
            val chip = choiceChip(name, who == id) {
                who = if (who == id) null else id
                Db.get(this@NapActivity).labelClip(clip.id, who)
                chips.forEach { (other, view) -> view.showSelected(who == other) }
                changed()
            }
            chips.add(id to chip)
            addView(chip)
        }
    }

    private fun confirmDelete() {
        if (dialog?.isShowing == true) return
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Delete this recording?")
            .setMessage("Its clips are deleted too. This can't be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                player.stop()
                ClipStore(this, Db.get(this)).deleteNap(napId)
                finish()
            }
            .show()
            .also { it.fillConfirm(R.attr.bl_danger, R.attr.bl_onDanger) }
    }

    companion object {
        const val EXTRA_NAP_ID = "nap_id"
    }
}
