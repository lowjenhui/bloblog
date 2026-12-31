package app.bloblog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelFileTest {
    @Test fun bundledModelIsTheCheckedOne() {
        val bytes = ApplicationProvider.getApplicationContext<Context>().assets.open("yamnet.tflite").use { it.readBytes() }
        assertEquals(4_126_810, bytes.size)
        assertEquals(
            "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        )
    }
}
