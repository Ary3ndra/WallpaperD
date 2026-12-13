package org.piarsenal.wallpaperd.wallpaper

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.piarsenal.wallpaperd.data.FitMode
import org.piarsenal.wallpaperd.data.SettingsRepository
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.piarsenal.wallpaperd.data.db.AppliedWallpaper
import org.piarsenal.wallpaperd.log.Logger
import org.piarsenal.wallpaperd.provider.ProvidedImage
import org.piarsenal.wallpaperd.work.Notifications
import java.io.File
import java.io.FileInputStream

/**
 * Process-scoped owner of manual wallpaper changes. Running on an application-lifetime scope
 * (not a ViewModel/Activity scope) means a change keeps going if the user leaves the screen or
 * backgrounds the app. It still stops if the OS kills the process — see the in-app Help.
 */
object WallpaperController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isChanging = MutableStateFlow(false)
    val isChanging: StateFlow<Boolean> = _isChanging

    fun changeNow(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (!_isChanging.compareAndSet(expect = false, update = true)) return@launch
            try {
                val ok = WallpaperEngine(app).changeOnce()
                if (ok) Prefetcher.prefetchNext(app)   // get the next one ready
            } finally {
                _isChanging.value = false
            }
        }
    }

    /** A source was edited or removed: stop serving images fetched with its old settings. */
    fun forgetSource(context: Context, sourceId: String) {
        val app = context.applicationContext
        scope.launch { Prefetcher.forgetSource(app, sourceId) }
    }

    fun reapply(context: Context, item: AppliedWallpaper) {
        val app = context.applicationContext
        scope.launch {
            if (!_isChanging.compareAndSet(expect = false, update = true)) return@launch
            try {
                val repo = SettingsRepository(app)
                val s = repo.current()
                val file = File(item.filePath)
                if (!file.exists()) return@launch
                if (s.notifyOnChange) Notifications.changing(app)
                val image = ProvidedImage(
                    key = "history:${item.id}",
                    label = item.label,
                    openStream = { FileInputStream(file) }
                )
                runCatching { WallpaperSetter(app).apply(image, s) }
                repo.update { it.copy(lastAppliedKey = "history:${item.id}") }
                AppDatabase.get(app).appliedWallpaperDao().touch(item.id, System.currentTimeMillis())
                if (s.notifyOnChange) Notifications.changed(app, item.label)
            } finally {
                _isChanging.value = false
            }
        }
    }

    /**
     * Realign the wallpaper that's currently applied (newest history entry) to this screen's exact
     * resolution: FILL = scale + center-crop, FIT = whole image with bars. No re-download needed.
     */
    fun realignCurrent(context: Context, mode: FitMode) {
        val app = context.applicationContext
        scope.launch {
            if (!_isChanging.compareAndSet(expect = false, update = true)) return@launch
            try {
                val s = SettingsRepository(app).current()
                val current = AppDatabase.get(app).appliedWallpaperDao().observeAll().first().firstOrNull()
                val file = current?.let { File(it.filePath) }
                if (current == null || file == null || !file.exists()) {
                    Logger.w(app, "Resize", "no current wallpaper in history to realign")
                    if (s.notifyOnChange) Notifications.changeFailed(app, "Nothing to realign yet: change the wallpaper once first.")
                    return@launch
                }
                if (s.notifyOnChange) Notifications.changing(app)
                val image = ProvidedImage(
                    key = "history:${current.id}",
                    label = current.label,
                    openStream = { FileInputStream(file) }
                )
                try {
                    WallpaperSetter(app).apply(image, s, fit = mode)
                    Logger.i(app, "Resize", "realigned ${current.label} ($mode)")
                    if (s.notifyOnChange) Notifications.changed(app, "Realigned to screen (${mode.name.lowercase()})")
                } catch (t: Throwable) {
                    Logger.e(app, "Resize", "realign failed", t)
                    if (s.notifyOnChange) Notifications.changeFailed(app, "Realign failed: ${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                _isChanging.value = false
            }
        }
    }
}
