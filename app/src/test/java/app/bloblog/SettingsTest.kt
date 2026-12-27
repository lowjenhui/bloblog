package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun fresh() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db")
        ThemePrefs.set(context, AppTheme.COLOURFUL)
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun text(root: View, t: String) = views(root).firstOrNull { (it as? TextView)?.text?.toString() == t }
    private fun settings() = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
    private fun root(a: SettingsActivity) = a.findViewById<View>(android.R.id.content)

    @Test fun addPersonRunsBackfill() {
        Db(context).addPerson("Alex", 6500, true); ModePrefs.set(context, PeopleMode.DUO)
        Db(context).writableDatabase.insert("reading", null, ContentValues().apply {
            put("taken_at", 1_700_000_000_000L); put("weight_centi", 5500); put("scale_id", "s"); put("raw_hex", "")
        })
        val a = settings()
        text(root(a), "+ Add person")!!.performClick()
        val d = ShadowDialog.getLatestDialog()
        val fields = views(d.window!!.decorView).filterIsInstance<EditText>()
        fields[0].setText("Sam Lee"); fields[1].setText("55")
        d.findViewById<View>(android.R.id.button1).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, Db(context).people().size)
        assertNull(Db(context).unassigned().firstOrNull())
        assertEquals("Matched 1 earlier weigh-in to Sam Lee", a.rows.lastMessage)
    }

    @Test fun addHiddenAtTwo() {
        Db(context).addPerson("Alex", 6500, true); ModePrefs.set(context, PeopleMode.DUO)
        assertNotNull(text(root(settings()), "+ Add person"))
        Db(context).addPerson("Sam Lee", 5500, false)
        assertNull(text(root(settings()), "+ Add person"))
    }

    @Test fun themeChoiceSaved() {
        Db(context).addPerson("Alex", 6500, true)
        (text(root(settings()), "Dark")!!.parent.parent as View).performClick()
        assertEquals(AppTheme.DARK, ThemePrefs.get(context))
    }

    @Test fun matchPhoneShowsLightChips() {
        Db(context).addPerson("Alex", 6500, true)
        assertNull(text(root(settings()), "Light theme:"))
        (text(root(settings()), "Match phone")!!.parent.parent as View).performClick()
        assertEquals(true, ThemePrefs.matchPhone(context))
        val r = root(settings())
        assertNotNull(text(r, "Light theme:"))
        // the chip sits above the Calm theme row, so it is the first "Calm"
        views(r).first { (it as? TextView)?.text?.toString() == "Calm" }.performClick()
        assertEquals(AppTheme.CALM, ThemePrefs.lightTheme(context))
    }

    @Test fun themeChangeKeepsTabAndRange() {
        Db(context).addPerson("Alex", 6500, true); Db(context).addPerson("Sam Lee", 5500, false)
        val jing = Db(context).people().last().id
        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { it.selectTab(jing); it.range = Range.YEAR }
        ThemePrefs.set(context, AppTheme.DARK)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        scenario.onActivity {
            assertEquals(jing, it.tab)
            assertEquals(Range.YEAR, it.range)
            assertEquals(AppTheme.DARK, it.createdTheme)
        }
    }

    @Test fun peopleNoteSitsAboveAppearance() {
        Db(context).addPerson("Alex", 6500, true)
        val all = views(root(settings()))
        val note = all.indexOfFirst { (it as? TextView)?.text?.startsWith("Weigh-ins far from your weight") == true }
        val appearance = all.indexOfFirst { (it as? TextView)?.text?.toString() == "Appearance" }
        assert(note in 0 until appearance) { "note at $note, Appearance at $appearance" }
    }

    @Test fun dataRowExists() {
        val r = root(settings())
        assertNotNull(text(r, "Data")); assertNotNull(text(r, "Download weigh-ins (CSV)")); assertNotNull(text(r, "Everyone's weigh-ins, one row each."))
    }

    @Test fun scaleRowWhenPairedAndNot() {
        Db(context).addPerson("Alex", 6500, true)
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = c.get()
        val all = views(root(a)).map { (it as? TextView)?.text?.toString() }
        assert(all.indexOf("Appearance") < all.indexOf("Scale") && all.indexOf("Scale") < all.indexOf("Data")) { "$all" }
        assertNotNull(text(root(a), "Not listening: Bluetooth isn't allowed · no weigh-ins caught yet"))
        assertNull(text(root(a), "Use a different scale ›"))
        text(root(a), "Find your scale ›")!!.performClick()
        assertEquals(FindScaleActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        ScalePrefs.set(context, "ed673986b4d7")
        c.pause().resume() // back from Find your scale
        assertNotNull(text(root(a), "Use a different scale ›"))
        assertNull(text(root(a), "Find your scale ›"))
    }

    private fun justMeTapped(): android.app.Dialog {
        Db(context).addPerson("Alex", 6500, true); Db(context).addPerson("Sam Lee", 5500, false)
        ModePrefs.set(context, PeopleMode.DUO)
        text(root(settings()), "Just me")!!.performClick()
        return ShadowDialog.getLatestDialog()
    }

    @Test fun justMeAsksFirst() {
        val d = justMeTapped()
        assertNotNull(text(d.window!!.decorView, "Switch to Just me?"))
        assertEquals(PeopleMode.DUO, ModePrefs.get(context, Db(context)))
        d.findViewById<View>(android.R.id.button2).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(PeopleMode.DUO, ModePrefs.get(context, Db(context)))
    }

    @Test fun justMeSwitchConfirmed() {
        justMeTapped().findViewById<View>(android.R.id.button1).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(PeopleMode.SOLO, ModePrefs.get(context, Db(context)))
    }
}
