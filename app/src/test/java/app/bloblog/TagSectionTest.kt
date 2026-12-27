package app.bloblog

import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagSectionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val heading = "What happened the day before?"

    @Before fun fresh() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db")
        db().addPerson("Alex", 6500, true); db().addPerson("Sam Lee", 5500, false)
    }

    private fun db() = Db.get(context)
    private fun add(personId: Long?, at: Long = 1_700_000_000_000L): Long = db().writableDatabase.insert("reading", null, ContentValues().apply {
        put("taken_at", at); put("weight_centi", 6570); put("scale_id", "s"); put("raw_hex", ""); put("person_id", personId); put("hc_written", 0)
    })
    private val alex get() = db().people().first { it.isMe }.id
    private val sam get() = db().people().first { !it.isMe }.id
    private fun home() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun views(d: Dialog) = views(d.window!!.decorView)
    private fun find(d: Dialog, t: String) = views(d).filterIsInstance<TextView>().firstOrNull { it.text.toString() == t }
    private fun chip(d: Dialog, t: String) = find(d, t) ?: throw AssertionError("no $t")
    private val latest get() = ShadowDialog.getLatestDialog()

    private fun sheet(a: MainActivity, id: Long): Dialog { a.rows.openRowSheet(id); idle(); return latest }
    private fun press(d: Dialog, button: Int = android.R.id.button1) { d.findViewById<View>(button).performClick(); idle() }
    private fun tagsOf(id: Long) = db().details()[id]?.tags?.map { it.name }.orEmpty()

    /** Types [text] in the dialog opened by tapping [row] and presses its confirm button. */
    private fun enter(sheet: Dialog, row: String, text: String): Dialog {
        chip(sheet, row).performClick(); idle()
        val d = latest
        views(d).filterIsInstance<EditText>().single().setText(text)
        press(d)
        return d
    }

    @Test fun tapTogglesAndSaves() {
        val id = add(alex)
        val s = sheet(home(), id)
        assertNotNull(find(s, heading))
        val travel = chip(s, "Travel")
        assertFalse(travel.isSelected)
        travel.performClick()
        assertTrue(travel.isSelected); assertEquals(listOf("Travel"), tagsOf(id))
        travel.performClick()
        assertFalse(travel.isSelected); assertTrue(tagsOf(id).isEmpty())
        assertTrue(s.isShowing)
        val min = 48 * context.resources.displayMetrics.density
        assertTrue(travel.minHeight >= min && travel.minWidth >= min)
    }

    @Test fun sectionSitsAboveMoveTo() {
        val s = sheet(home(), add(alex))
        val t = views(s).filterIsInstance<TextView>().map { it.text.toString() }
        val order = listOf(heading, "Ate out", "Late dinner", "Alcohol", "Travel", "Ill", "Exercise", "Poor sleep", "+ Add tag", "\u270e Add a note", "Move to")
        assertEquals(order, t.filter { it in order })
    }

    @Test fun unassignedHasNoTags() {
        val s = sheet(home(), add(null))
        assertNull(find(s, heading)); assertNull(find(s, "Travel")); assertNull(find(s, "\u270e Add a note"))
    }

    @Test fun addTagSwitchesItOn() {
        val id = add(alex)
        val s = sheet(home(), id)
        val d = enter(s, "+ Add tag", " Sauna ")
        assertFalse(d.isShowing)
        assertEquals(listOf("Sauna"), tagsOf(id))
        assertTrue(chip(s, "Sauna").isSelected)
    }

    @Test fun addExistingTagSwitchesItOn() {
        val id = add(alex)
        val s = sheet(home(), id)
        enter(s, "+ Add tag", "travel")
        assertEquals(listOf("Travel"), tagsOf(id))
        assertEquals(7, db().tags().size)
        assertTrue(chip(s, "Travel").isSelected)
    }

    @Test fun addTagRejectsEmptyLongAndSemicolon() {
        val id = add(alex)
        val s = sheet(home(), id)
        chip(s, "+ Add tag").performClick(); idle()
        val d = latest
        val field = views(d).filterIsInstance<EditText>().single()
        assertEquals("Tag", field.hint.toString())
        for (empty in listOf("", "  ", ";")) {
            field.error = null
            field.setText(empty); press(d)
            assertEquals("Enter a tag.", field.error?.toString())
            assertTrue(d.isShowing)
        }
        assertEquals(7, db().tags().size)
        field.setText("a;b".padEnd(30, 'c'))
        assertEquals("ab".padEnd(20, 'c'), field.text.toString())
    }

    @Test fun removeFromListKeepsWeighIn() {
        val id = add(alex); val other = add(alex, 1_700_000_100_000L)
        val a = home()
        val s = sheet(a, id)
        val travel = chip(s, "Travel")
        travel.performClick()
        val label = travel.createAccessibilityNodeInfo().actionList.first { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK }.label
        assertEquals("Remove from list", label?.toString())
        travel.performLongClick(); idle()
        assertNotNull(find(latest, "Remove \"Travel\" from the list?")); assertNotNull(find(latest, "Weigh-ins that have it keep it."))
        press(latest, android.R.id.button2)
        assertFalse(db().tags().first { it.name == "Travel" }.hidden)
        chip(s, "Travel").performLongClick(); idle()
        press(latest)
        assertTrue(db().tags().first { it.name == "Travel" }.hidden)
        assertEquals(listOf("Travel"), tagsOf(id))
        assertTrue(chip(s, "Travel").isSelected)
        s.dismiss()
        assertNull(find(sheet(a, other), "Travel"))
        assertNotNull(find(sheet(a, id), "Travel"))
    }

    @Test fun noteSavedShownAndCleared() {
        val id = add(alex)
        val s = sheet(home(), id)
        enter(s, "\u270e Add a note", "  birthday at Mum's ")
        assertEquals("birthday at Mum's", db().details()[id]!!.note)
        chip(s, "\u270e birthday at Mum's").performClick(); idle()
        val field = views(latest).filterIsInstance<EditText>().single()
        assertEquals("birthday at Mum's", field.text.toString())
        field.setText("n".repeat(250))
        assertEquals(200, field.text.length)
        field.setText(""); press(latest)
        assertTrue(db().details().isEmpty())
        assertNotNull(find(s, "\u270e Add a note"))
    }

    @Test fun moveKeepsTags() = runBlocking {
        val id = add(alex)
        db().setTag(id, db().tags()[0].id, true); db().setNote(id, "cake")
        assertTrue(home().rows.moveReading(id, sam))
        assertEquals(listOf("Ate out"), tagsOf(id))
        assertEquals("cake", db().details()[id]!!.note)
    }

    @Test fun sheetScrollsToDelete() {
        RuntimeEnvironment.setFontScale(2f)
        repeat(8) { db().addTag("Long tag number $it") }
        assertEquals(15, db().tags().size)
        val s = sheet(home(), add(alex))
        val scroll = views(s).filterIsInstance<NestedScrollView>().single()
        scroll.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 320, 400)
        val content = scroll.getChildAt(0)
        assertTrue("content ${content.height}", content.height > 400)
        val delete = chip(s, "\ud83d\uddd1 Delete weigh-in")
        assertTrue(views(content).contains(delete))
        scroll.scrollTo(0, content.height)
        val r = android.graphics.Rect(0, 0, delete.width, delete.height)
        scroll.offsetDescendantRectToMyCoords(delete, r)
        assertTrue("delete at $r, scrolled ${scroll.scrollY}", delete.height > 0 && r.top - scroll.scrollY >= 0 && r.bottom - scroll.scrollY <= 400)
    }
}
