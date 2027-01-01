package app.bloblog

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.test.core.app.ApplicationProvider
import org.junit.After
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
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnoreTileTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<Intent>()
    private var lockedWhenOpened: Boolean? = null
    private val realCollapse = SnoreTile.collapse
    private val realMic = SnoreService.newMic
    private val sdk = android.os.Build.VERSION.SDK_INT

    @Before fun fresh() {
        Db.resetForTests(); app.deleteDatabase("bloblog.db")
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        SnoreService.runningNap = null
        SnoreService.problem = null
        SnoreTile.collapse = { tile, open ->
            lockedWhenOpened = tile.isLocked
            opened.add(shadowOf(open).savedIntent)
        }
    }

    @After fun restore() {
        ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", sdk)
        SnoreTile.collapse = realCollapse
        SnoreService.newMic = realMic
        SnoreService.runningNap = null
        SnoreService.problem = null
    }

    private fun tile(): SnoreTile = Robolectric.buildService(SnoreTile::class.java).create().get().also { it.onStartListening() }

    private fun assertStarts(intent: Intent) {
        assertEquals(SnoreActivity::class.java.name, intent.component!!.className)
        assertTrue(intent.getBooleanExtra(SnoreActivity.EXTRA_START, false))
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(flags, intent.flags and flags)
    }

    @Test fun tileStartsThroughTheScreen() {
        tile().onClick()
        assertStarts(opened.single())
        assertNull(shadowOf(app).nextStartedService) // the screen starts the microphone, not the button
    }

    @Test fun beforeAndroid14TheButtonOpensWithAnIntent() {
        ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 33)
        tile().onClick()
        assertStarts(shadowOf(app).nextStartedActivity)
        assertTrue(opened.isEmpty())
    }

    @Test fun startDoesNotShareTheRecordingNotificationsPendingIntent() {
        val notification = Intent(app, SnoreActivity::class.java)
        assertFalse(SnoreActivity.startIntent(app).filterEquals(notification))
    }

    @Test fun tileLitWhileRecording() {
        val hold = CountDownLatch(1)
        SnoreService.newMic = { hold.await(20, TimeUnit.SECONDS); throw IllegalStateException("no microphone here") }
        val tile = tile()
        assertEquals(Tile.STATE_INACTIVE, tile.qsTile.state)
        assertNull(tile.qsTile.subtitle)
        val service = Robolectric.buildService(SnoreService::class.java).create()
        service.get().onStartCommand(Intent(app, SnoreService::class.java).putExtra(SnoreService.EXTRA_WHO, 1L), 0, 1)
        assertEquals(Tile.STATE_ACTIVE, tile.qsTile.state)
        assertEquals("Listening", tile.qsTile.subtitle.toString())
        hold.countDown()
        SnoreService.worker!!.join(20_000)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Tile.STATE_INACTIVE, tile.qsTile.state)
        assertNull(tile.qsTile.subtitle)
    }

    @Test fun tileShowsARecordingAlreadyRunning() {
        SnoreService.runningNap = 1
        assertEquals(Tile.STATE_ACTIVE, tile().qsTile.state)
    }

    @Test fun tileStopsWithoutUnlocking() {
        SnoreService.runningNap = 1
        val tile = tile()
        shadowOf(tile).setLocked(true)
        tile.onClick()
        assertTrue(tile.isLocked)
        assertTrue(opened.isEmpty())
        assertEquals(SnoreService.ACTION_STOP, shadowOf(app).nextStartedService.action)
    }

    @Test fun lockedPhoneUnlocksFirst() {
        val tile = tile()
        shadowOf(tile).setLocked(true)
        tile.onClick()
        assertStarts(opened.single())
        assertEquals(false, lockedWhenOpened)
    }

    @Test fun addingAndRemovingTheButtonIsRemembered() {
        val tile = tile()
        tile.onTileAdded()
        assertTrue(SnoreTile.added(app))
        tile.onTileRemoved()
        assertFalse(SnoreTile.added(app))
    }

    @Test fun manifestDeclaresTheButton() {
        val info = app.packageManager.getServiceInfo(ComponentName(app, SnoreTile::class.java), 0)
        assertTrue(info.exported)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", info.permission)
        assertEquals("Record snoring", info.loadLabel(app.packageManager).toString())
        assertEquals(R.drawable.ic_tile_snore, info.icon)
        val found = app.packageManager.queryIntentServices(Intent(TileService.ACTION_QS_TILE).setPackage(app.packageName), 0)
        assertEquals(SnoreTile::class.java.name, found.single().serviceInfo.name)
    }
}
