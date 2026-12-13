package org.piarsenal.wallpaperd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.piarsenal.wallpaperd.data.AppSettings
import org.piarsenal.wallpaperd.data.PrefetchedImage
import org.piarsenal.wallpaperd.data.SettingsRepository
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.data.SourceType
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.piarsenal.wallpaperd.data.db.UsedImage
import org.piarsenal.wallpaperd.ui.WallpaperViewModel
import org.piarsenal.wallpaperd.work.ChangeWallpaperWorker
import org.piarsenal.wallpaperd.work.Scheduler
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceChangeAndWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
    }

    /** Let main-thread coroutines and background work run until [done], or give up. */
    private fun waitFor(done: suspend () -> Boolean): Boolean = runBlocking {
        withTimeoutOrNull(5_000) {
            while (!done()) { shadowOf(context.mainLooper).idle(); delay(20) }
            true
        } ?: false
    }

    // One test: the database and settings are process-wide singletons.
    @Test fun `editing or removing a source drops its queued and prefetched images`() {
        val repo = SettingsRepository(context)
        val dao = AppDatabase.get(context).usedImageDao()
        val vm = WallpaperViewModel(context as App)
        val src = SourceConfig(id = "a", type = SourceType.WALLHAVEN, name = "a", whQuery = "cats")
        val file = File(context.filesDir, "prefetched.img")

        fun queueImages(source: SourceConfig) = runBlocking {
            file.writeText("image")
            dao.clear()
            dao.insertAll(listOf("a", "b").map { UsedImage("$it:1", it, "", url = "https://example.com/$it") })
            repo.update {
                AppSettings(
                    sources = listOf(source, source.copy(id = "b")),
                    prefetched = PrefetchedImage("a", "a:0", "", "a", file.path)
                )
            }
        }
        suspend fun dropped() =
            dao.totalCount("a") == 0 && repo.current().prefetched == null && !file.exists()

        queueImages(src)
        vm.upsertSource(src.copy(name = "renamed", enabled = false))
        assertTrue(waitFor { repo.current().sources.first().name == "renamed" })
        runBlocking { delay(300) }; shadowOf(context.mainLooper).idle()
        assertFalse("renaming or toggling must keep the images", runBlocking { dropped() })
        assertNotNull(runBlocking { repo.current().prefetched })

        queueImages(src)
        vm.upsertSource(src.copy(whQuery = "dogs"))
        assertTrue("edited search still serves old images", waitFor { dropped() })
        assertEquals("other sources keep theirs", 1, runBlocking { dao.totalCount("b") })

        queueImages(src)
        vm.removeSource("a")
        assertTrue("removed source left images behind", waitFor { dropped() })

        runBlocking { repo.update { AppSettings() } }
    }

    @Test fun `failed tap gives up but failed scheduled change retries`() = runBlocking {
        // No sources are set up, so every change fails.
        val tap = TestListenableWorkerBuilder<ChangeWallpaperWorker>(context)
            .setInputData(workDataOf("one_shot" to true)).build()
        assertEquals(Result.failure(), tap.doWork())
        assertEquals(Result.retry(), TestListenableWorkerBuilder<ChangeWallpaperWorker>(context).build().doWork())
    }

    @Test fun `tile job is finished after one failure`() {
        Scheduler.runOnce(context)
        assertTrue("tile job is still queued for a retry", waitFor {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork("wallpaper_now").get().single().state.isFinished
        })
    }
}
