package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import android.widget.ImageView
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Before fun freshDb() { Db.resetForTests(); context.deleteDatabase("bloblog.db") }

    private fun db() = Db(context).also { if (it.people().isEmpty()) { it.addPerson("Alex", 6500, true); it.addPerson("Sam Lee", 5500, false) } }

    private fun add(personId: Long?, at: Long, centi: Int, written: Boolean = true) {
        db().writableDatabase.insert("reading", null, ContentValues().apply {
            put("taken_at", at); put("weight_centi", centi); put("scale_id", "s"); put("raw_hex", "")
            put("person_id", personId); put("hc_written", if (written) 1 else 0)
        })
    }

    private fun home(): MainActivity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        layOut(a)
        return a
    }

    private fun layOut(a: MainActivity) {
        val list = a.findViewById<RecyclerView>(R.id.list)
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(20000, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1080, 20000)
    }

    private fun texts(v: View, out: MutableList<TextView> = mutableListOf()): List<TextView> {
        if (v is TextView && v.visibility == View.VISIBLE) out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun listTexts(a: MainActivity) = texts(a.findViewById(R.id.list)).map { it.text.toString() }

    @Test fun firstLaunchSetupCreatesOwner() {
        Robolectric.buildActivity(MainActivity::class.java).setup()
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        val edits = mutableListOf<android.widget.EditText>()
        fun walk(v: View) { if (v is android.widget.EditText) edits += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(d.window!!.decorView)
        edits.first { it.hint == "Name" }.setText("Alex")
        edits.first { it.hint == "Current weight (kg)" }.setText("66.3")
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        val me = Db.get(context).people().single()
        assertTrue(me.isMe)
        assertEquals("Alex", me.name)
        assertEquals(6630, Db.get(context).startWeight(me.id))
    }

    @Test fun historyNewestFirst() {
        val p = db().me()!!.id
        add(p, now - 2 * hour, 6500); add(p, now - hour, 6510); add(p, now - 3 * hour, 6490)
        val t = listTexts(home()).filter { it.endsWith(" kg") }
        assertEquals(listOf("65.10 kg", "65.00 kg", "64.90 kg"), t)
    }

    @Test fun whoseRowShownOnEveryTab() {
        val d = db(); val second = d.people()[1]
        add(d.me()!!.id, now - hour, 6500); add(null, now - 2 * hour, 8120)
        val a = home()
        assertTrue(listTexts(a).contains("81.20 kg · Whose?"))
        a.selectTab(second.id); layOut(a)
        assertTrue(listTexts(a).contains("81.20 kg · Whose?"))
    }

    private fun stickers(v: View, out: MutableList<Int> = mutableListOf()): List<Int> {
        if (v is ImageView && v.visibility == View.VISIBLE) out.add(shadowOf(v.drawable).createdFromResId)
        if (v is ViewGroup) for (i in 0 until v.childCount) stickers(v.getChildAt(i), out)
        return out
    }

    @Test fun emptyRangeShowsSearchSticker() {
        val p = db().me()!!.id
        add(p, now - 60 * day, 6500) // outside the month range, so the month chart is empty
        val a = home()
        assertTrue(listTexts(a).contains("No weigh-ins in this range"))
        assertTrue(stickers(a.findViewById(R.id.list)).contains(R.drawable.blob_search))
    }

    @Test fun dayWithoutTodayShowsRun() {
        val p = db().me()!!.id
        add(p, now - 3 * day, 6500)
        val a = home()
        a.range = Range.DAY; a.selectTab(p); layOut(a)
        assertTrue(listTexts(a).contains("No weigh-ins yet today"))
        assertFalse(listTexts(a).contains("No weigh-ins in this range"))
        assertTrue(stickers(a.findViewById(R.id.list)).contains(R.drawable.blob_run))
    }

    @Test fun rangeDefaultsToMonth() = assertEquals(Range.MONTH, home().range)

    @Test fun emptyPersonShowsPlaceholder() {
        db()
        assertTrue(listTexts(home()).contains("No weigh-ins yet. Step on the scale."))
    }

    @Test fun headlineTextToday() {
        val p = db().me()!!.id
        add(p, now - 1000, 6570); add(p, now - 2000 - day, 6546)
        val a = home()
        assertEquals("65.70 kg", a.findViewById<TextView>(R.id.headlineWeight).text.toString())
        assertEquals("today · 7-day avg 65.58", a.findViewById<TextView>(R.id.headlineLine2).text.toString())
    }

    @Test fun headlineTextPastDay() {
        val p = db().me()!!.id
        val at = now - day - 1000
        add(p, at, 6570); add(p, at - 2 * day, 6546)
        val label = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
        assertEquals("$label · 7-day avg 65.58", home().findViewById<TextView>(R.id.headlineLine2).text.toString())
    }

    @Test fun notSentMarkerOnlyOwner() {
        val d = db(); val second = d.people()[1]
        add(d.me()!!.id, now - hour, 6500, written = false)
        add(second.id, now - 2 * hour, 5500, written = false)
        val a = home()
        val marker = texts(a.findViewById(R.id.list)).filter { it.text.toString().contains("not sent yet") }
        assertEquals(1, marker.size)
        assertEquals(a.token(R.attr.bl_warnText), marker[0].currentTextColor)
        a.selectTab(second.id); layOut(a)
        assertFalse(listTexts(a).any { it.contains("not sent yet") })
    }

    @Test fun historyCountExcludesUnassigned() {
        val p = db().me()!!.id
        add(p, now - hour, 6500); add(null, now - 2 * hour, 8120)
        val month = java.time.Instant.ofEpochMilli(now - hour).atZone(ZoneId.systemDefault()).month
            .getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)
        // both land in the same month unless the test runs in the first 2 hours of one; the count is what matters
        assertTrue(listTexts(home()).any { it == "1 weigh-in in $month" })
    }

    private fun thisMonth() = java.time.Instant.ofEpochMilli(now - hour).atZone(ZoneId.systemDefault()).month
        .getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)

    @Test fun chipsShowMonthOnly() {
        val p = db().me()!!.id
        add(p, now - hour, 6500); add(p, now - 400 * day, 6600)
        val t = listTexts(home())
        val y = java.time.Instant.ofEpochMilli(now - hour).atZone(ZoneId.systemDefault()).year
        assertTrue(t.containsAll(listOf((y - 1).toString(), y.toString(), thisMonth())))
        assertFalse(t.any { it.matches(Regex("[A-Z][a-z]{2} \\d{4}")) })
    }

    @Test fun tapTargetsAtLeast48dp() {
        val p = db().me()!!.id
        add(p, now - hour, 6500)
        val a = home()
        val min = 48 * a.resources.displayMetrics.density
        val chip = a.findViewById<ViewGroup>(R.id.chips).getChildAt(0)
        val button = a.findViewById<View>(R.id.stripButton)
        val pill = texts(a.findViewById(R.id.list)).first { it.text == "Week" }
        val monthChip = texts(a.findViewById(R.id.list)).first { it.text.toString() == thisMonth() }
        assertTrue(chip.layoutParams.height >= min)
        assertTrue(button.layoutParams.height >= min)
        assertTrue(pill.height >= min)
        assertTrue(monthChip.height >= min)
    }

    @Test fun selectedPersonChipIsRounded() {
        val p = db().me()!!.id
        add(p, now - hour, 6500)
        val a = home()
        // Colourful's selected chip is a gradient drawable file; it must get the same 20 dp corners as solid chips.
        val bg = a.findViewById<ViewGroup>(R.id.chips).getChildAt(0).background as android.graphics.drawable.InsetDrawable
        val shape = bg.drawable as android.graphics.drawable.GradientDrawable
        assertEquals(20 * a.resources.displayMetrics.density, shape.cornerRadius, 0.5f)
    }

    @Test fun monthChipIsAPill() {
        val p = db().me()!!.id
        add(p, now - hour, 6500)
        val a = home()
        val dp = a.resources.displayMetrics.density
        val chip = texts(a.findViewById(R.id.list)).first { it.text.toString() == thisMonth() }
        // fill() used to wipe the chip's 16 dp side padding, so it collapsed to a tall narrow rectangle.
        assertEquals((16 * dp).toInt(), chip.paddingLeft)
        assertEquals((16 * dp).toInt(), chip.paddingRight)
        assertTrue("chip ${chip.width}x${chip.height}", chip.width >= (32 * dp).toInt())
    }

    private fun kgRows(a: MainActivity) = listTexts(a).count { it.endsWith(" kg") }
    private fun showPill(a: MainActivity) = texts(a.findViewById(R.id.list)).first { it.text.startsWith("Show ") }
    private fun addMonthOf(p: Long, n: Int) = repeat(n) { add(p, now - hour - it * 1000L, 6500 + it) }

    @Test fun historyShowsFiveThenMore() {
        val p = db().me()!!.id
        addMonthOf(p, 19)
        val t = listTexts(home())
        assertEquals(5, t.count { it.endsWith(" kg") })
        assertTrue(t.contains("Show 14 more ▾"))
        assertTrue(t.contains("19 weigh-ins in ${thisMonth()}"))
    }

    @Test fun showMoreRevealsAll() {
        val p = db().me()!!.id
        addMonthOf(p, 19)
        val a = home()
        showPill(a).performClick(); layOut(a)
        assertEquals(19, kgRows(a))
        assertFalse(listTexts(a).any { it.startsWith("Show ") })
    }

    @Test fun fiveRowsNoButton() {
        val p = db().me()!!.id
        addMonthOf(p, 5)
        val a = home()
        assertEquals(5, kgRows(a))
        assertFalse(listTexts(a).any { it.startsWith("Show ") })
    }

    @Test fun switchingMonthResetsToFive() {
        val p = db().me()!!.id
        addMonthOf(p, 8); add(p, now - 100 * day, 6600)
        val a = home()
        showPill(a).performClick(); layOut(a)
        assertEquals(8, kgRows(a))
        val other = java.time.Instant.ofEpochMilli(now - 100 * day).atZone(ZoneId.systemDefault()).month
            .getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)
        texts(a.findViewById(R.id.list)).first { it.text.toString() == other }.performClick(); layOut(a)
        texts(a.findViewById(R.id.list)).first { it.text.toString() == thisMonth() }.performClick(); layOut(a)
        assertEquals(5, kgRows(a))
        assertTrue(listTexts(a).contains("Show 3 more ▾"))
    }

    private fun compare(): MainActivity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.selectTab(-1); layOut(a)
        return a
    }

    @Test fun compareHidesDay() {
        val d = db(); add(d.me()!!.id, now - hour, 6500)
        val a = compare()
        val t = listTexts(a)
        assertFalse(t.contains("Day")); assertFalse(t.contains("History"))
        assertTrue(t.containsAll(listOf("Week", "Month", "3M", "Year")))
        assertEquals(android.view.View.GONE, (a.findViewById<View>(R.id.headlineWeight).parent as View).visibility)
    }

    @Test fun compareSummaryLines() {
        val d = db(); val me = d.me()!!.id; val second = d.people()[1].id
        add(me, now - 20 * day, 6600); add(me, now - hour, 6500)
        add(second, now - 20 * day, 5500); add(second, now - hour, 5540)
        val t = listTexts(compare())
        val from = java.time.Instant.ofEpochMilli(rangeStart(Range.MONTH, now, ZoneId.systemDefault())).atZone(ZoneId.systemDefault())
        assertTrue(t.contains("Change since ${DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).format(from)} · 7-day averages"))
        assertTrue(t.contains("Today\nAlex is at 65.00 kg, down 1.00 kg.\nSam Lee is at 55.40 kg, up 0.40 kg."))
    }

    @Test fun compareNoDataLine() {
        val d = db(); add(d.me()!!.id, now - hour, 6500)
        assertTrue(listTexts(compare()).contains("Today\nAlex is at 65.00 kg, no change.\nSam Lee has no weigh-ins in this range."))
    }

    @Test fun compareNoWeighInsThatWeek() {
        val d = db(); val me = d.me()!!.id; val second = d.people()[1].id
        add(me, now - hour, 6500); add(second, now - 20 * day, 5500)
        assertTrue(listTexts(compare()).contains("Today\nAlex is at 65.00 kg, no change.\nSam Lee has no weigh-ins that week."))
    }

    @Test fun rowTimesFollowTimeZone() {
        val before = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            val p = db().me()!!.id
            val at = now - hour
            add(p, at, 6500)
            val a = home()
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
            a.selectTab(p); layOut(a)
            val label = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.ENGLISH)
                .format(java.time.Instant.ofEpochMilli(at).atZone(ZoneId.of("Asia/Tokyo")))
            assertTrue(listTexts(a).contains(label))
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    @Test fun notificationReusesHome() {
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Notifications.unassigned(context, Reading(3, now, 8120, null, false))
        val n = shadowOf(context.getSystemService(android.app.NotificationManager::class.java)).allNotifications.single()
        val want = android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(want, shadowOf(n.contentIntent).savedIntent.flags and want)
    }

    private fun setGoal(goal: Int?) = db().run { updatePerson(me()!!.id, "Alex", 6500, goal) }

    @Test fun goalLineUnderLegendOnEveryRange() {
        setGoal(6300)
        val p = db().me()!!.id
        add(p, now - 1000, 6558)
        val a = home()
        for (r in Range.values()) {
            a.range = r; a.selectTab(p); layOut(a)
            val t = listTexts(a)
            val legend = t.indexOfFirst { it.startsWith("\u25cf weigh-ins") }
            assertEquals("$r", "Goal 63.00 kg \u00b7 average 2.58 kg above", t[legend + 1])
        }
    }

    @Test fun goalLineWithoutWeighIns() {
        setGoal(6300)
        assertTrue(listTexts(home()).contains("Goal 63.00 kg"))
    }

    @Test fun noGoalNoLine() {
        add(db().me()!!.id, now - 1000, 6558)
        assertFalse(listTexts(home()).any { it.startsWith("Goal ") })
    }

    private fun texted(a: MainActivity, t: String) = texts(a.findViewById(R.id.list)).firstOrNull { it.text.toString() == t }

    @Test fun historyShowsTagsAndNote() {
        add(db().me()!!.id, now - 1000, 6570)
        val d = db()
        val id = d.latest().single().id
        d.setTag(id, d.tags()[1].id, true); d.setTag(id, d.tags()[0].id, true); d.setNote(id, "birthday at Mum's")
        val line = texted(home(), "Ate out \u00b7 Late dinner \u00b7 birthday at Mum's")!!
        assertEquals(1, line.maxLines)
        assertEquals(android.text.TextUtils.TruncateAt.END, line.ellipsize)
    }

    @Test fun plainRowHasNoSecondLine() {
        add(db().me()!!.id, now - 1000, 6570)
        val a = home()
        val row = texted(a, "65.70 kg")!!.parent.parent as ViewGroup // weight, then its line, then the row
        assertEquals(2, texts(row).size) // date and weight only
    }

    @Test fun historyRefreshesAfterTagging() {
        add(db().me()!!.id, now - 1000, 6570)
        val a = home()
        a.rows.openRowSheet(db().latest().single().id)
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        texts(sheet.window!!.decorView).first { it.text.toString() == "Travel" }.performClick()
        layOut(a)
        assertTrue(listTexts(a).contains("Travel"))
        assertTrue(sheet.isShowing)
    }
}
