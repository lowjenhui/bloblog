package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val head = "date,time,weight_kg,person,in_health_connect\n"
    private val twoRows = head + "2023-11-14,22:13,65.00,Alex,no\n2023-11-14,22:15,55.00,Sam Lee,no\n"

    private fun csvUri(bytes: ByteArray): android.net.Uri =
        android.net.Uri.fromFile(java.io.File(context.cacheDir, "in.csv").apply { writeBytes(bytes) })

    /** The file is read off the main thread, so wait for what the screen does with it. */
    private fun await(done: () -> Boolean) {
        repeat(500) { shadowOf(android.os.Looper.getMainLooper()).idle(); if (done()) return; Thread.sleep(10) }
        throw AssertionError("timed out")
    }

    private fun restoring(csv: String): SettingsActivity {
        Db(context).addPerson("Alex", 6500, true); ModePrefs.set(context, PeopleMode.SOLO)
        ShadowDialog.reset()
        return settings().also { it.startRestore(csvUri(csv.toByteArray())) }
    }

    @Test fun restoreDialogTexts() {
        val many = RestoreSummary(188, 24, listOf("Alex" to 150, "Sam Lee" to 35, null to 3), "Sam Lee")
        assertEquals("Restore 188 weigh-ins?", restoreTitle(many))
        assertEquals("Alex 150 · Sam Lee 35 · no name 3\nSam Lee will be added as the second person.\n24 more are already here and will be skipped.", restoreBody(many))
        val one = RestoreSummary(1, 1, listOf("Alex" to 1), null)
        assertEquals("Restore 1 weigh-in?", restoreTitle(one))
        assertEquals("Alex 1\n1 more is already here and will be skipped.", restoreBody(one))
        assertEquals("Alex 2", restoreBody(RestoreSummary(2, 0, listOf("Alex" to 2), null)))
    }

    @Test fun restoreCancelChangesNothing() {
        restoring(twoRows)
        await { ShadowDialog.getLatestDialog() != null }
        val d = ShadowDialog.getLatestDialog()
        assertNotNull(text(d.window!!.decorView, "Restore 2 weigh-ins?"))
        d.findViewById<View>(android.R.id.button2).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, Db(context).latest().size)
        assertEquals(1, Db(context).people().size)
        assertEquals(PeopleMode.SOLO, ModePrefs.get(context, Db(context)))
    }

    @Test fun restoreConfirmedAdds() {
        val a = restoring(twoRows)
        await { ShadowDialog.getLatestDialog() != null }
        ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button1).performClick()
        await { a.rows.lastMessage != null }
        assertEquals("Restored 2 weigh-ins", a.rows.lastMessage)
        assertEquals(2, Db(context).latest().size)
        assertEquals(PeopleMode.DUO, ModePrefs.get(context, Db(context)))
        assertNotNull(text(root(a), "Restore weigh-ins (CSV)")); assertNotNull(text(root(a), "Adds weigh-ins from a downloaded file."))
        assertNotNull(text(root(a), "Saved in Blob-log only")) // the added person shows straight away
    }

    @Test fun notABlobLogFile() {
        val a = restoring("hello\n")
        val message = "That isn't a Blob-log CSV. Nothing was restored."
        await { a.rows.lastMessage != null }
        assertEquals(message, a.rows.lastMessage)
        val tooBig = twoRows.toByteArray() + ByteArray(20 * 1024 * 1024) { '\n'.code.toByte() }
        val notUtf8 = head.toByteArray() + "2023-11-14,22:13,65.00,Jos".toByteArray() + 0xE9.toByte() + ",no\n".toByteArray()
        for (bytes in listOf(tooBig, notUtf8)) {
            a.rows.toast("", null)
            a.startRestore(csvUri(bytes))
            await { a.rows.lastMessage != "" }
            assertEquals(message, a.rows.lastMessage)
        }
        assertNull(ShadowDialog.getLatestDialog())
        assertEquals(0, Db(context).latest().size)
    }

    @Test fun nothingToRestore() {
        val a = restoring(head)
        await { a.rows.lastMessage != null }
        assertEquals("Nothing to restore. Those weigh-ins are already here.", a.rows.lastMessage)
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test fun restoreFailureSaysNothingChanged() {
        val a = restoring(twoRows)
        await { ShadowDialog.getLatestDialog() != null }
        Db.get(context).writableDatabase.execSQL("CREATE TRIGGER boom BEFORE INSERT ON reading BEGIN SELECT RAISE(ABORT, 'boom'); END")
        ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button1).performClick()
        await { a.rows.lastMessage != null }
        assertEquals("Couldn't restore the file. Nothing was changed.", a.rows.lastMessage)
        assertEquals(1, Db(context).people().size)
        assertEquals(PeopleMode.SOLO, ModePrefs.get(context, Db(context)))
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

    private fun fields(d: android.app.Dialog) = views(d.window!!.decorView).filterIsInstance<EditText>()
    private fun save(d: android.app.Dialog) { d.findViewById<View>(android.R.id.button1).performClick(); shadowOf(android.os.Looper.getMainLooper()).idle() }

    private fun editAlex(a: SettingsActivity): android.app.Dialog {
        (text(root(a), "Alex (Me)")!!.parent.parent as View).performClick()
        return ShadowDialog.getLatestDialog()
    }

    @Test fun filledFieldsShowTheirLabels() {
        Db(context).addPerson("Alex", 6630, true)
        val d = editAlex(settings())
        fun shown(label: String) = text(d.window!!.decorView, label)?.visibility == android.view.View.VISIBLE
        assertTrue(shown("Name")); assertTrue(shown("Starting weight (kg)"))
        assertFalse(shown("Goal (kg, optional)")) // empty: the field itself says it
        fields(d)[2].setText("63")
        assertTrue(shown("Goal (kg, optional)"))
    }

    @Test fun goalSavedAndCleared() {
        Db(context).addPerson("Alex", 6630, true)
        val a = settings()
        assertNotNull(text(root(a), "Started at 66.30 kg"))
        var d = editAlex(a)
        assertEquals("Goal (kg, optional)", fields(d)[2].hint.toString())
        assertEquals("", fields(d)[2].text.toString())
        fields(d)[2].setText("63"); save(d)
        assertEquals(6300, Db(context).me()!!.goalCenti)
        assertNotNull(text(root(a), "Started at 66.30 kg \u00b7 Goal 63.00 kg"))
        d = editAlex(a)
        assertEquals("63.00", fields(d)[2].text.toString())
        fields(d)[2].setText(""); save(d)
        assertNull(Db(context).me()!!.goalCenti)
        assertNotNull(text(root(a), "Started at 66.30 kg"))
    }

    @Test fun goalOutOfRangeRejected() {
        Db(context).addPerson("Alex", 6630, true)
        val d = editAlex(settings())
        for (bad in listOf("19.99", "250.01", ".")) {
            fields(d)[2].error = null
            fields(d)[2].setText(bad); save(d)
            assertEquals(bad, "Enter a weight between 20 and 250 kg.", fields(d)[2].error?.toString())
            assert(d.isShowing)
        }
        assertNull(Db(context).me()!!.goalCenti)
    }

    @Test fun addPersonTakesGoal() {
        Db(context).addPerson("Alex", 6500, true); ModePrefs.set(context, PeopleMode.DUO)
        text(root(settings()), "+ Add person")!!.performClick()
        val d = ShadowDialog.getLatestDialog()
        fields(d)[0].setText("Sam Lee"); fields(d)[1].setText("55"); fields(d)[2].setText("53,5"); save(d)
        assertEquals(5350, Db(context).people().last().goalCenti)
    }

    @Test fun setupDoesNotAskForGoal() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        assertEquals(listOf("Name", "Current weight (kg)"), fields(ShadowDialog.getLatestDialog()).map { it.hint.toString() })
    }
}
