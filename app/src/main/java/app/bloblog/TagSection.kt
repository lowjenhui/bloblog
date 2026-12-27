package app.bloblog

import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal const val TAG_MAX = 20
internal const val NOTE_MAX = 200

/** The row sheet's tags and note for one weigh-in. Each change is saved at once, then [onChanged] runs. */
internal fun ComponentActivity.tagSection(readingId: Long, onChanged: () -> Unit): View {
    val section = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    fun text(s: String, attr: Int, sp: Float = 14f) = TextView(this).apply { text = s; textSize = sp; setTextColor(token(attr)) }

    fun draw() {
        val db = Db.get(this)
        val details = db.details()[readingId]
        val on = details?.tags.orEmpty().mapTo(HashSet()) { it.id }
        section.removeAllViews()
        section.addView(text("What happened the day before?", R.attr.bl_textMuted, 12f).apply { setPadding(0, dp(16), 0, dp(4)) })

        // Minimum sizes, not fixed ones, so large text isn't clipped.
        fun TextView.show(sel: Boolean) {
            isSelected = sel
            setTextColor(token(if (sel) R.attr.bl_onSelect else R.attr.bl_onGrey))
            fill(if (sel) R.attr.bl_select else R.attr.bl_surfaceGrey, 20, inset = true)
        }
        fun chip(label: String, selected: Boolean) = text(label, R.attr.bl_onGrey).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(48); setPadding(dp(16), dp(4), dp(16), dp(4))
            show(selected)
        }
        val chips = ChipGroup(this).apply { chipSpacingHorizontal = dp(8); chipSpacingVertical = 0 }
        // A removed tag is still offered on a weigh-in that has it.
        for (t in db.tags().filter { !it.hidden || it.id in on }) chips.addView(chip(t.name, t.id in on).apply {
            setOnClickListener {
                val sel = !isSelected
                db.setTag(readingId, t.id, sel)
                show(sel) // in place, not redrawn: TalkBack keeps its place
                onChanged()
            }
            if (!t.hidden) {
                setOnLongClickListener { confirmRemove(t) { draw(); onChanged() }; true }
                ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK, "Remove from list", null)
            }
        })
        chips.addView(chip("+ Add tag", false).apply {
            setOnClickListener {
                field("Tag", "", "Add", TAG_MAX, dropped = ';') { name ->
                    if (name.isEmpty()) return@field "Enter a tag."
                    db.setTag(readingId, db.addTag(name), true)
                    draw(); onChanged(); null
                }
            }
        })
        section.addView(chips, LinearLayout.LayoutParams(-1, -2))

        val note = details?.note
        section.addView(text(if (note == null) "✎ Add a note" else "✎ $note", R.attr.bl_text).apply {
            gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48)
            setOnClickListener {
                field(null, note.orEmpty(), "Save", NOTE_MAX) { s -> db.setNote(readingId, s); draw(); onChanged(); null }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
    draw()
    return section
}

/** A one-field dialog. [onOk] gets the trimmed text and returns an error to keep the dialog open, or null. */
private fun ComponentActivity.field(hint: String?, value: String, ok: String, max: Int, dropped: Char? = null, onOk: (String) -> String?) {
    val input = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setHorizontallyScrolling(false); maxLines = 6 // one paragraph that wraps
        val drop = InputFilter { s, from, to, _, _, _ ->
            s.subSequence(from, to).takeIf { dropped != null && dropped in it }?.filter { it != dropped }
        }
        filters = arrayOf(drop, InputFilter.LengthFilter(max))
        setText(value); setSelection(text.length)
    }
    val form = FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(input) }
    val dialog = MaterialAlertDialogBuilder(this)
        .setView(form)
        .setNegativeButton("Cancel", null)
        .setPositiveButton(ok, null) // real handler below, so invalid input keeps the dialog open
        .show()
    dialog.fillConfirm()
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val error = onOk(input.text.toString().replace('\n', ' ').trim()) // a pasted line break would cut off the History line
        if (error == null) dialog.dismiss() else input.error = error
    }
}

private fun ComponentActivity.confirmRemove(t: Tag, removed: () -> Unit) {
    MaterialAlertDialogBuilder(this)
        .setTitle("Remove \"${t.name}\" from the list?")
        .setMessage("Weigh-ins that have it keep it.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Remove") { _, _ -> Db.get(this).hideTag(t.id); removed() }
        .show()
        .fillConfirm()
}
