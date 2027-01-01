package app.bloblog

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivacyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun cloudBackupIsOff() = assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

    @Test fun clipsStayOutOfPhoneTransfer() {
        val xml = context.resources.getXml(R.xml.data_extraction_rules)
        val rules = mutableListOf<String>()
        var inTransfer = false
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == XmlPullParser.START_TAG) {
                if (xml.name == "device-transfer") inTransfer = true
                else if (inTransfer) rules.add("${xml.name} ${xml.getAttributeValue(null, "domain")} ${xml.getAttributeValue(null, "path")}")
            } else if (xml.eventType == XmlPullParser.END_TAG && xml.name == "device-transfer") inTransfer = false
        }
        assertEquals(listOf("exclude file snores"), rules)
    }

    @Test fun privacyTextAvoidsStatusBar() {
        val a = Robolectric.buildActivity(PrivacyActivity::class.java).setup().get()
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertTrue(root is ScrollView && root.fitsSystemWindows)
        val text = (root as ScrollView).getChildAt(0) as TextView
        val pad = (16 * a.resources.displayMetrics.density).toInt()
        assertEquals(listOf(pad, pad, pad, pad), listOf(text.paddingLeft, text.paddingTop, text.paddingRight, text.paddingBottom))
    }

    @Test fun privacyTextCoversMicrophone() {
        val a = Robolectric.buildActivity(PrivacyActivity::class.java).setup().get()
        val text = (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ScrollView).getChildAt(0) as TextView
        assertEquals(
            "Blob-log saves your weight from your scale to Health Connect. It doesn't read any Health Connect data, and nothing leaves your phone." +
                " If you record your sleep, Blob-log uses the microphone and keeps short clips on this phone. Nothing is recorded unless you start it.",
            text.text.toString())
    }
}
