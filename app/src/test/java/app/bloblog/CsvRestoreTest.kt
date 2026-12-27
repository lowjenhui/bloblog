package app.bloblog

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CsvRestoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val utc: ZoneId = ZoneOffset.UTC
    private val old = "date,time,weight_kg,person,in_health_connect\n"
    private val new = "date,time,weight_kg,person,in_health_connect,taken_at,scale_id,raw_hex,health_connect_id\n"
    private val at = 1_700_000_000_000L // 2023-11-14 22:13:20 UTC

    @Before fun fresh() { wipe() }
    private fun wipe() { Db.resetForTests(); context.deleteDatabase("bloblog.db") }
    private fun db() = Db.get(context)
    private fun setup(owner: String = "Alex") = db().addPerson(owner, 6500, true)
    private fun restore(csv: String) = db().restore(parseWeighIns(csv, utc))
    private fun add(atMs: Long, centi: Int, person: Long?, written: Boolean, scale: String, raw: String, hcId: String?) =
        db().writableDatabase.insert("reading", null, ContentValues().apply {
            put("taken_at", atMs); put("weight_centi", centi); put("scale_id", scale); put("raw_hex", raw)
            put("person_id", person); put("hc_written", if (written) 1 else 0); put("hc_id", hcId)
        })
    private fun id(name: String) = db().people().first { it.name == name }.id
    private fun of(name: String) = db().latest().filter { it.personId == id(name) }
    private fun names() = db().people().map { it.name }

    /** Everything a restore must bring back, by name rather than row id. */
    private fun snapshot(): List<String> {
        val names = db().people().associate { it.id to it.name }
        return db().readableDatabase.rawQuery("SELECT taken_at, weight_centi, person_id, scale_id, raw_hex, hc_id, id FROM reading ORDER BY taken_at", null).use { c ->
            buildList { while (c.moveToNext()) add(listOf(c.getLong(0), c.getInt(1), names[c.getLong(2)], c.getString(3), c.getString(4), c.getString(5) ?: "reading-${c.getLong(6)}").joinToString("|")) }
        }
    }

    @Test fun roundTrip() {
        setup(); db().addPerson("Sam Lee", 5500, false)
        add(at, 6500, id("Alex"), true, "ed673986b4d7", "aa bb 01", "reading-a")
        add(at + 100_000, 5510, id("Sam Lee"), false, "ed673986b4d7", "aa bb 02", "reading-b")
        add(at + 200_000, 8100, null, false, "ed673986b4d7", "aa bb 03", null) // saved before version 3
        val before = snapshot()
        val csv = weighInsCsv(db(), utc)
        wipe(); setup()
        val s = restore(csv)
        assertEquals(3, s.added); assertEquals(0, s.skipped)
        assertEquals(before, snapshot())
        assertEquals(listOf("Alex", "Sam Lee"), names())
    }

    @Test fun restoreTwiceAddsNothing() {
        setup()
        val csv = old + "2023-11-14,22:13,65.00,Alex,no\n2023-11-14,22:15,65.10,,no\n"
        assertEquals(2, restore(csv).added)
        val s = restore(csv)
        assertEquals(0, s.added); assertEquals(2, s.skipped)
        assertEquals(2, db().latest().size)
    }

    @Test fun oldFormatThenNewFormatAddsNothing() {
        setup()
        assertEquals(1, restore(old + "2023-11-14,22:13,65.00,Alex,yes\n").added)
        val s = restore(new + "2023-11-14,22:13,65.00,Alex,yes,$at,s,,reading-a\n")
        assertEquals(0, s.added); assertEquals(1, s.skipped)
        assertEquals(1, db().latest().size)
    }

    @Test fun oldFormatYesIsNotResent() {
        setup()
        restore(old + "2023-11-14,22:13,65.00,Alex,yes\n2023-11-14,22:15,65.10,Alex,no\n")
        val (no, yes) = db().latest()
        assertTrue(yes.written); assertEquals("", yes.hcId)
        assertFalse(no.written); assertTrue(no.hcId.startsWith("reading-") && no.hcId.length > 40)
        assertEquals(listOf(no.id), db().pendingForMe().map { it.id })
        assertEquals(java.time.Instant.parse("2023-11-14T22:13:00Z").toEpochMilli(), yes.takenAt)
        assertTrue(weighInsCsv(db(), utc).contains(",yes,${yes.takenAt},,,\n")) // an unknown ID stays blank in the file
    }

    @Test fun idRowsAreResentUnderSameId() {
        setup()
        restore(new + "2023-11-14,22:13,65.00,Alex,yes,$at,s,aa,reading-a\n")
        val r = db().pendingForMe().single()
        assertEquals("reading-a", r.hcId); assertEquals(at, r.takenAt)
    }

    @Test fun ownerFoundByHealthConnectWhenNameDiffers() {
        setup("Alex L")
        val s = restore(old + "2023-11-14,22:13,65.00,Alex,yes\n2023-11-14,22:15,55.00,Sam Lee,no\n2023-11-15,22:15,55.20,Sam Lee,no\n")
        assertEquals(listOf("Alex L" to 1, "Sam Lee" to 2), s.counts)
        assertEquals("Sam Lee", s.newPerson)
        assertEquals(listOf("Alex L", "Sam Lee"), names())
        assertEquals(1, of("Alex L").size)
    }

    @Test fun addsSecondPerson() {
        setup()
        val csv = old + "2023-11-15,22:13,55.40,Sam Lee,no\n2023-11-14,22:13,55.00,Sam Lee,no\n2023-11-14,22:15,65.00,Alex,no\n"
        val preview = db().previewRestore(parseWeighIns(csv, utc))
        assertEquals(listOf("Alex"), names()) // a preview writes nothing
        assertTrue(db().latest().isEmpty())
        assertEquals(preview, restore(csv))
        assertEquals("Sam Lee", preview.newPerson)
        assertEquals(listOf("Alex" to 1, "Sam Lee" to 2), preview.counts)
        assertEquals(5500, db().startWeight(id("Sam Lee")))
        assertEquals(2, of("Sam Lee").size)
    }

    @Test fun thirdNameIsUnassigned() {
        setup()
        val s = restore(old + "2023-11-14,22:13,65.00,Alex,no\n2023-11-14,22:15,30.00,Kim,no\n" +
            "2023-11-14,22:17,55.00,Sam Lee,no\n2023-11-15,22:17,55.00,Sam Lee,no\n2023-11-15,22:19,81.00,,no\n")
        assertEquals(listOf("Alex", "Sam Lee"), names())
        assertEquals(listOf("Alex" to 1, "Sam Lee" to 2, null to 2), s.counts)
        assertEquals(listOf(8100, 3000), db().unassigned().reversed().map { it.weightCentiKg })
    }

    @Test fun namesMatchIgnoringCase() {
        setup(); db().addPerson("Sam Lee", 5500, false)
        val s = restore(old + "2023-11-14,22:13,65.00,ALEX,no\n2023-11-14,22:15,55.00,sam lee,no\n")
        assertNull(s.newPerson)
        assertEquals(listOf("Alex" to 1, "Sam Lee" to 1), s.counts)
        assertEquals(1, of("Alex").size); assertEquals(1, of("Sam Lee").size)
    }

    @Test fun bomCrLfAndQuotes() {
        val rows = parseWeighIns("\uFEFFdate,time,weight_kg,person,in_health_connect\r\n" +
            "\"2023-11-14\",22:13,65.7,\"Stone, \"\"J\"\"\",\"yes\"\r\n,,,,\r\n\r\n", utc)
        assertEquals(listOf(CsvRow(1_699_999_980_000L, 6570, "Stone, \"J\"", true, "", "", null)), rows)
    }

    @Test fun rejectsBadHeader() {
        for (bad in listOf("", "hello", "date,time,weight_kg,person\n2023-11-14,22:13,65.00,Alex\n", "date,time,weight,person,in_health_connect\n",
            "date,time,weight_kg,person,in_health_connect,date\n")) {
            assertThrows(bad, IllegalArgumentException::class.java) { parseWeighIns(bad, utc) }
        }
    }

    @Test fun rejectsOneBadRow() {
        val good = "2023-11-14,22:13,65.00,Alex,no\n"
        for (bad in listOf("14/11/2023,22:13,65.00,Alex,no", "2023-02-30,22:13,65.00,Alex,no", "2023-11-14,7:13,65.00,Alex,no",
            "2023-11-14,22:13,0,Alex,no", "2023-11-14,22:13,655.36,Alex,no", "2023-11-14,22:13,65.005,Alex,no", "2023-11-14,22:13,NaN,Alex,no",
            "2023-11-14,22:13,\"65,00\",Alex,no", "2023-11-14,22:13,65.00,Alex,maybe", "2023-11-14,22:13,65.00,Alex",
            "2023-11-14,22:13,65.00,\"Alex,no", "2023-11-14,22:13,65.00,\"Al\"ex,no")) {
            assertThrows(bad, IllegalArgumentException::class.java) { parseWeighIns(old + good + bad + "\n", utc) }
        }
        for (t in listOf("1.7E+12", "-1", "abc")) // a spreadsheet's rounding of the milliseconds isn't guessed at
            assertThrows(t, IllegalArgumentException::class.java) { parseWeighIns(new + "2023-11-14,22:13,65.00,Alex,no,$t,s,,a\n", utc) }
        assertEquals(65535, parseWeighIns(old + "2023-11-14,22:13,655.35,Alex,no\n", utc).single().centi)
    }

    @Test fun failureLeavesNothing() {
        setup()
        db().writableDatabase.execSQL("CREATE TRIGGER boom BEFORE INSERT ON reading WHEN NEW.weight_centi = 9999 BEGIN SELECT RAISE(ABORT, 'boom'); END")
        assertThrows(android.database.SQLException::class.java) {
            restore(old + "2023-11-14,22:13,55.00,Sam Lee,no\n2023-11-14,22:15,99.99,Alex,no\n")
        }
        assertTrue(db().latest().isEmpty())
        assertEquals(listOf("Alex"), names())
    }

    @Test fun removeWithUnknownIdSkipsHealthConnect() = runBlocking {
        setup()
        val id = add(at, 6500, id("Alex"), true, "", "", "")
        assertTrue(HealthConnect.remove(context, id))
        val r = db().reading(id)!!
        assertFalse(r.written)
        assertTrue(r.hcId, r.hcId.startsWith("reading-") && r.hcId.length > 40)
    }
}
