package org.piarsenal.wallpaperd.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.piarsenal.wallpaperd.wallpaper.Prefetcher
import org.piarsenal.wallpaperd.wallpaper.WallpaperEngine

/**
 * Periodic background change. Delegates to the shared engine, then — while still in the granted
 * wake window with network available — downloads the next wallpaper so the following change is
 * instant. No wakelock, no foreground service.
 */
class ChangeWallpaperWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val applied = WallpaperEngine(applicationContext).changeOnce()
        if (applied) {
            runCatching { Prefetcher.prefetchNext(applicationContext) }
            return Result.success()
        }
        // A tap is a one-off: report the failure once and let the user tap again.
        return if (inputData.getBoolean(KEY_ONE_SHOT, false)) Result.failure() else Result.retry()
    }

    companion object { const val KEY_ONE_SHOT = "one_shot" }
}
