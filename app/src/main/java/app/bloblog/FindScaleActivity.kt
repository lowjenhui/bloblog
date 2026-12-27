package app.bloblog

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Pairs a scale: shows the newest locked packet heard while the screen is up (SPEC "Find your scale"). */
class FindScaleActivity : ComponentActivity() {
    private class Heard(val packet: ScalePacket, val raw: ByteArray, val atMs: Long)

    private var heard: Heard? = null
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopScan(); showNotFound() }
    private var scanning = false

    private lateinit var sticker: ImageView
    private lateinit var status: TextView
    private lateinit var button: TextView

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning) return // one still queued after the scan was stopped
            val raw = result.scanRecord?.getManufacturerSpecificData(ScalePacket.MANUFACTURER_ID) ?: return
            onPacket(raw, System.currentTimeMillis())
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w("Bloblog", "find scan failed: $errorCode")
            stopScan(); showNotFound()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
        }
        fun text(t: String, size: Float, attr: Int) = TextView(this).apply {
            text = t; textSize = size; setTextColor(token(attr)); gravity = Gravity.CENTER
        }
        fun add(v: View, top: Int, w: Int = -2, h: Int = -2) = col.addView(v, LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) })
        sticker = ImageView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        add(sticker, 0, dp(96), dp(96))
        add(text("Find your scale", 16f, R.attr.bl_text).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }, 16)
        add(text("Step on your scale now. Keep your phone nearby.", 14f, R.attr.bl_text), 8)
        status = text("", 14f, R.attr.bl_text).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        add(status, 24)
        button = text("", 14f, R.attr.bl_onSelect).apply { setPadding(dp(16), 0, dp(16), 0); fill(R.attr.bl_select, 20, inset = true) }
        add(button, 16, h = dp(48))
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; fill(R.attr.bl_background); addView(col) })
    }

    override fun onStart() {
        super.onStart()
        look()
    }

    override fun onStop() {
        stopScan()
        super.onStop()
    }

    /** Starts listening, or says nothing was found if the phone can't listen at all. */
    private fun look() {
        stopScan()
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return showNotFound()
        val scanner = bleScanner() ?: return showNotFound()
        heard = null
        sticker.setImageResource(R.drawable.blob_scale)
        status.text = "Looking for your scale…"
        button.visibility = View.GONE
        scanning = true
        handler.postDelayed(timeout, 60_000)
        scanner.startScan(listOf(scanFilter(null)), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun bleScanner() = getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner

    private fun stopScan() {
        handler.removeCallbacks(timeout)
        if (!scanning) return
        scanning = false
        // Null once Bluetooth is off, and the system has then dropped the scan anyway.
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) bleScanner()?.stopScan(callback)
    }

    private fun showNotFound() {
        heard = null
        sticker.setImageResource(R.drawable.blob_bluetooth)
        status.text = "No scale found. Make sure Bluetooth is on and step on the scale again."
        showButton("Try again") { look() }
    }

    internal fun onPacket(raw: ByteArray, atMs: Long) {
        val p = ScalePacket.parse(raw)?.takeIf { it.isFinal } ?: return
        handler.removeCallbacks(timeout)
        if (heard?.packet == p) return // a repeat: keep the time it was first heard
        heard = Heard(p, raw, atMs)
        sticker.setImageResource(R.drawable.blob_scale)
        status.text = "Found it — %.2f kg".format(Locale.ROOT, p.weightCentiKg / 100.0)
        showButton("Use this scale", ::use)
    }

    private fun showButton(label: String, onClick: () -> Unit) {
        button.text = label
        button.visibility = View.VISIBLE
        button.isEnabled = true
        button.setOnClickListener { onClick() }
    }

    private fun use() {
        val h = heard ?: return
        button.isEnabled = false
        stopScan()
        val app = applicationContext
        lifecycleScope.launch {
            // Closing the screen now must not lose the weigh-in.
            withContext(NonCancellable) {
                ScalePrefs.set(app, h.packet.scaleId)
                Scanner.restart(app)
                handleWeighIn(app, Db.get(app), h.packet, h.raw, h.atMs)
            }
            finish()
        }
    }
}
