package app.bloblog

import android.Manifest
import android.app.Application
import android.app.job.JobScheduler
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BootTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun boot(permission: Boolean, bluetooth: Boolean): Int {
        if (permission) shadowOf(context as Application).grantPermissions(Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(bluetooth)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        return context.getSystemService(JobScheduler::class.java).allPendingJobs.size
    }

    @Test fun bootWithBluetoothOffSchedulesRetry() = assertEquals(1, boot(permission = true, bluetooth = false))

    @Test fun bootWithBluetoothOnSchedulesNothing() = assertEquals(0, boot(permission = true, bluetooth = true))

    @Test fun bootWithoutPermissionSchedulesNothing() = assertEquals(0, boot(permission = false, bluetooth = false))
}
