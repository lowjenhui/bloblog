package app.bloblog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws for real, because these faults are only visible in the pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class DialogLooksTest {
    /** Material's text button has a transparent tint, which hid the pill. */
    @Test fun confirmButtonIsFilled() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val d: AlertDialog = MaterialAlertDialogBuilder(a).setPositiveButton("Delete", null).show()
        d.fillConfirm(R.attr.bl_danger, R.attr.bl_onDanger)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val b = d.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        val root = d.window!!.decorView // the whole dialog, as the screen shows it
        val pic = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(pic))
        val (x, y) = IntArray(2).also { b.getLocationInWindow(it) }
        assertEquals(a.token(R.attr.bl_danger), pic.getPixel(x + b.width / 2, y + b.height / 8)) // above the text
    }

    /** Android tinted them grey, which hid the grey tag chips. */
    @Test fun sheetsAndDialogsAreWhiteInLightThemes() {
        for (theme in listOf(AppTheme.COLOURFUL, AppTheme.CALM)) {
            ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("theme", theme.name).commit()
            val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
            val alert = MaterialAlertDialogBuilder(a).setMessage("Hello").setPositiveButton("OK", null).show()
            val sheet = BottomSheetDialog(a).apply { setContentView(View(a).apply { minimumHeight = a.dp(200) }); show() }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val panel = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
            for ((name, v) in listOf("dialog" to alert.window!!.decorView, "sheet" to panel)) {
                val pic = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(pic))
                assertEquals("$theme $name", Color.WHITE, pic.getPixel(v.width / 2, v.height / 2))
            }
        }
    }
}
