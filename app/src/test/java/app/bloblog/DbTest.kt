package app.bloblog

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth
import java.time.ZoneId
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35]) // Robolectric 4.18.1 has no SDK 36 jar
class DbTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packet = ScalePacket("id", 0x23, 6765)
    private val raw = byteArrayOf(1, 2)

    @Before fun freshDb() { Db.resetForTests(); context.deleteDatabase("bloblog.db") }

    @Test fun dedupesAcrossInstances() {
        assertTrue(Db(context).saveIfNew(packet, 0, raw) != null)
        assertNull(Db(context).saveIfNew(packet, 30_000, raw))
        assertNull(Db(context).saveIfNew(packet, 60_000, raw))
        assertEquals(1, Db(context).latest().size)
    }

    @Test fun referenceWeights() {
        val db = Db(context)
        db.addPerson("Me", 6630, isMe = true)
        val pid = db.people().single().id
        assertEquals(6630, db.refs(0, PeopleMode.DUO)[pid])
        val id = db.saveIfNew(ScalePacket("id", 0x23, 6700), 0, raw)!!
        db.setPerson(id, pid)
        assertEquals(6700, db.refs(0, PeopleMode.DUO)[pid])
    }

    private fun Db.add(w: Int, at: Long, person: Long? = null) {
        val id = saveIfNew(ScalePacket("id", 0x23, w), at, raw)!!
        if (person != null) setPerson(id, person)
    }

    private val day = 86_400_000L

    @Test fun refsUseSevenDayAverage() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        val pid = db.people().single().id
        val now = 20 * day
        db.add(6000, now - 10 * day, pid)
        db.add(6600, now - 3 * day, pid)
        db.add(6700, now - 1 * day, pid)
        assertEquals(6650, db.refs(now, PeopleMode.DUO)[pid])
    }

    @Test fun luggageHeldBack() {
        val db = Db(context)
        db.addPerson("Me", 6600, isMe = true)
        db.addPerson("Guest", 7840, isMe = false)
        assertNull(assign(8160, db.refs(0, PeopleMode.DUO)))
    }

    @Test fun backfillOnlyNewPerson() {
        val db = Db(context)
        db.add(7800, 0)
        db.add(6610, day)
        db.addPerson("Me", 6630, isMe = true)
        db.addPerson("Guest", 7840, isMe = false)
        val guest = db.people().last().id
        assertEquals(1, db.backfill(guest))
        assertEquals(listOf(null, guest), db.latest().map { it.personId }) // newest (6610) first
        assertTrue(db.pendingForMe().isEmpty())
    }

    @Test fun pendingForMe() {
        val db = Db(context)
        db.addPerson("Me", 6630, isMe = true)
        val id = db.saveIfNew(packet, 0, raw)!!
        db.setPerson(id, db.me()!!.id)
        assertEquals(listOf(id), db.pendingForMe().map { it.id })
        db.markWritten(id, true)
        assertTrue(db.pendingForMe().isEmpty())
    }

    @Test fun upgradesV1() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("bloblog.db"), null).apply {
            execSQL("CREATE TABLE reading (id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL, scale_id TEXT NOT NULL, raw_hex TEXT NOT NULL)")
            execSQL("INSERT INTO reading VALUES (1, 1000, 6765, 'id', '00')")
            version = 1
            close()
        }
        val db = Db(context)
        assertEquals(Reading(1, 1000, 6765, null, false), db.latest().single())
        assertTrue(db.pendingForMe().isEmpty())
    }

    @Test fun refsIgnoreLaterReadings() {
        val db = Db(context)
        db.addPerson("Me", 6630, isMe = true)
        val pid = db.people().single().id
        val day = 86_400_000L
        val later = db.saveIfNew(ScalePacket("id", 0x23, 7000), 20 * day, raw)!!
        db.setPerson(later, pid)
        // At day 5 nothing is in the last 7 days and the only assigned reading is from day 20,
        // so the reference falls back to the start weight, not the later reading.
        assertEquals(6630, db.refs(5 * day, PeopleMode.DUO)[pid])
    }

    @Test fun readingsForRange() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        val pid = db.people().single().id
        db.add(6000, 1000, pid); db.add(6100, 2000, pid); db.add(6200, 3000, pid); db.add(6300, 2500)
        assertEquals(listOf(6000, 6100), db.readingsFor(pid, 1000, 3000).map { it.weightCentiKg })
    }

    @Test fun historyIncludesUnassigned() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        db.addPerson("Guest", 7800, isMe = false)
        val (me, guest) = db.people().map { it.id }
        val sgt = ZoneId.of("Asia/Singapore")
        val t = 1_700_000_000_000L // Nov 2023
        db.add(6000, t, me); db.add(7800, t + 1000, guest); db.add(6100, t + 2000)
        db.add(6200, t + 400 * day, me) // another month
        assertEquals(listOf(6100, 6000), db.historyMonth(me, YearMonth.of(2023, 11), sgt).map { it.weightCentiKg })
        assertEquals(listOf(6100), db.unassigned().map { it.weightCentiKg })
    }

    @Test fun readingCarriesWritten() {
        val db = Db(context)
        val id = db.saveIfNew(packet, 0, raw)!!
        assertEquals(false, db.reading(id)!!.written)
        db.markWritten(id, true)
        assertEquals(true, db.reading(id)!!.written)
    }

    @Test fun monthsUseLocalZone() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        val pid = db.people().single().id
        val sgt = ZoneId.of("Asia/Singapore")
        db.add(6000, java.time.ZonedDateTime.of(2026, 10, 31, 23, 59, 0, 0, sgt).toInstant().toEpochMilli(), pid)
        db.add(6000, java.time.ZonedDateTime.of(2026, 12, 1, 0, 0, 0, 0, sgt).toInstant().toEpochMilli() + 1, pid)
        assertEquals(listOf(YearMonth.of(2026, 10), YearMonth.of(2026, 12)), db.months(pid, sgt))
    }

    @Test fun updatePersonPersists() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        val pid = db.people().single().id
        db.updatePerson(pid, "Rin", 6500)
        assertEquals("Rin", db.people().single().name)
        assertEquals(6500, db.startWeight(pid))
    }

    @Test fun personOrder() {
        val db = Db(context)
        db.addPerson("Me", 6000, isMe = true)
        db.addPerson("Guest", 7800, isMe = false)
        assertEquals(listOf(0, 1), db.people().map { it.order })
    }

    @Test fun deletedWeighInStaysDeleted() {
        val db = Db(context)
        db.delete(db.saveIfNew(packet, 0, raw)!!)
        assertNull(db.saveIfNew(packet, 2_000, raw))
        assertTrue(db.saveIfNew(packet, 121_000, raw) != null)
    }

    @Test fun hcIdsAreUniqueAcrossInstalls() {
        fun install(): Reading = Db(context).use { db -> db.reading(db.saveIfNew(packet, 0, raw)!!)!! }
        val first = install()
        context.deleteDatabase("bloblog.db")
        val second = install()
        assertEquals(first.id, second.id)
        assertNotEquals(first.hcId, second.hcId)
    }

    @Test fun upgradesV2KeepsLegacyHcId() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("bloblog.db"), null).apply {
            execSQL("CREATE TABLE reading (id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL, " +
                "scale_id TEXT NOT NULL, raw_hex TEXT NOT NULL, person_id INTEGER, hc_written INTEGER NOT NULL DEFAULT 0)")
            execSQL("CREATE TABLE person (id INTEGER PRIMARY KEY, name TEXT NOT NULL, start_weight_centi INTEGER NOT NULL, is_me INTEGER NOT NULL)")
            execSQL("INSERT INTO reading VALUES (7, 1000, 6765, 'id', '00', NULL, 1)")
            version = 2
            close()
        }
        val db = Db(context)
        assertEquals("reading-7", db.reading(7)!!.hcId)
        assertTrue(db.reading(7)!!.written)
        // Just upgraded, so no last capture yet: the newest reading stands in for it.
        assertNull(db.saveIfNew(packet, 2_000, raw))
    }

    private val sevenTags = listOf("Ate out", "Late dinner", "Alcohol", "Travel", "Ill", "Exercise", "Poor sleep")

    private fun oldDb(v: Int, vararg sql: String) = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("bloblog.db"), null).run {
        sql.forEach { execSQL(it) }
        version = v
        close()
    }

    private val readingV1 = "CREATE TABLE reading (id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL, scale_id TEXT NOT NULL, raw_hex TEXT NOT NULL"
    private val personV2 = "CREATE TABLE person (id INTEGER PRIMARY KEY, name TEXT NOT NULL, start_weight_centi INTEGER NOT NULL, is_me INTEGER NOT NULL)"
    private val v3 = arrayOf("$readingV1, person_id INTEGER, hc_written INTEGER NOT NULL DEFAULT 0, hc_id TEXT)", personV2,
        "CREATE TABLE last_capture (id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL)")

    private val v4 = arrayOf(*v3,
        "ALTER TABLE person ADD COLUMN goal_centi INTEGER",
        "ALTER TABLE reading ADD COLUMN note TEXT",
        "CREATE TABLE tag (id INTEGER PRIMARY KEY, name TEXT NOT NULL, name_key TEXT NOT NULL UNIQUE, hidden INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE reading_tag (reading_id INTEGER NOT NULL, tag_id INTEGER NOT NULL, PRIMARY KEY (reading_id, tag_id))",
        *sevenTags.map { "INSERT INTO tag (name, name_key) VALUES ('$it', '${it.lowercase()}')" }.toTypedArray())

    @Test fun upgradesV4KeepsEverything() {
        oldDb(4, *v4,
            "INSERT INTO person VALUES (1, 'Alex', 6630, 1, 6300)",
            "INSERT INTO reading VALUES (7, 1000, 6765, 'id', '01 02', 1, 1, 'reading-a', 'late')",
            "INSERT INTO reading_tag VALUES (7, 4)",
            "INSERT INTO last_capture VALUES (1, 1000, 6765)")
        val db = Db(context)
        assertEquals(listOf(Reading(7, 1000, 6765, 1, true, "reading-a")), db.latest())
        assertEquals(6300, db.me()!!.goalCenti)
        assertEquals("id" to "01 02", db.captured()[7L])
        assertEquals(1000L, db.lastCaughtAt())
        assertEquals(sevenTags, db.tags().map { it.name })
        assertEquals("late", db.details()[7L]!!.note)
        assertEquals(listOf("Travel"), db.details()[7L]!!.tags.map { it.name })
        assertTrue(db.naps().isEmpty())
        assertTrue(db.clips(db.startNap(1, 0)).isEmpty())
    }

    @Test fun freshInstallHasSevenTags() {
        val tags = Db(context).tags()
        assertEquals(sevenTags, tags.map { it.name })
        assertTrue(tags.none { it.hidden })
    }

    @Test fun upgradesV3KeepsEverything() {
        oldDb(3, *v3,
            "INSERT INTO person VALUES (1, 'Alex', 6630, 1)", "INSERT INTO person VALUES (2, 'Sam Lee', 5500, 0)",
            "INSERT INTO reading VALUES (7, 1000, 6765, 'id', '01 02', 1, 1, 'reading-a')",
            "INSERT INTO reading VALUES (8, 2000, 8120, 'id', '03', NULL, 0, NULL)",
            "INSERT INTO last_capture VALUES (1, 2000, 8120)")
        val db = Db(context)
        assertEquals(listOf(Reading(8, 2000, 8120, null, false, "reading-8"), Reading(7, 1000, 6765, 1, true, "reading-a")), db.latest())
        assertEquals(listOf("Alex" to true, "Sam Lee" to false), db.people().map { it.name to it.isMe })
        assertEquals(listOf(null, null), db.people().map { it.goalCenti })
        assertEquals(6630, db.startWeight(1))
        assertEquals("id" to "01 02", db.captured()[7L])
        assertEquals(2000L, db.lastCaughtAt())
        assertEquals(sevenTags, db.tags().map { it.name })
        assertTrue(db.details().isEmpty())
    }

    @Test fun upgradesV1ToV4() {
        oldDb(1, "$readingV1)", "INSERT INTO reading VALUES (1, 1000, 6765, 'id', '00')")
        val db = Db(context)
        assertEquals(Reading(1, 1000, 6765, null, false), db.latest().single())
        assertEquals(sevenTags, db.tags().map { it.name })
        db.setNote(1, "late")
        assertEquals("late", db.details()[1L]!!.note)
        db.addPerson("Alex", 6500, true, 6300)
        assertEquals(6300, db.me()!!.goalCenti)
    }

    @Test fun everyUpgradeEndsWithTheSameTables() {
        fun shape(): List<String> = Db(context).use { db ->
            val r = db.readableDatabase
            listOf("reading", "person", "last_capture", "tag", "reading_tag", "nap", "snore_clip").flatMap { t ->
                r.rawQuery("PRAGMA table_info($t)", null).use { c -> buildList { while (c.moveToNext()) add("$t ${c.getString(1)} ${c.getString(2)} ${c.getInt(3)} ${c.getString(4)} ${c.getInt(5)}") } }
            } + db.tags().map { it.name } + "version ${r.version}"
        }
        val fresh = shape()
        for (old in listOf(
            1 to arrayOf("$readingV1)"),
            2 to arrayOf("$readingV1, person_id INTEGER, hc_written INTEGER NOT NULL DEFAULT 0)", personV2),
            3 to v3,
            4 to v4,
        )) {
            context.deleteDatabase("bloblog.db")
            oldDb(old.first, *old.second)
            assertEquals("from ${old.first}", fresh, shape())
        }
        assertTrue(fresh.contains("version 5"))
        assertTrue(fresh.containsAll(sevenTags))
    }

    @Test fun deletedWeighInTakesItsTags() {
        val db = Db(context)
        val first = db.saveIfNew(packet, 0, raw)!!
        db.setTag(first, db.tags()[0].id, true); db.setNote(first, "cake")
        assertEquals(1, db.details().size)
        db.delete(first)
        val next = db.saveIfNew(packet, 200_000, raw)!!
        assertEquals(first, next) // SQLite reuses the newest row's id
        assertTrue(db.details().isEmpty())
    }

    @Test fun tagOnMissingWeighInIsNotKept() {
        val db = Db(context)
        db.setTag(1, db.tags()[0].id, true) // no weigh-in 1 yet
        db.saveIfNew(packet, 0, raw)
        assertTrue(db.details().isEmpty())
    }

    @Test fun tagNamesMatchIgnoringCase() {
        val db = Db(context)
        val id = db.addTag("  Café ")
        assertEquals(id, db.addTag("CAFÉ"))
        assertEquals(sevenTags + "Café", db.tags().map { it.name })
        assertEquals(db.tags()[0].id, db.addTag("ate OUT"))
    }

    @Test fun hiddenTagStaysOnWeighIn() {
        val db = Db(context)
        val id = db.saveIfNew(packet, 0, raw)!!
        val travel = db.tags().first { it.name == "Travel" }.id
        db.setTag(id, travel, true)
        db.hideTag(travel)
        assertTrue(db.tags().first { it.id == travel }.hidden)
        assertEquals(listOf("Travel"), db.details()[id]!!.tags.map { it.name })
    }

    @Test fun addingHiddenTagShowsItAgain() {
        val db = Db(context)
        val travel = db.tags().first { it.name == "Travel" }.id
        db.hideTag(travel)
        assertEquals(travel, db.addTag("travel"))
        assertEquals(false, db.tags().first { it.id == travel }.hidden)
        assertEquals(7, db.tags().size)
    }

    @Test fun goalPersistsAndClears() {
        val db = Db(context)
        val id = db.addPerson("Alex", 6500, true)
        assertNull(db.me()!!.goalCenti)
        db.updatePerson(id, "Alex", 6500, 6300)
        assertEquals(6300, Db(context).me()!!.goalCenti)
        db.updatePerson(id, "Alex", 6500, null)
        assertNull(db.me()!!.goalCenti)
    }
}
