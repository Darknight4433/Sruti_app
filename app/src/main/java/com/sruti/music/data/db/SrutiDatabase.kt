package com.sruti.music.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FavoriteEntity::class,
        HistoryEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        QueueSnapshotEntity::class,
        DownloadEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class SrutiDatabase : RoomDatabase() {

    abstract fun musicDao(): MusicDao

    companion object {
        @Volatile
        private var INSTANCE: SrutiDatabase? = null

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN spotifyId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE playlists ADD COLUMN spotifyUrl TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE playlists ADD COLUMN lastSyncedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getDatabase(context: Context): SrutiDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    SrutiDatabase::class.java,
                    "sruti_music.db"
                )
                    .addMigrations(MIGRATION_5_6)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
