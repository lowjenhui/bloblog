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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.After
import android.os.Looper
import java.time.Duration
import java.time.LocalDateTime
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

    @Before fun freshDb() { Db.resetForTests(); context.deleteDatabase("bloblog.db"); quietService() }
    @After fun quietService() { SnoreService.runningNap = null; SnoreService.problem = null }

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
        fun year(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).year.toString() // in early January, 400 days ago is two years back
        assertTrue(t.containsAll(listOf(year(now - 400 * day), year(now - hour), thisMonth())))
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

    private val napAt = LocalDateTime.of(2026, 12, 31, 14, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun nap(who: Long, at: Long = napAt, snore: Long = 14 * 60_000L, length: Long = 65 * 60_000L, end: NapEnd? = NapEnd.STOPPED): Long =
        db().let { d -> d.startNap(who, at).also { d.updateNap(it, length, snore, 0, end) } }

    private fun recording(minutes: Int): Long {
        val id = nap(1, System.currentTimeMillis() - minutes * 60_000L - 5_000, end = null)
        SnoreService.runningNap = id
        return id
    }

    private fun idle(a: MainActivity, ms: Long = 1_000) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); layOut(a) }
    private fun tapText(a: MainActivity, t: String) {
        var v: View = texted(a, t)!!
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }
    private fun adapter(a: MainActivity) = a.findViewById<RecyclerView>(R.id.list).adapter as HomeAdapter
    private fun started(): List<android.content.Intent> =
        generateSequence { shadowOf(context as android.app.Application).nextStartedService }.toList()
            .filter { it.component?.className == SnoreService::class.java.name }
    private fun openedScreen(a: MainActivity) =
        generateSequence { shadowOf(a).nextStartedActivity }.firstOrNull { it.component?.className == SnoreActivity::class.java.name }

    @Test fun snoringRowOnEachPersonsTab() {
        val d = db(); val second = d.people()[1].id
        add(d.me()!!.id, now - hour, 6500)
        val a = home()
        val t = listTexts(a)
        val at = t.indexOf("Snoring")
        assertTrue("between the legend and History: $t", at > t.indexOfFirst { it.startsWith("\u25cf weigh-ins") } && at < t.indexOf("History"))
        assertTrue("Record snoring" in t)
        a.selectTab(second); layOut(a)
        assertTrue(listTexts(a).containsAll(listOf("Snoring", "Record snoring", "No weigh-ins yet. Step on the scale.")))
    }

    @Test fun notOnCompare() {
        db()
        val t = listTexts(compare())
        assertFalse("Snoring" in t)
        assertFalse("Record snoring" in t)
    }

    @Test fun rowShowsThatPersonsLastNap() {
        val d = db(); val me = d.me()!!.id; val second = d.people()[1].id
        nap(me, napAt - day, snore = 3 * 60_000L)
        nap(second, napAt, snore = 30_000)
        val a = home()
        assertTrue("Last recorded Wed 30 Dec · 3 min" in listTexts(a))
        a.selectTab(second); layOut(a)
        assertTrue("Last recorded Thu 31 Dec · under 1 min" in listTexts(a))
        nap(BOTH, napAt + day, snore = 9 * 60_000L)
        a.selectTab(second); layOut(a)
        assertTrue("Last recorded Fri 1 Jan · 9 min" in listTexts(a))
        a.selectTab(me); layOut(a)
        assertTrue("Last recorded Fri 1 Jan · 9 min" in listTexts(a))
    }

    @Test fun snoringRowBeforeFirstNap() {
        db()
        assertTrue("Record a nap or a night to hear if you snore." in listTexts(home()))
    }

    @Test fun snoringRowShowsLastNap() {
        nap(db().me()!!.id)
        val t = listTexts(home())
        assertTrue("Last recorded Thu 31 Dec · 14 min" in t)
        assertFalse("Record a nap or a night to hear if you snore." in t)
    }

    @Test fun recordButtonStarts() {
        db()
        val a = home()
        tapText(a, "Record snoring")
        assertTrue(openedScreen(a)!!.getBooleanExtra(SnoreActivity.EXTRA_START, false))
        assertTrue(started().isEmpty())
    }

    @Test fun snoringRowOpensWithoutStarting() {
        db()
        val a = home()
        tapText(a, "Snoring")
        assertFalse(openedScreen(a)!!.getBooleanExtra(SnoreActivity.EXTRA_START, false))
    }

    @Test fun stopButtonWhileRecording() {
        val d = db(); val second = d.people()[1].id
        recording(23)
        val a = home()
        for (tab in listOf(d.me()!!.id, second)) {
            a.selectTab(tab); layOut(a)
            val t = listTexts(a)
            assertTrue("$t", t.containsAll(listOf("Listening · 23 min", "Stop")))
            assertFalse("Record snoring" in t)
        }
        started()
        tapText(a, "Stop")
        assertEquals(SnoreService.ACTION_STOP, started().single().action)
        assertNull(openedScreen(a))
    }

    @Test fun rowFollowsTheRecording() {
        val p = db().me()!!.id
        addMonthOf(p, 3)
        val a = home()
        val adapter = adapter(a)
        val id = recording(23) // the service starts a moment after being asked
        idle(a)
        assertTrue("Listening · 23 min" in listTexts(a))
        db().updateNap(id, 23 * 60_000L, 8 * 60_000L, 0, NapEnd.LIMIT) // ends by itself
        SnoreService.runningNap = null
        idle(a)
        assertTrue(listTexts(a).any { it.startsWith("Last recorded ") && it.endsWith(" · 8 min") })
        assertTrue("Record snoring" in listTexts(a))
        assertSame("only the row is redrawn, so the list stays put", adapter, adapter(a))
    }

    @Test fun listeningMinutesMoveOn() {
        db()
        val id = recording(23)
        val a = home()
        // the minutes come from the nap's start, so moving the start back stands in for waiting
        db().writableDatabase.execSQL("UPDATE nap SET started_at = started_at - 60000 WHERE id = $id")
        a.selectTab(a.tab); layOut(a)
        assertTrue("Listening · 24 min" in listTexts(a))
        SnoreService.runningNap = null
        idle(a)
        SnoreService.runningNap = id
        db().writableDatabase.execSQL("UPDATE nap SET started_at = ${System.currentTimeMillis() - 30 * 60_000L - 59_900} WHERE id = $id")
        idle(a)
        assertTrue("Listening · 30 min" in listTexts(a))
        Thread.sleep(200) // the wall clock passes the next whole minute
        idle(a)
        assertTrue("Listening · 31 min" in listTexts(a))
    }

    @Test fun problemShownOnHomeOnce() {
        db()
        val a = home()
        SnoreService.problem = Problem.TOO_SHORT
        idle(a)
        assertEquals("Too short to keep.", a.rows.lastMessage)
        assertNull(SnoreService.problem)
    }

    @Test fun homeClosesInterruptedNaps() {
        val p = db().me()!!.id
        nap(p, napAt - day, length = 38 * 60_000L, end = null)
        nap(p, napAt, length = 0, end = null)
        val a = home()
        assertEquals(listOf(NapEnd.INTERRUPTED), db().naps().map { it.end })
        assertTrue("Last recorded Wed 30 Dec · 14 min" in listTexts(a))
    }

    @Test fun snoringRowNotSwipeable() {
        val p = db().me()!!.id
        add(p, now - hour, 6500)
        val a = home()
        val row = a.findViewById<RecyclerView>(R.id.list).findViewHolderForAdapterPosition(1)!!.itemView
        assertTrue(texts(row).any { it.text.toString() == "Snoring" })
        assertNull(adapter(a).readingIdAt(1))
    }

    @Test @Config(qualifiers = "w360dp-h800dp", fontScale = 2f) fun snoringRowFitsLargeText() {
        db()
        val a = home()
        val button = texted(a, "Record snoring")!!
        val title = texted(a, "Snoring")!!
        assertTrue("button under the title", button.top >= title.bottom)
        for (v in listOf(title, button, texted(a, "Record a nap or a night to hear if you snore.")!!))
            assertTrue("${v.text} ${v.height} < ${v.layout.height}", v.height >= v.layout.height)
        assertTrue(button.height >= 48 * a.resources.displayMetrics.density)
    }
}
