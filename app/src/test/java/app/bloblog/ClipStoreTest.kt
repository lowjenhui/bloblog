package app.bloblog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: Db
    private val snores = File(context.filesDir, "snores")
    private val pcm = shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE)
    private val size = 44 + 2 * 5L // one clip of [pcm] on disk
    private var free = SnoreRules.MIN_FREE_BYTES

    @Before fun fresh() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db"); snores.deleteRecursively(); db = Db(context)
    }

    private fun store(limit: Long = SnoreRules.MAX_CLIP_BYTES) = ClipStore(context, db, limit) { free }
    private fun spec(from: Long, kind: ClipKind = ClipKind.SNORE) = ClipSpec(from, kind, 0.5f, -40f)
    private fun files() = snores.walk().filter { it.isFile }.map { it.relativeTo(snores).path }.sorted().toList()
    private fun nap(id: Long) = db.naps().first { it.id == id }

    @Test fun wavRoundTrip() {
        val nap = db.startNap(1, 1_000_000)
        val store = store()
        val id = store.save(nap, 1_000_000, spec(32_000, ClipKind.OTHER), pcm)!!
        val clip = db.clips(nap).single()
        assertEquals(SnoreClip(id, nap, 1_002_000, clip.file, ClipKind.OTHER, 0.5f, -40f, false, null), clip)
        assertArrayEquals(pcm, store.read(clip))
        assertEquals(listOf("$nap/32000.wav"), files())

        val bytes = File(snores, "$nap/32000.wav").readBytes()
        assertEquals(size, bytes.size.toLong())
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun text(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
        assertEquals(listOf("RIFF", "WAVE", "fmt ", "data"), listOf(text(0), text(8), text(12), text(36)))
        assertEquals(bytes.size - 8, b.getInt(4))
        assertEquals(16, b.getInt(16))
        assertEquals(1, b.getShort(20).toInt()) // PCM
        assertEquals(1, b.getShort(22).toInt()) // mono
        assertEquals(SnoreRules.SAMPLE_RATE, b.getInt(24))
        assertEquals(SnoreRules.SAMPLE_RATE * 2, b.getInt(28))
        assertEquals(2, b.getShort(32).toInt())
        assertEquals(16, b.getShort(34).toInt())
        assertEquals(10, b.getInt(40))
    }

    @Test fun oldestDeletedFirstAndCounted() {
        val first = db.startNap(1, 0)
        val second = db.startNap(1, 10_000_000)
        val store = store(limit = 3 * size) // room for two and no more: the total stays under
        store.save(first, 0, spec(0), pcm)
        store.save(first, 0, spec(16_000), pcm)
        assertEquals(2, db.clips(first).size)
        assertNotNull(store.save(second, 10_000_000, spec(0), pcm))
        assertEquals(listOf(1_000L), db.clips(first).map { it.at })
        assertEquals(1, db.clips(second).size)
        assertEquals(listOf("$first/16000.wav", "$second/0.wav"), files())
        assertEquals(1, nap(first).clipsDeleted)
        assertEquals(0, nap(second).clipsDeleted)
    }

    @Test fun minutesStayWhenClipsGo() {
        val old = db.startNap(1, 0)
        val store = store(limit = 2 * size)
        store.save(old, 0, spec(0), pcm)
        db.updateNap(old, 600_000, 120_000, 0, NapEnd.STOPPED)
        val new = db.startNap(1, 10_000_000)
        store.save(new, 10_000_000, spec(0), pcm)
        assertTrue(db.clips(old).isEmpty())
        assertEquals(Nap(old, 1, 0, 600_000, 120_000, 0, NapEnd.STOPPED, 1, 0), nap(old))
    }

    @Test fun nearlyFullPhoneSkips() {
        val nap = db.startNap(1, 0)
        free = SnoreRules.MIN_FREE_BYTES - 1
        assertNull(store().save(nap, 0, spec(0), pcm))
        assertNull(store().save(nap, 0, spec(16_000), pcm))
        assertTrue(db.clips(nap).isEmpty())
        assertEquals(emptyList<String>(), files())
        assertEquals(2, nap(nap).clipsSkipped)
        assertEquals(0, nap(nap).clipsDeleted)
        free = SnoreRules.MIN_FREE_BYTES
        assertNotNull(store().save(nap, 0, spec(32_000), pcm))
    }

    @Test fun replacedClipIsNotCountedAsDeleted() {
        val nap = db.startNap(1, 0)
        val store = store()
        val id = store.save(nap, 0, spec(0, ClipKind.OTHER), pcm)!!
        val kept = store.save(nap, 0, spec(16_000), pcm)!!
        store.remove(id)
        assertEquals(listOf(kept), db.clips(nap).map { it.id })
        assertEquals(listOf("$nap/16000.wav"), files())
        assertEquals(0, nap(nap).clipsDeleted)
    }

    @Test fun deleteNapTakesFilesAndRows() {
        val keep = db.startNap(1, 0)
        val gone = db.startNap(1, 10_000_000)
        val store = store()
        store.save(keep, 0, spec(0), pcm)
        store.save(gone, 10_000_000, spec(0), pcm)
        store.deleteNap(gone)
        assertEquals(listOf(keep), db.naps().map { it.id })
        assertTrue(db.clips(gone).isEmpty())
        assertEquals(listOf("$keep/0.wav"), files())
        assertFalse(File(snores, "$gone").exists())
        assertEquals(0, nap(keep).clipsDeleted)
        // SQLite reuses the newest row's id
        val next = db.startNap(1, 20_000_000)
        assertEquals(gone, next)
        assertTrue(db.clips(next).isEmpty())
        assertFalse(File(snores, "$next").exists())
    }

    @Test fun nothingSavedForADeletedNap() {
        val nap = db.startNap(1, 0)
        store().deleteNap(nap)
        assertNull(store().save(nap, 0, spec(0), pcm))
        assertEquals(emptyList<String>(), files())
        assertTrue(db.clips(nap).isEmpty())
    }

    @Test fun missingFileReadsNull() {
        val nap = db.startNap(1, 0)
        val store = store()
        store.save(nap, 0, spec(0), pcm)
        File(snores, "$nap/0.wav").delete()
        assertNull(store.read(db.clips(nap).single()))
    }

    @Test fun unwritableFolderLeavesNothing() {
        val nap = db.startNap(1, 0)
        snores.mkdirs()
        File(snores, "$nap").writeText("in the way")
        assertNull(store().save(nap, 0, spec(0), pcm))
        assertTrue(db.clips(nap).isEmpty())
        assertEquals(listOf("$nap"), files())
    }

    @Test fun failedRenameLeavesNoTmp() {
        val nap = db.startNap(1, 0)
        File(snores, "$nap/0.wav/in-the-way").apply { parentFile!!.mkdirs(); writeText("x") }
        assertNull(store().save(nap, 0, spec(0), pcm))
        assertTrue(db.clips(nap).isEmpty())
        assertEquals(listOf("$nap/0.wav/in-the-way"), files())
    }
}
