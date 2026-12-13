package org.piarsenal.wallpaperd.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [UsedImage::class, AppliedWallpaper::class],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun usedImageDao(): UsedImageDao
    abstract fun appliedWallpaperDao(): AppliedWallpaperDao

    companion object {
        /** v2 -> v3: remote URL column for lazy Wallhaven downloads. Keeps history intact. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE used_image ADD COLUMN url TEXT NOT NULL DEFAULT ''")
                // Old rows were eagerly-downloaded files; drop them so pages refetch cleanly.
                db.execSQL("DELETE FROM used_image")
            }
        }

        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, AppDatabase::class.java, "wallpaperd.db"
            )
                .addMigrations(MIGRATION_2_3)
                // v1 -> v2 had no migration; only that path may still be destructive.
                .fallbackToDestructiveMigrationFrom(1)
                .build().also { instance = it }
        }
    }
}
