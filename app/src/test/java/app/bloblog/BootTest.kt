package app.bloblog

import android.Manifest
import android.app.Application
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BootTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun boot(permission: Boolean, bluetooth: Boolean): Int {
        if (permission) shadowOf(context as Application).grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(bluetooth)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        return if (jobs().getPendingJob(1) != null) 1 else 0 // the retry job; the keep job is always there
    }

    private fun jobs() = context.getSystemService(JobScheduler::class.java)

    @Before fun fresh() { Db.resetForTests(); context.deleteDatabase("bloblog.db") } // starting the scan reads it

    @Test fun keepJobScheduledOnceAndPersisted() {
        boot(permission = true, bluetooth = true)
        val job = jobs().getPendingJob(2)!!
        assertTrue(job.isPersisted)
        assertEquals(15 * 60_000L, job.intervalMillis)
        ScanKeepJob.ensure(context)
        assertSame(job, jobs().getPendingJob(2)) // scheduling again would reset its clock
    }

    @Test fun keepJobStartsScan() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        val job = Robolectric.buildService(ScanKeepJob::class.java).create().get()
        assertFalse(job.onStartJob(Shadow.newInstanceOf(JobParameters::class.java)))
        assertEquals(1, shadowOf(adapter.bluetoothLeScanner).activeScans.size)
    }

    @Test fun bootWithBluetoothOffSchedulesRetry() = assertEquals(1, boot(permission = true, bluetooth = false))

    @Test fun bootWithBluetoothOnSchedulesNothing() = assertEquals(0, boot(permission = true, bluetooth = true))

    @Test fun bootWithoutPermissionSchedulesNothing() = assertEquals(0, boot(permission = false, bluetooth = false))
}
