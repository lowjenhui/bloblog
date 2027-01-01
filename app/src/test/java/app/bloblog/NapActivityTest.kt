package app.bloblog

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.Closeable
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NapActivityTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: Db
    private lateinit var store: ClipStore
    private val at = LocalDateTime.of(2026, 12, 31, 14, 10).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val realOutput = ClipPlayer.newOutput
    private val realIo = ClipPlayer.io

    private class Out(val pcm: ShortArray) : Closeable {
        var closed = false
        override fun close() { closed = true }
    }
    private val played = mutableListOf<Out>()

    @Before fun fresh() {
        Db.resetForTests(); app.deleteDatabase("bloblog.db"); File(app.filesDir, "snores").deleteRecursively()
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        db = Db.get(app)
        store = ClipStore(app, db, freeBytes = { Long.MAX_VALUE })
        db.addPerson("Alex", 7000, isMe = true)
        SnoreService.runningNap = null
        ShadowDialog.reset()
        ClipPlayer.io = Dispatchers.Unconfined
        ClipPlayer.newOutput = { pcm -> Out(pcm).also { played.add(it) } }
    }

    @After fun restore() {
        ClipPlayer.newOutput = realOutput
        ClipPlayer.io = realIo
        SnoreService.runningNap = null
    }

    private fun two() { db.addPerson("Sam Lee", 6000, isMe = false); ModePrefs.set(app, PeopleMode.DUO) }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun nap(who: Long = 1, snore: Long = 14 * 60_000L, blocked: Long = 0, end: NapEnd? = NapEnd.STOPPED): Long =
        db.startNap(who, at).also { db.updateNap(it, 65 * 60_000L, snore, blocked, end) }

    /** [minute] after the 14:10 start. */
    private fun clip(napId: Long, minute: Int, kind: ClipKind = ClipKind.SNORE, loudness: Float = -30f, samples: Int = 1600): Long =
        store.save(napId, at, ClipSpec(minute * 60L * SnoreRules.SAMPLE_RATE, kind, 0.5f, loudness), ShortArray(samples) { 100 })!!

    private fun open(napId: Long): ActivityController<NapActivity> = Robolectric.buildActivity(
        NapActivity::class.java, Intent(app, NapActivity::class.java).putExtra(NapActivity.EXTRA_NAP_ID, napId),
    ).setup().also { idle() }

    private fun views(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList()
        else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun ActivityController<NapActivity>.all() = views(get().window.decorView).filterIsInstance<TextView>()
    private fun ActivityController<NapActivity>.texts() = all().map { it.text.toString() }
    private fun ActivityController<NapActivity>.buttons(label: String) = all().filter { it.text.toString() == label }
    private fun ActivityController<NapActivity>.tap(label: String, n: Int = 0) { buttons(label)[n].performClick(); idle() }
    private fun ActivityController<NapActivity>.clipRow(description: String) = all().single { it.contentDescription == description }
    private fun ActivityController<NapActivity>.play(description: String) { clipRow(description).performClick(); idle() }

    private val dialog get() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun dialogViews() = views(dialog.window!!.decorView).filterIsInstance<TextView>()
    private fun dialogTap(label: String) { dialogViews().first { it.text.toString() == label }.performClick(); idle() }

    @Test fun showsSnoresAndOtherSounds() {
        val id = nap()
        clip(id, 12); clip(id, 13); clip(id, 30, ClipKind.OTHER)
        val c = open(id)
        val texts = c.texts()
        assertTrue(texts.containsAll(listOf("Snoring 14 min", "Snores (2)", "Other sounds (1)", "🗑 Delete recording")))
        assertEquals(2, c.buttons("Not a snore").size)
        assertEquals(1, c.buttons("That was a snore").size)
        c.clipRow("Play 14:23"); c.clipRow("Play 14:40")
        assertTrue(texts.none { it.startsWith("Microphone was blocked") || it.startsWith("Stopped") })
    }

    @Test fun loudestLabelled() {
        val id = nap()
        clip(id, 12, loudness = -40f); clip(id, 13, loudness = -20f); clip(id, 30, ClipKind.OTHER, loudness = -5f)
        val c = open(id)
        assertEquals("▶ 14:23   loudest", c.clipRow("Play 14:23, loudest").text.toString())
        assertEquals("▶ 14:22", c.clipRow("Play 14:22").text.toString())
        assertEquals("▶ 14:40", c.clipRow("Play 14:40").text.toString())
    }

    @Test fun changeWho() {
        two()
        val id = nap(who = 1)
        clip(id, 12)
        val c = open(id)
        assertTrue("Alex" in c.texts())
        assertTrue(c.buttons("Both").isEmpty())
        c.tap("Change")
        assertTrue(dialogViews().single { it.text.toString() == "Alex" }.isSelected)
        assertFalse(dialogViews().single { it.text.toString() == "Sam Lee" }.isSelected)
        dialogTap("Both of us")
        assertEquals(BOTH, db.naps().single().who)
        assertTrue("Both of us" in c.texts())
        assertEquals(1, c.buttons("Both").size)
        c.tap("Change"); dialogTap("Sam Lee")
        assertEquals(2L, db.naps().single().who)
        assertTrue(c.buttons("Both").isEmpty())
    }

    @Test fun bothNapLabelsClips() {
        two()
        val id = nap(who = BOTH)
        val first = clip(id, 12); clip(id, 13); clip(id, 30, ClipKind.OTHER)
        val c = open(id)
        assertEquals(2, c.buttons("Alex").size) // none on the other sound
        assertEquals(2, c.buttons("Sam Lee").size)
        assertEquals(2, c.buttons("Both").size)
        assertTrue("Snores (2)" in c.texts())
        assertTrue((c.buttons("Alex") + c.buttons("Sam Lee") + c.buttons("Both")).none { it.isSelected })
        c.tap("Sam Lee")
        assertTrue(c.buttons("Sam Lee")[0].isSelected)
        assertEquals(2L, db.clips(id).first { it.id == first }.who)
        assertTrue("Snores (2) · 1 labelled" in c.texts())
        c.tap("Both")
        assertEquals(BOTH, db.clips(id).first { it.id == first }.who)
        assertTrue(c.buttons("Both")[0].isSelected)
        assertFalse(c.buttons("Sam Lee")[0].isSelected)
    }

    @Test fun labelClearedByTappingAgain() {
        two()
        val id = nap(who = BOTH)
        clip(id, 12)
        val c = open(id)
        c.tap("Alex"); c.tap("Alex")
        assertNull(db.clips(id).single().who)
        assertFalse(c.buttons("Alex")[0].isSelected)
        assertTrue("Snores (1)" in c.texts())
    }

    @Test fun onePersonNapHasNoLabels() {
        two()
        val id = nap(who = 1)
        clip(id, 12)
        val c = open(id)
        assertTrue(c.buttons("Sam Lee").isEmpty())
        assertTrue(c.buttons("Both").isEmpty())
        assertEquals(1, c.buttons("Alex").size) // the heading only
    }

    @Test fun justMeHidesWho() {
        two(); ModePrefs.set(app, PeopleMode.SOLO)
        val id = nap(who = BOTH)
        clip(id, 12)
        val c = open(id)
        assertTrue(listOf("Change", "Alex", "Sam Lee", "Both of us", "Both").none { it in c.texts() })
    }

    @Test fun missingPersonDoesNotCrash() {
        two()
        val c = open(nap(who = 99))
        assertTrue("Change" in c.texts())
    }

    @Test fun markCountsAndUndo() {
        val id = nap()
        clip(id, 12); clip(id, 13); clip(id, 30, ClipKind.OTHER)
        val c = open(id)
        c.tap("Not a snore")
        assertTrue(c.buttons("Not a snore")[0].isSelected)
        assertTrue("Snores (2) · 1 marked wrong" in c.texts())
        c.tap("That was a snore")
        assertTrue("Other sounds (1) · 1 marked wrong" in c.texts())
        assertEquals(2, db.clips(id).count { it.marked })
        c.tap("Not a snore"); c.tap("That was a snore")
        assertTrue(db.clips(id).none { it.marked })
        assertFalse(c.buttons("Not a snore")[0].isSelected)
        assertTrue(c.texts().containsAll(listOf("Snores (2)", "Other sounds (1)")))
    }

    @Test fun markKeepsMinutes() {
        val id = nap()
        clip(id, 12)
        val c = open(id)
        c.tap("Not a snore")
        assertEquals(14 * 60_000L, db.naps().single().snoreMs)
        assertTrue("Snoring 14 min" in c.texts())
        assertEquals(ClipKind.SNORE, db.clips(id).single().kind)
    }

    @Test fun blockedTimeShownOnlyIfAny() {
        assertTrue("Microphone was blocked for 12 min" in open(nap(blocked = 12 * 60_000L)).texts())
        assertTrue(open(nap()).texts().none { it.startsWith("Microphone") })
    }

    @Test fun howItEnded() {
        assertTrue("Stopped early at 15:15" in open(nap(end = NapEnd.INTERRUPTED)).texts())
        assertTrue("Stopped after 12 hours." in open(nap(end = NapEnd.LIMIT)).texts())
    }

    @Test fun noSnoresText() {
        assertTrue("No snores heard." in open(nap(snore = 0)).texts())
        assertFalse("No snores heard." in open(nap(snore = 1_000)).texts()) // minutes but no clips
    }

    @Test fun deletedClipsText() {
        val id = nap()
        assertFalse("Clips were deleted to save space." in open(id).texts())
        db.writableDatabase.execSQL("UPDATE nap SET clips_deleted = 3")
        val texts = open(id).texts()
        assertTrue("Clips were deleted to save space." in texts)
        assertTrue("Snoring 14 min" in texts)
        assertFalse("No snores heard." in texts)
    }

    @Test fun skippedClipsText() {
        val id = nap()
        assertFalse("Not enough space to save clips." in open(id).texts())
        db.writableDatabase.execSQL("UPDATE nap SET clips_skipped = 1")
        assertTrue("Not enough space to save clips." in open(id).texts())
    }

    @Test fun deleteNapAsksFirst() {
        val id = nap()
        clip(id, 12)
        val c = open(id)
        c.play("Play 14:22, loudest")
        c.tap("🗑 Delete recording")
        val texts = dialogViews().map { it.text.toString() }
        assertTrue(texts.containsAll(listOf("Delete this recording?", "Its clips are deleted too. This can't be undone.", "Cancel", "Delete")))
        dialogTap("Cancel")
        assertEquals(1, db.naps().size)
        assertFalse(c.get().isFinishing)
        c.tap("🗑 Delete recording"); dialogTap("Delete")
        assertTrue(db.naps().isEmpty())
        assertFalse(File(app.filesDir, "snores/$id").exists())
        assertTrue(c.get().isFinishing)
        assertTrue(played.single().closed)
    }

    @Test fun recordingNapCantBeDeleted() {
        val id = nap(end = null)
        SnoreService.runningNap = id
        val c = open(id)
        assertFalse("🗑 Delete recording" in c.texts())
        assertTrue(c.texts().none { it.startsWith("Stopped") })
    }

    @Test fun goneNapCloses() {
        assertTrue(Robolectric.buildActivity(NapActivity::class.java).setup().get().isFinishing)
    }

    @Test fun playingAnotherStopsTheFirst() {
        val id = nap()
        clip(id, 12); clip(id, 13)
        val c = open(id)
        c.play("Play 14:22, loudest")
        assertEquals(1, played.size)
        assertEquals("■ 14:22   loudest", c.clipRow("Stop 14:22, loudest").text.toString())
        c.play("Play 14:23")
        assertTrue(played[0].closed)
        assertFalse(played[1].closed)
        c.clipRow("Play 14:22, loudest")
        c.play("Stop 14:23") // tapping again stops it
        assertTrue(played[1].closed)
        assertEquals(2, played.size)
        c.clipRow("Play 14:23")
    }

    @Test fun playbackEndsByItself() {
        val id = nap()
        clip(id, 12, samples = SnoreRules.SAMPLE_RATE)
        val c = open(id)
        c.play("Play 14:22, loudest")
        idle(2_000)
        assertTrue(played.single().closed)
        c.clipRow("Play 14:22, loudest")
    }

    @Test fun leavingStopsPlayback() {
        val id = nap()
        clip(id, 12)
        val c = open(id)
        c.play("Play 14:22, loudest")
        c.pause().stop()
        assertTrue(played.single().closed)
    }

    @Test fun missingClipIsSaid() {
        val id = nap()
        clip(id, 12)
        val c = open(id)
        File(app.filesDir, "snores").deleteRecursively()
        c.play("Play 14:22, loudest")
        assertTrue(played.isEmpty())
        assertEquals("This clip isn't on this phone.", c.get().rows.lastMessage)
        c.clipRow("Play 14:22, loudest")
    }

    @Test fun playbackBoostIsLimited() {
        // peak to -3 dBFS
        assertEquals(23198, boost(shortArrayOf(1000, -2000, 500)).minOf { it.toInt() }.let { -it })
        assertEquals(11599, boost(shortArrayOf(1000, -2000, 500))[0].toInt())
        // at most 40 dB, a hundred times
        assertArrayEquals(shortArrayOf(1000, -500), boost(shortArrayOf(10, -5)))
        // already louder: left as it is
        assertArrayEquals(shortArrayOf(32767, -32768), boost(shortArrayOf(32767, -32768)))
        assertArrayEquals(shortArrayOf(0, 0), boost(shortArrayOf(0, 0)))
        assertArrayEquals(shortArrayOf(), boost(shortArrayOf()))
    }

    @Test fun markingKeepsTheScrollPosition() {
        two()
        val id = nap(who = BOTH)
        for (i in 1..60) clip(id, i)
        val c = open(id)
        val scroll = c.get().findViewById<android.widget.ScrollView>(android.R.id.list)
        scroll.scrollTo(0, 2000); idle()
        c.tap("Not a snore", 30); c.tap("Alex", 30)
        assertEquals(2000, scroll.scrollY)
    }

    @Test fun tapTargetsAtLeast48dp() {
        two()
        val id = nap(who = BOTH)
        clip(id, 12); clip(id, 30, ClipKind.OTHER)
        val c = open(id)
        val dp = app.resources.displayMetrics.density
        val clickable = views(c.get().window.decorView).filter { it.hasOnClickListeners() }
        assertTrue(clickable.size >= 9)
        for (v in clickable) assertTrue("${(v as? TextView)?.text} ${v.width}x${v.height}", v.height >= 48 * dp && v.width >= 48 * dp)
    }
}
