package app.bloblog

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

private const val MINE = "ed673986b4d7"
private const val OTHER = "0102030405ff"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindScaleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app get() = shadowOf(context as Application)
    private val adapter get() = context.getSystemService(BluetoothManager::class.java).adapter
    private val scanner get() = shadowOf(adapter.bluetoothLeScanner)

    @Before fun fresh() {
        Db.resetForTests(); context.deleteDatabase("bloblog.db"); Scanner.resetForTests()
        app.grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(adapter).setEnabled(true)
    }

    private fun packet(id: String, centi: Int, status: Int = 0x23) = ByteArray(24).also {
        it[0] = 0xAA.toByte(); it[1] = 0xBB.toByte()
        for (i in 0 until 6) it[2 + i] = id.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        it[15] = status.toByte(); it[17] = centi.toByte(); it[18] = (centi shr 8).toByte()
    }

    private fun find() = Robolectric.buildActivity(FindScaleActivity::class.java).setup()
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(a: FindScaleActivity) = views(a.findViewById(android.R.id.content))
        .filter { it is TextView && it.visibility == View.VISIBLE }.map { (it as TextView).text.toString() }
    private fun tap(a: FindScaleActivity, t: String) {
        views(a.findViewById(android.R.id.content)).first { (it as? TextView)?.text?.toString() == t }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun pass(s: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(s))
    private val notFound = "No scale found. Make sure Bluetooth is on and step on the scale again."

    @Test fun showsLookingThenFound() {
        val c = find(); val a = c.get()
        assertTrue(shown(a).containsAll(listOf("Find your scale", "Step on your scale now. Keep your phone nearby.", "Looking for your scale…")))
        assertTrue("Use this scale" !in shown(a))
        assertEquals(1, scanner.scanCallbacks.size)
        a.onPacket(packet(MINE, 6765), 1_700_000_000_000L)
        assertTrue(shown(a).containsAll(listOf("Found it — 67.65 kg", "Use this scale")))
        pass(61) // found: no timeout
        assertTrue("Found it — 67.65 kg" in shown(a))
        c.pause().stop()
        assertEquals(0, scanner.scanCallbacks.size)
    }

    @Test fun measuringPacketIgnored() {
        val a = find().get()
        a.onPacket(packet(MINE, 6765, status = 0x02), 1L)
        assertTrue("Looking for your scale…" in shown(a))
        assertTrue("Use this scale" !in shown(a))
    }

    @Test fun newerScaleReplacesShown() {
        Db.get(context).addPerson("Alex", 6765, true)
        val a = find().get()
        a.onPacket(packet(OTHER, 8000), 1_700_000_000_000L)
        a.onPacket(packet(MINE, 6765), 1_700_000_005_000L)
        assertTrue("Found it — 67.65 kg" in shown(a))
        tap(a, "Use this scale")
        assertEquals(MINE, ScalePrefs.get(context))
    }

    @Test fun useThisScalePairsAndSaves() {
        Db.get(context).addPerson("Alex", 6765, true)
        val a = find().get()
        a.onPacket(packet(MINE, 6765), 1_700_000_000_000L)
        tap(a, "Use this scale")
        assertEquals(MINE, ScalePrefs.get(context))
        val r = Db.get(context).latest().single()
        assertEquals(1_700_000_000_000L, r.takenAt)
        assertEquals(6765, r.weightCentiKg)
        assertEquals(8, scanner.activeScans.single { it.pendingIntent() != null }.scanFilters().single().manufacturerData!!.size)
        assertTrue(a.isFinishing)
    }

    @Test fun repeatsKeepTheFirstTime() {
        owner()
        val a = find().get()
        a.onPacket(packet(MINE, 6765), 1_700_000_000_000L)
        a.onPacket(packet(MINE, 6765), 1_700_000_090_000L)
        tap(a, "Use this scale")
        assertEquals(listOf(1_700_000_000_000L), Db(context).latest().map { it.takenAt })
    }

    @Test fun alreadySavedWeighInNotDoubled() {
        Db.get(context).addPerson("Alex", 6765, true)
        Db.get(context).saveIfNew(ScalePacket(MINE, 0x23, 6765), 1_700_000_000_000L, byteArrayOf(1))
        val a = find().get()
        a.onPacket(packet(MINE, 6765), 1_700_000_004_000L)
        tap(a, "Use this scale")
        assertEquals(1, Db.get(context).latest().size)
        assertTrue(a.isFinishing)
    }

    @Test fun timeoutShowsTryAgain() {
        val a = find().get()
        pass(59); assertTrue("Looking for your scale…" in shown(a))
        pass(2)
        assertTrue(shown(a).containsAll(listOf(notFound, "Try again")))
        assertEquals(0, scanner.scanCallbacks.size)
        tap(a, "Try again")
        assertTrue("Looking for your scale…" in shown(a))
        assertTrue("Try again" !in shown(a))
        assertEquals(1, scanner.scanCallbacks.size)
    }

    @Test fun bluetoothOffShowsTryAgain() {
        shadowOf(adapter).setEnabled(false)
        val a = find().get()
        assertTrue(shown(a).containsAll(listOf(notFound, "Try again")))
    }

    private fun owner() {
        Db.get(context).addPerson("Alex", 6500, true)
        app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun home() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun opened(a: android.app.Activity) =
        generateSequence { shadowOf(a).nextStartedActivity }.count { it.component?.className == FindScaleActivity::class.java.name }

    @Test fun opensOnceWhenUnpaired() {
        owner()
        assertEquals(1, opened(home()))
        assertEquals(0, opened(home()))
    }

    @Test fun doesNotOpenWhenPaired() {
        owner(); ScalePrefs.set(context, MINE)
        assertEquals(0, opened(home()))
    }

    @Test fun doesNotOpenWhenNotListening() {
        owner(); shadowOf(adapter).setEnabled(false)
        assertEquals(0, opened(home()))
    }

    @Test fun opensAfterSetupIsSaved() {
        app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val a = home()
        assertEquals(0, opened(a))
        val d = ShadowDialog.getLatestDialog()
        val fields = views(d.window!!.decorView).filterIsInstance<EditText>()
        fields[0].setText("Alex"); fields[1].setText("66.3")
        d.findViewById<View>(android.R.id.button1).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, opened(a))
    }

    @Test fun waitsForTheNotificationQuestion() {
        Db.get(context).addPerson("Alex", 6500, true) // notifications not allowed yet, so Home asks
        assertEquals(0, opened(home()))
    }
}
