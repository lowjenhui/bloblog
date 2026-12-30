package app.bloblog

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws for real, because the fault is only visible in the pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class DialogPillTest {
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
}
