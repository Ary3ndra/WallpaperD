package org.piarsenal.wallpaperd.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import org.piarsenal.wallpaperd.data.AppSettings
import org.piarsenal.wallpaperd.data.FitMode
import org.piarsenal.wallpaperd.data.WallOrientation
import org.piarsenal.wallpaperd.provider.ProvidedImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Screen-size maths and resampling for fit-to-screen (#5/#11) and compatibility checks (#6). */
object ImageFit {

    /** Full physical screen size in natural portrait orientation (width < height). */
    fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val (w, h) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
        return max(min(w, h), 1) to max(max(w, h), 1)
    }

    /** Image dimensions without decoding pixels; (0,0) when undecodable. */
    fun bounds(image: ProvidedImage): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { image.openStream().use { BitmapFactory.decodeStream(it, null, o) } }
        return max(o.outWidth, 0) to max(o.outHeight, 0)
    }

    /** null = OK, otherwise a human-readable rejection reason. */
    fun incompatibleReason(context: Context, image: ProvidedImage, settings: AppSettings): String? {
        val (w, h) = bounds(image)
        if (w == 0 || h == 0) return "not a decodable image"
        val (sw, sh) = screenSize(context)
        // Allow up to 2x upscaling; anything smaller looks mushy.
        if (max(w, h) * 2 < sh && min(w, h) * 2 < sw) return "too small (${w}x$h for ${sw}x$sh screen)"
        return when (settings.orientation) {
            WallOrientation.LANDSCAPE -> if (w >= h) null else "portrait image (${w}x$h), landscape wanted"
            WallOrientation.PORTRAIT -> if (h >= w) null else "landscape image (${w}x$h), portrait wanted"
            WallOrientation.ANY -> null
        }
    }

    /** Decode (memory-bounded) and resample to exactly the screen size. */
    fun render(context: Context, image: ProvidedImage, mode: FitMode): Bitmap {
        val (tw, th) = screenSize(context)
        val (srcW, srcH) = bounds(image)
        require(srcW > 0 && srcH > 0) { "Could not read image size" }

        // Power-of-two subsample while still >= target, so huge images don't OOM.
        val need = if (mode == FitMode.FILL) max(tw.toFloat() / srcW, th.toFloat() / srcH)
                   else min(tw.toFloat() / srcW, th.toFloat() / srcH)
        var sample = 1
        while (need * sample * 2 <= 1f) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val src = image.openStream().use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("Could not decode image")

        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val scale = if (mode == FitMode.FILL) max(tw.toFloat() / src.width, th.toFloat() / src.height)
                    else min(tw.toFloat() / src.width, th.toFloat() / src.height)
        val dw = (src.width * scale).roundToInt()
        val dh = (src.height * scale).roundToInt()
        val left = (tw - dw) / 2
        val top = (th - dh) / 2
        canvas.drawBitmap(src, null, Rect(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        return out
    }
}
