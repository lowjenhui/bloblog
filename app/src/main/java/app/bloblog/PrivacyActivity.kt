package app.bloblog

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/** Health Connect shows this when it asks why Blob-log wants weight access. */
class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val body = TextView(this).apply {
            text = "Blob-log saves your weight from your scale to Health Connect. It doesn't read any Health Connect data, and nothing leaves your phone." +
                " If you record your sleep, Blob-log uses the microphone and keeps short clips on this phone. Nothing is recorded unless you start it."
            setPadding(pad, pad, pad, pad)
        }
        // Screens draw edge to edge: keep the text out from under the status bar.
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(body) })
    }
}
