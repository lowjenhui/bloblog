package app.bloblog

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

private const val ADDED = "snore_tile_added"

/** `Record snoring` in Quick Settings: lit while recording. Only [SnoreActivity] starts the microphone. */
class SnoreTile : TileService() {
    override fun onStartListening() {
        listening = this
        show()
    }

    override fun onStopListening() = forget()

    override fun onDestroy() {
        forget()
        super.onDestroy()
    }

    override fun onTileAdded() = setAdded(this, true)
    override fun onTileRemoved() = setAdded(this, false)

    override fun onClick() {
        if (SnoreService.runningNap != null) return SnoreService.stop(this) // stopping needs no unlock
        if (isLocked) unlockAndRun(::open) else open()
    }

    private fun forget() {
        if (listening === this) listening = null
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // the only form before Android 14
    private fun open() {
        if (Build.VERSION.SDK_INT >= 34) collapse(this, SnoreActivity.startPendingIntent(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(SnoreActivity.startIntent(this))
    }

    private fun show() {
        val tile = qsTile ?: return
        val recording = SnoreService.runningNap != null
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (recording) "Listening" else null
        tile.updateTile()
    }

    companion object {
        /** The tile Quick Settings is showing now; [requestListeningState] doesn't reach one that already listens. */
        private var listening: SnoreTile? = null

        /** Call on the main thread when a recording starts or ends. */
        fun refresh(c: Context) {
            listening?.show()
            // the button must never get in the way of the recording
            runCatching { requestListeningState(c, ComponentName(c, SnoreTile::class.java)) }
        }

        private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        fun added(c: Context) = prefs(c).getBoolean(ADDED, false)
        fun setAdded(c: Context, added: Boolean) = prefs(c).edit().putBoolean(ADDED, added).apply()

        internal var collapse: (TileService, PendingIntent) -> Unit = { tile, open ->
            if (Build.VERSION.SDK_INT >= 34) tile.startActivityAndCollapse(open)
        }

        /** Android's own prompt to add the button; [done] gets one of its result codes. */
        internal var requestAdd: (Activity, (Int) -> Unit) -> Unit = { a, done ->
            if (Build.VERSION.SDK_INT >= 33) a.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(a, SnoreTile::class.java), "Record snoring",
                Icon.createWithResource(a, R.drawable.ic_tile_snore), a.mainExecutor,
            ) { done(it) }
        }
    }
}
