package app.bloblog

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/** A dialog's title with a sticker above it. */
fun ComponentActivity.stickerTitle(sticker: Int, title: String) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(24), dp(24), dp(24), 0)
    addView(ImageView(this@stickerTitle).apply {
        setImageResource(sticker); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(56), dp(56)))
    addView(TextView(this@stickerTitle, null, 0, com.google.android.material.R.style.MaterialAlertDialog_Material3_Title_Text).apply { text = title })
}

/** Makes a shown dialog's confirm button the filled pill (DESIGN.md Dialogs). */
fun androidx.appcompat.app.AlertDialog.fillConfirm(fillAttr: Int = R.attr.bl_select, textAttr: Int = R.attr.bl_onSelect) =
    getButton(android.app.AlertDialog.BUTTON_POSITIVE).run {
        fill(fillAttr, 20)
        backgroundTintList = null // Material's text button tints its background transparent, which would hide the pill
        setTextColor(context.token(textAttr))
    }

/**
 * Add ([p] null) or edit a person. Adding switches to Two people and backfills (spec §5.8, §7.3).
 * [onSaved] gets the name and the number of earlier weigh-ins matched; [onCancel] runs on Cancel or back.
 */
fun ComponentActivity.personDialog(p: Person?, onCancel: () -> Unit = {}, firstPerson: Boolean = false, onSaved: (name: String, matched: Int) -> Unit) {
    val name = EditText(this).apply { hint = "Name"; setText(p?.name ?: "") }
    val weight = EditText(this).apply {
        hint = if (firstPerson) "Current weight (kg)" else "Starting weight (kg)"
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        if (p != null) setText("%.2f".format(Locale.ROOT, Db.get(this@personDialog).startWeight(p.id) / 100.0))
    }
    val goal = EditText(this).apply {
        hint = "Goal (kg, optional)"
        inputType = weight.inputType
        p?.goalCenti?.let { setText("%.2f".format(Locale.ROOT, it / 100.0)) }
    }
    val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0)
        if (firstPerson) addView(ImageView(this@personDialog).apply { setImageResource(R.drawable.blob_wave); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        for (f in listOfNotNull(name, weight, goal.takeIf { !firstPerson })) { // setup doesn't ask for a goal
            // An empty field shows its hint; once filled, the label says what it is. TalkBack reads the hint either way.
            val label = TextView(this@personDialog).apply {
                text = f.hint; textSize = 12f; setTextColor(token(R.attr.bl_textMuted)); setPadding(dp(4), dp(8), 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            fun update() { label.visibility = if (f.text.isEmpty()) View.INVISIBLE else View.VISIBLE }
            f.doAfterTextChanged { update() }; update()
            addView(label); addView(f)
        }
    }
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(if (firstPerson) "Who uses the scale?" else if (p == null) "Add person" else "Edit person")
        .setView(ScrollView(this).apply { addView(form) }) // three fields with large text and the keyboard up
        .setPositiveButton(if (firstPerson) "Next" else "Save", null) // real handler below, so invalid input keeps the dialog open
        .apply {
            if (firstPerson) setCancelable(false)
            else { setNegativeButton("Cancel") { _, _ -> onCancel() }; setOnCancelListener { onCancel() } }
        }
        .show()
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val kg = weight.text.toString().replace(',', '.').toDoubleOrNull()
        val goalKg = goal.text.toString().replace(',', '.').toDoubleOrNull()
        when {
            name.text.isBlank() -> name.error = "Enter a name."
            kg == null || kg < 20 || kg > 250 -> weight.error = "Enter a weight between 20 and 250 kg."
            goal.text.isNotBlank() && (goalKg == null || goalKg !in 20.0..250.0) -> goal.error = "Enter a weight between 20 and 250 kg."
            else -> {
                val db = Db.get(this); val n = name.text.toString().trim(); val centi = Math.round(kg * 100).toInt()
                val goalCenti = goalKg?.let { Math.round(it * 100).toInt() }
                dialog.setOnCancelListener(null)
                dialog.dismiss()
                if (p != null) { db.updatePerson(p.id, n, centi, goalCenti); onSaved(n, 0) }
                else if (firstPerson) { db.addPerson(n, centi, isMe = true); onSaved(n, 0) }
                else {
                    db.addPerson(n, centi, isMe = false, goalCenti = goalCenti)
                    ModePrefs.set(this, PeopleMode.DUO)
                    onSaved(n, db.backfill(db.people().last().id))
                }
            }
        }
    }
}
