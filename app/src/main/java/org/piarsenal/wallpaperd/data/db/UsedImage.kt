package org.piarsenal.wallpaperd.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Index of remote wallpapers for paged providers (Wallhaven). A fetched page stores only the
 * remote URLs; each image is downloaded on demand when it's actually used, then deleted.
 */
@Entity(tableName = "used_image")
data class UsedImage(
    @PrimaryKey val key: String,   // sourceId + remote id, dedupes a fetched page
    val sourceId: String,
    val filePath: String,          // cached file on disk, "" if not downloaded / deleted
    val consumed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val url: String = ""   // remote image URL (v3+)
)
