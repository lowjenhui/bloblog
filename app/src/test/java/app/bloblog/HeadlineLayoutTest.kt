package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Just me puts ⚙ in the headline: it must stay on a small screen with large text or a long name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths
class HeadlineLayoutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun freshDb() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db")
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun check(name: String, fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        Db(context).apply {
            addPerson(name, 10570, true)
            writableDatabase.insert("reading", null, ContentValues().apply {
                put("taken_at", System.currentTimeMillis() - 5 * 86_400_000L); put("weight_centi", 10570); put("scale_id", "s"); put("raw_hex", "")
                put("person_id", 1); put("hc_written", 1)
            })
        }
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val content = a.findViewById<View>(android.R.id.content)
        val dm = a.resources.displayMetrics
        content.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        content.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val button = a.findViewById<View>(R.id.headlineSettings)
        val row = button.parent as ViewGroup
        assertTrue("row ${row.width}", row.width == (360 * dm.density).toInt())
        assertTrue("right ${button.right} of ${row.width - row.paddingRight}", button.right <= row.width - row.paddingRight)
        assertTrue("width ${button.width}", button.width >= (48 * dm.density).toInt())
    }

    @Test fun settingsButtonFits() = check("Alex", 1f)
    @Test fun settingsButtonFitsLargeText() = check("Alex", 1.3f)
    @Test fun settingsButtonFitsLargestText() = check("Alex", 2f)
    @Test fun settingsButtonFitsLongName() = check("Abcdefghijklmnopqrstuvwxyzabcdefghijklmn", 1f)
}
