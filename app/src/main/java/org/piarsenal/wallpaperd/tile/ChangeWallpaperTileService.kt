package org.piarsenal.wallpaperd.tile

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.piarsenal.wallpaperd.R
import org.piarsenal.wallpaperd.work.Scheduler

/**
 * Quick Settings tile (#18): "Next wallpaper" in the notification shade, next to Wi-Fi/Bluetooth.
 * Tapping enqueues a one-shot WorkManager job, so the change completes even if the shade closes
 * and the app process is never opened. Costs nothing when idle: the tile service only binds while
 * the shade is visible.
 */
class ChangeWallpaperTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.tile_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = getString(R.string.tile_subtitle)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // The engine posts the silent "Changing wallpaper..." notification as feedback.
        Scheduler.runOnce(applicationContext)
    }
}
