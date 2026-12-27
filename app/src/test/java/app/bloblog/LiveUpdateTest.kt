package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveUpdateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun freshDb() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db")
        Db(context).apply { addPerson("Alex", 6500, true); addPerson("Sam Lee", 5500, false) }
    }

    private fun seed(personId: Long?): Long = Db(context).writableDatabase.insert("reading", null, ContentValues().apply {
        put("taken_at", System.currentTimeMillis()); put("weight_centi", 6570); put("scale_id", "s"); put("raw_hex", "")
        put("person_id", personId); put("hc_written", 1)
    })


    private fun send(c: ActivityController<MainActivity>, id: Long) {
        context.sendBroadcast(Intent(ACTION_READING_SAVED).setPackage(context.packageName).putExtra(Notifications.EXTRA_READING_ID, id))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test fun savedBroadcastRefreshesAndShowsSnackbar() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val alex = Db(context).people().first().id
        seed(alex)
        send(c, seed(alex))
        assertEquals("Saved 65.70 kg for Alex", c.get().rows.lastMessage)
    }

    @Test fun unassignedBroadcastNoSnackbar() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        send(c, seed(null))
        assertNull(c.get().rows.lastMessage)
    }

    @Test fun firstWeighInMessage() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        send(c, seed(Db(context).people().first().id))
        assertEquals("Your first weigh-in!", c.get().rows.lastMessage)
        send(c, seed(Db(context).people().last().id))
        assertEquals("Sam Lee's first weigh-in!", c.get().rows.lastMessage)
    }

    @Test fun laterWeighInSavedMessage() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val alex = Db(context).people().first().id
        seed(alex)
        send(c, seed(alex))
        assertEquals("Saved 65.70 kg for Alex", c.get().rows.lastMessage)
    }

    private val day = 86_400_000L
    private fun seedAt(daysAgo: Int): Long {
        val alex = Db(context).people().first().id
        return Db(context).writableDatabase.insert("reading", null, ContentValues().apply {
            put("taken_at", System.currentTimeMillis() - daysAgo * day); put("weight_centi", 6570); put("scale_id", "s"); put("raw_hex", "")
            put("person_id", alex); put("hc_written", 1)
        })
    }

    private fun listTexts(a: MainActivity): List<android.widget.TextView> {
        val list = a.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.list)
        list.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(20000, android.view.View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1080, 20000)
        fun walk(v: android.view.View): List<android.widget.TextView> = listOfNotNull(v as? android.widget.TextView) +
            ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { walk(g.getChildAt(it)) } } ?: emptyList())
        return walk(list)
    }

    private fun month(daysAgo: Int) = java.time.Instant.ofEpochMilli(System.currentTimeMillis() - daysAgo * day)
        .atZone(java.time.ZoneId.systemDefault()).month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)

    private fun assertShowsThisMonth(a: MainActivity) =
        org.junit.Assert.assertTrue(listTexts(a).any { it.text.toString() == "1 weigh-in in ${month(0)}" })

    @Test fun newMonthShowsAfterSave() {
        seedAt(40)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        listTexts(c.get())
        send(c, seedAt(0))
        assertShowsThisMonth(c.get())
    }

    @Test fun newMonthShowsAfterTappingNewestChip() {
        seedAt(80); seedAt(40)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun tap(daysAgo: Int) = listTexts(c.get()).first { it.text.toString() == month(daysAgo) }.performClick()
        tap(80); tap(40)
        send(c, seedAt(0))
        assertShowsThisMonth(c.get())
    }
}
