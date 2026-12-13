package org.piarsenal.wallpaperd

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigrationTest {

    /** Opens a version 2 database, as app version 1.0.0 created it. */
    @Test fun `updating the app keeps history and favourites`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath("wallpaperd.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE used_image (`key` TEXT NOT NULL, sourceId TEXT NOT NULL, filePath TEXT NOT NULL, consumed INTEGER NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(`key`))")
            db.execSQL("CREATE TABLE applied_wallpaper (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sourceName TEXT NOT NULL, label TEXT NOT NULL, filePath TEXT NOT NULL, favourite INTEGER NOT NULL, appliedAt INTEGER NOT NULL)")
            db.execSQL("INSERT INTO used_image VALUES ('a:1', 'a', '/old.jpg', 0, 1)")
            db.execSQL("INSERT INTO applied_wallpaper VALUES (1, 'Wallhaven', 'older', '/1.img', 1, 100), (2, 'NASA', 'newer', '/2.img', 0, 200)")
            db.version = 2
        }

        val db = AppDatabase.get(context)
        val history = runBlocking { db.appliedWallpaperDao().observeAll().first() }

        assertEquals(listOf("newer", "older"), history.map { it.label })
        assertEquals(listOf(false, true), history.map { it.favourite })
        assertEquals("old queue is refetched", 0, runBlocking { db.usedImageDao().totalCount("a") })
    }
}
