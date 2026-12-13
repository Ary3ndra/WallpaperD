package org.piarsenal.wallpaperd.wallpaper

import android.app.WallpaperManager
import android.content.Context
import org.piarsenal.wallpaperd.data.AppSettings
import org.piarsenal.wallpaperd.data.FitMode
import org.piarsenal.wallpaperd.provider.ProvidedImage

/**
 * Applies a ProvidedImage. Default path is WallpaperManager.setStream (framework decodes, fast).
 * When a fit is requested — "Auto-fit" setting, or the manual Resize/realign action — the image
 * is resampled to the exact screen resolution first (supersized or shrunk as needed).
 */
class WallpaperSetter(private val context: Context) {

    private val wm = WallpaperManager.getInstance(context)

    fun apply(image: ProvidedImage, settings: AppSettings, fit: FitMode? = null) {
        val which = targets(settings)
        val mode = fit ?: if (settings.autoFit) FitMode.FILL else null
        if (mode == null) {
            image.openStream().use { wm.setStream(it, null, true, which) }
            return
        }
        val bmp = ImageFit.render(context, image, mode)
        try {
            wm.setBitmap(bmp, null, true, which)
        } finally {
            bmp.recycle()
        }
    }

    private fun targets(settings: AppSettings): Int {
        val home = if (settings.applyToHomeScreen) WallpaperManager.FLAG_SYSTEM else 0
        val lock = if (settings.applyToLockScreen) WallpaperManager.FLAG_LOCK else 0
        val which = home or lock
        return if (which == 0) WallpaperManager.FLAG_SYSTEM else which   // never set nothing
    }
}
