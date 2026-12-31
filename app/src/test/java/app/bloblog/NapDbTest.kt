package app.bloblog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NapDbTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: Db

    @Before fun freshDb() { Db.resetForTests(); context.deleteDatabase("bloblog.db"); db = Db(context) }

    private fun clip(napId: Long, at: Long) = db.writableDatabase.compileStatement(
        "INSERT INTO snore_clip (nap_id, at, file, kind, score, loudness) VALUES ($napId, $at, 'f$at', 'SNORE', 0.5, -40.0)"
    ).executeInsert()

    @Test fun savedNapReadsBack() {
        val id = db.startNap(BOTH, 1_000)
        assertEquals(listOf(Nap(id, BOTH, 1_000, 1_000, 0, 0, null, 0, 0)), db.naps())
        db.updateNap(id, 120_000, 30_000, 5_000, NapEnd.LIMIT)
        assertEquals(listOf(Nap(id, BOTH, 1_000, 121_000, 30_000, 5_000, NapEnd.LIMIT, 0, 0)), Db(context).naps())
        val later = db.startNap(2, 500_000)
        assertEquals(listOf(later, id), db.naps().map { it.id })
    }

    @Test fun endComesFromHeardTimeNotClock() {
        val id = db.startNap(1, 50_000_000)
        db.updateNap(id, 90_000, 0, 0, null)
        assertEquals(50_090_000, db.naps().single().endedAt)
        assertNull(db.naps().single().end)
    }

    @Test fun interruptedNapClosed() {
        val cut = db.startNap(1, 1_000)
        db.updateNap(cut, 600_000, 10_000, 0, null)
        val stopped = db.startNap(1, 2_000_000)
        db.updateNap(stopped, 600_000, 0, 0, NapEnd.STOPPED)
        assertEquals(emptyList<Long>(), db.closeInterruptedNaps(null))
        val naps = db.naps().associateBy { it.id }
        assertEquals(NapEnd.INTERRUPTED, naps.getValue(cut).end)
        assertEquals(601_000, naps.getValue(cut).endedAt)
        assertEquals(10_000, naps.getValue(cut).snoreMs)
        assertEquals(NapEnd.STOPPED, naps.getValue(stopped).end)
    }

    @Test fun interruptedShortNapReturnedForDeletion() {
        val short = db.startNap(1, 1_000)
        db.updateNap(short, SnoreRules.MIN_NAP_MS - 1, 0, 0, null)
        val justLongEnough = db.startNap(1, 2_000_000)
        db.updateNap(justLongEnough, SnoreRules.MIN_NAP_MS, 0, 0, null)
        val stoppedShort = db.startNap(1, 3_000_000)
        db.updateNap(stoppedShort, 0, 0, 0, NapEnd.STOPPED)
        assertEquals(listOf(short), db.closeInterruptedNaps(null))
        assertEquals(3, db.naps().size) // the caller deletes
    }

    @Test fun runningNapLeftAlone() {
        val old = db.startNap(1, 1_000)
        val running = db.startNap(1, 2_000_000)
        assertEquals(listOf(old), db.closeInterruptedNaps(running))
        assertNull(db.naps().first { it.id == running }.end)
    }

    @Test fun markAndUnmark() {
        val nap = db.startNap(1, 0)
        val id = clip(nap, 10)
        assertFalse(db.clips(nap).single().marked)
        db.markClip(id, true)
        assertTrue(db.clips(nap).single().marked)
        db.markClip(id, false)
        assertFalse(db.clips(nap).single().marked)
    }

    @Test fun napWhoChanges() {
        val nap = db.startNap(BOTH, 0)
        db.labelClip(clip(nap, 10), 2)
        db.setNapWho(nap, 1)
        assertEquals(1, db.naps().single().who)
        assertEquals(2L, db.clips(nap).single().who)
    }

    @Test fun clipLabelledAndCleared() {
        val nap = db.startNap(BOTH, 0)
        val id = clip(nap, 10)
        db.labelClip(id, BOTH)
        assertEquals(BOTH, db.clips(nap).single().who)
        db.labelClip(id, null)
        assertNull(db.clips(nap).single().who)
    }

    @Test fun clipsStartUnlabelled() {
        val nap = db.startNap(BOTH, 0)
        val other = db.startNap(1, 100)
        clip(nap, 20); clip(nap, 10); clip(other, 5)
        assertEquals(listOf(10L, 20L), db.clips(nap).map { it.at }) // oldest first, this nap only
        assertEquals(listOf(null, null), db.clips(nap).map { it.who })
    }
}
