package org.piarsenal.wallpaperd.wallpaper

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.piarsenal.wallpaperd.data.CacheManager
import org.piarsenal.wallpaperd.data.HistoryManager
import org.piarsenal.wallpaperd.data.SettingsRepository
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.piarsenal.wallpaperd.log.Logger
import org.piarsenal.wallpaperd.provider.ProvidedImage
import org.piarsenal.wallpaperd.provider.ProviderEnv
import org.piarsenal.wallpaperd.provider.ProviderFactory
import org.piarsenal.wallpaperd.work.Notifications

/**
 * The one wallpaper-change pipeline, shared by the periodic worker, "Change now" and the
 * Quick Settings tile. Prefers a prefetched image (instant), else fetches fresh. Logs every
 * attempt so failures are explainable, and surfaces the reason in the failure notification.
 */
class WallpaperEngine(private val context: Context) {

    private sealed interface Outcome {
        data object Applied : Outcome
        data class Rejected(val reason: String) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    /** @return true if a wallpaper was applied. */
    suspend fun changeOnce(): Boolean = withContext(Dispatchers.IO) {
        val repo = SettingsRepository(context)
        val settings = repo.current()
        val sources = settings.sources.filter { it.enabled }
        if (sources.isEmpty()) {
            Logger.w(context, "Engine", "no enabled sources")
            return@withContext false
        }

        val notify = settings.notifyOnChange
        if (notify) Notifications.changing(context)

        Prefetcher.consume(context)?.let { ready ->
            if (applyAndFinish(ready.image, ready.sourceName, notify) == Outcome.Applied) {
                Logger.i(context, "Engine", "applied prefetched from ${ready.sourceName}")
                return@withContext true
            }
        }

        val dao = AppDatabase.get(context).usedImageDao()
        val lastKey = if (settings.avoidRepeats) settings.lastAppliedKey else ""
        var lastReason = "No source returned an image."

        for (cfg in sources.shuffled()) {
            val name = cfg.name.ifBlank { cfg.type.name }
            // Rejected (wrong shape/too small) images get a few more draws from the same source.
            for (attempt in 1..ATTEMPTS_PER_SOURCE) {
                val image = try {
                    ProviderFactory.create(ProviderEnv(context, dao, lastKey), cfg).next()
                } catch (t: Throwable) {
                    lastReason = "$name error: ${t.message ?: t.javaClass.simpleName}"
                    Logger.e(context, "Engine", "source '$name' threw", t)
                    null
                }
                if (image == null) {
                    Logger.w(context, "Engine", "source '$name' returned no image")
                    break
                }
                when (val o = applyAndFinish(image, name, notify)) {
                    Outcome.Applied -> {
                        Logger.i(context, "Engine", "applied from '$name'")
                        return@withContext true
                    }
                    is Outcome.Rejected -> lastReason = "$name: ${o.reason}"
                    is Outcome.Failed -> { lastReason = "$name: ${o.reason}"; break }
                }
            }
        }

        Logger.e(context, "Engine", "change failed: $lastReason")
        if (notify) Notifications.changeFailed(context, lastReason)
        false
    }

    private suspend fun applyAndFinish(image: ProvidedImage, sourceName: String, notify: Boolean): Outcome {
        val repo = SettingsRepository(context)
        val settings = repo.current()

        if (settings.rejectIncompatible) {
            ImageFit.incompatibleReason(context, image, settings)?.let { reason ->
                Logger.w(context, "Engine", "rejected ${image.label} from $sourceName: $reason")
                runCatching { image.onConsumed() }   // discard so paged sources don't serve it again
                return Outcome.Rejected(reason)
            }
        }

        return try {
            WallpaperSetter(context).apply(image, settings)
            HistoryManager.record(context, sourceName, image.label, image.openStream)
            image.onConsumed()
            repo.update { it.copy(lastAppliedKey = image.key) }
            CacheManager.enforceLimit(context)
            if (notify) Notifications.changed(context, image.label)
            Outcome.Applied
        } catch (t: Throwable) {
            Logger.e(context, "Engine", "apply failed for $sourceName", t)
            Outcome.Failed("could not apply image (${t.message ?: t.javaClass.simpleName})")
        }
    }

    private companion object { const val ATTEMPTS_PER_SOURCE = 3 }
}
