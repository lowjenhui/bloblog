package app.bloblog

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZoneOffset

/** A Save-to target: records the open mode, and fails name lookups like a provider that dropped its grant. */
class FakeProvider : android.content.ContentProvider() {
    var mode: String? = null
    val file by lazy { java.io.File(context!!.cacheDir, "out.csv") }
    override fun openFile(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor {
        this.mode = mode
        return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.parseMode(mode))
    }
    override fun onCreate() = true
    override fun query(uri: android.net.Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): android.database.Cursor =
        throw SecurityException("no grant")
    override fun getType(uri: android.net.Uri): String? = null
    override fun insert(uri: android.net.Uri, values: ContentValues?): android.net.Uri? = null
    override fun delete(uri: android.net.Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: android.net.Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CsvExportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val utc: ZoneId = ZoneOffset.UTC
    private val head = "date,time,weight_kg,person,in_health_connect,taken_at,scale_id,raw_hex,health_connect_id,tags,note\n"

    @Before fun fresh() { Db.resetForTests(); context.deleteDatabase("bloblog.db") }

    private fun add(at: Long, centi: Int, person: Long?, written: Boolean = false) {
        Db(context).writableDatabase.insert("reading", null, ContentValues().apply {
            put("taken_at", at); put("weight_centi", centi); put("scale_id", "s"); put("raw_hex", "")
            if (person != null) put("person_id", person); put("hc_written", if (written) 1 else 0)
        })
    }

    private fun provider(): FakeProvider = Robolectric.buildContentProvider(FakeProvider::class.java).create("fake").get()
    private val uri = android.net.Uri.parse("content://fake/out.csv")

    @Test fun overwritingTruncates() {
        val p = provider()
        writeCsv(context.contentResolver, uri, head)
        assertEquals("wt", p.mode)
        assertEquals(head, p.file.readText())
    }

    @Test fun displayNameSurvivesProviderError() {
        provider()
        assertNull(displayName(context.contentResolver, uri))
    }

    @Test fun csvHeaderAndOrder() {
        val db = Db(context); db.addPerson("Alex", 6500, true)
        add(1_700_000_100_000L, 6570, 1, true); add(1_700_000_000_000L, 6565, 1)
        assertEquals(head + "2023-11-14,22:13,65.65,Alex,no,1700000000000,s,,reading-2,,\n2023-11-14,22:15,65.70,Alex,yes,1700000100000,s,,reading-1,,\n", weighInsCsv(Db(context), utc))
    }

    @Test fun csvUnassignedAndHidden() {
        val db = Db(context); db.addPerson("Alex", 6500, true); db.addPerson("Sam", 7000, false)
        add(1_700_000_000_000L, 5500, null); add(1_700_000_100_000L, 7000, 2)
        assertEquals(head + "2023-11-14,22:13,55.00,,no,1700000000000,s,,reading-1,,\n2023-11-14,22:15,70.00,Sam,no,1700000100000,s,,reading-2,,\n", weighInsCsv(Db(context), utc))
    }

    @Test fun csvQuotesNames() {
        val db = Db(context); db.addPerson("Stone, \"J\"", 6500, true)
        add(1_700_000_000_000L, 6565, 1)
        assertEquals(head + "2023-11-14,22:13,65.65,\"Stone, \"\"J\"\"\",no,1700000000000,s,,reading-1,,\n", weighInsCsv(Db(context), utc))
    }

    @Test fun csvLocalTime() {
        val db = Db(context); db.addPerson("Alex", 6500, true)
        add(1_700_000_000_000L, 6565, 1)
        assertEquals(head + "2023-11-15,06:13,65.65,Alex,no,1700000000000,s,,reading-1,,\n", weighInsCsv(Db(context), ZoneId.of("Asia/Singapore")))
    }

    @Test fun csvTagsAndNote() {
        val db = Db(context); db.addPerson("Alex", 6500, true)
        add(1_700_000_000_000L, 6565, 1)
        db.setTag(1, db.tags()[1].id, true); db.setTag(1, db.tags()[0].id, true); db.setNote(1, "cake, \"big\"")
        assertEquals(head + "2023-11-14,22:13,65.65,Alex,no,1700000000000,s,,reading-1,Ate out;Late dinner,\"cake, \"\"big\"\"\"\n", weighInsCsv(Db(context), utc))
    }
}
