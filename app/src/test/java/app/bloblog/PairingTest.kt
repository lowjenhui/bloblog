package app.bloblog

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

private const val MINE = "ed673986b4d7"
private const val OTHER = "0102030405ff"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PairingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val adapter get() = context.getSystemService(BluetoothManager::class.java).adapter
    private val scans get() = shadowOf(adapter.bluetoothLeScanner).activeScans
    private val noHc = object : HcPort {
        override suspend fun remove(readingId: Long) = true
        override suspend fun write(r: Reading) {}
        override suspend fun canWrite() = false
    }

    @Before fun fresh() { Db.resetForTests(); context.deleteDatabase("bloblog.db"); Scanner.resetForTests() }

    private fun db() = Db.get(context)
    private fun ready() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(adapter).setEnabled(true)
    }

    private fun add(scaleId: String) = db().writableDatabase.insert("reading", null, ContentValues().apply {
        put("taken_at", 1_700_000_000_000L); put("weight_centi", 6500); put("scale_id", scaleId); put("raw_hex", "")
    })

    @Test fun autoPairsWhenOneScale() {
        add(MINE); add(MINE)
        ScalePrefs.autoPair(context, db())
        assertEquals(MINE, ScalePrefs.get(context))
    }

    @Test fun noAutoPairWithTwoScales() {
        add(MINE); add(OTHER)
        ScalePrefs.autoPair(context, db())
        assertNull(ScalePrefs.get(context))
    }

    @Test fun onlyAScaleIdIsPaired() {
        add("s")
        ScalePrefs.autoPair(context, db())
        assertNull(ScalePrefs.get(context))
    }

    @Test fun autoPairTriedOnce() {
        ScalePrefs.autoPair(context, db()) // nothing saved yet
        add(MINE)
        ScalePrefs.autoPair(context, db())
        assertNull(ScalePrefs.get(context))
    }

    @Test fun startAutoPairsAndFilters() {
        ready(); add(MINE)
        Scanner.start(context)
        assertEquals(MINE, ScalePrefs.get(context))
        assertEquals(8, scans.single().scanFilters().single().manufacturerData!!.size)
    }

    @Test fun otherScaleIgnoredWhenPaired() = runBlocking {
        db().addPerson("Alex", 6500, true); ScalePrefs.set(context, MINE)
        assertNull(handleWeighIn(context, db(), ScalePacket(OTHER, 0x23, 6500), byteArrayOf(1), 1_700_000_000_000L, noHc))
        assertEquals(0, db().latest().size)
        assertNotNull(handleWeighIn(context, db(), ScalePacket(MINE, 0x23, 6500), byteArrayOf(1), 1_700_000_000_000L, noHc))
        assertEquals(1, db().latest().size)
    }

    @Test fun anyScaleAcceptedWhenUnpaired() = runBlocking {
        db().addPerson("Alex", 6500, true)
        assertNotNull(handleWeighIn(context, db(), ScalePacket(OTHER, 0x23, 6500), byteArrayOf(1), 1_700_000_000_000L, noHc))
        Unit
    }

    @Test fun filterCarriesScaleId() {
        val paired = scanFilter(MINE)
        assertEquals(ScalePacket.MANUFACTURER_ID, paired.manufacturerId)
        val bytes = listOf(0xAA, 0xBB, 0xed, 0x67, 0x39, 0x86, 0xb4, 0xd7).map { it.toByte() }.toByteArray()
        assertArrayEquals(bytes, paired.manufacturerData)
        assertArrayEquals(ByteArray(8) { -1 }, paired.manufacturerDataMask)
        assertArrayEquals(bytes.copyOf(2), scanFilter(null).manufacturerData)
        assertArrayEquals(byteArrayOf(-1, -1), scanFilter(null).manufacturerDataMask)
    }

    @Test fun restartStopsFirst() {
        ready()
        Scanner.start(context)
        ScalePrefs.set(context, MINE)
        assertEquals(Scanner.State.LISTENING, Scanner.restart(context))
        assertEquals(8, scans.single().scanFilters().single().manufacturerData!!.size)
    }

    @Test fun stateStartsOnceThenRemembers() {
        assertEquals(Scanner.State.NO_PERMISSION, Scanner.state(context))
        ready()
        assertEquals(Scanner.State.LISTENING, Scanner.state(context))
        assertEquals(Scanner.State.LISTENING, Scanner.state(context))
        assertEquals(1, scans.size)
        shadowOf(adapter).setEnabled(false)
        assertEquals(Scanner.State.BLUETOOTH_OFF, Scanner.state(context))
        shadowOf(adapter).setEnabled(true) // the old scan may be gone, so it starts again
        assertEquals(Scanner.State.LISTENING, Scanner.state(context))
        assertEquals(2, scans.size)
    }

    @Test fun statusTexts() {
        val zone = ZoneId.of("Asia/Singapore")
        fun ms(d: Int, h: Int, m: Int) = LocalDateTime.of(2026, 11, d, h, m).atZone(zone).toInstant().toEpochMilli()
        val now = ms(26, 12, 0)
        fun s(state: Scanner.State, at: Long?) = scaleStatus(state, at, now, zone)
        assertEquals("Listening · last weigh-in caught today at 07:42", s(Scanner.State.LISTENING, ms(26, 7, 42)))
        assertEquals("Listening · last weigh-in caught Wed 25 Nov at 07:15", s(Scanner.State.LISTENING, ms(25, 7, 15)))
        assertEquals("Listening · no weigh-ins caught yet", s(Scanner.State.LISTENING, null))
        assertEquals("Not listening: Bluetooth is off · no weigh-ins caught yet", s(Scanner.State.BLUETOOTH_OFF, null))
        assertEquals("Not listening: Bluetooth isn't allowed · no weigh-ins caught yet", s(Scanner.State.NO_PERMISSION, null))
        assertEquals("Not listening: reopen Blob-log to try again · no weigh-ins caught yet", s(Scanner.State.FAILED, null))
    }

    @Test fun deletedWeighInStillCounts() {
        assertNull(db().lastCaughtAt())
        add(MINE) // no last_capture yet, as just after an upgrade
        assertEquals(1_700_000_000_000L, db().lastCaughtAt())
        val id = db().saveIfNew(ScalePacket(MINE, 0x23, 7000), 1_700_000_500_000L, byteArrayOf(1))!!
        db().delete(id)
        assertEquals(1_700_000_500_000L, db().lastCaughtAt())
    }
}
