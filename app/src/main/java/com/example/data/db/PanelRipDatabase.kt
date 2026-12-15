package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities = [
    DiscoveredChapterEntity::class,
    SeriesMetadataEntity::class,
    ChapterProgressEntity::class,
    BrowserBookmarkEntity::class,
    BrowserHistoryEntity::class,
  ],
  version = 3,
  exportSchema = false,
)
abstract class PanelRipDatabase : RoomDatabase() {
  abstract fun libraryDao(): LibraryDao
  abstract fun seriesMetadataDao(): SeriesMetadataDao
  abstract fun browserDataDao(): BrowserDataDao

  companion object {
    @Volatile private var instance: PanelRipDatabase? = null

    private val MIGRATION_1_2 =
      object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE discovered_chapters ADD COLUMN isSeriesNameCustom INTEGER NOT NULL DEFAULT 0"
          )
        }
      }

    private val MIGRATION_2_3 =
      object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE series_metadata ADD COLUMN userReview TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL(
            "ALTER TABLE series_metadata ADD COLUMN userRating INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS browser_bookmarks (url TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAtMillis INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS browser_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, visitedAtMillis INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_browser_history_visitedAtMillis ON browser_history(visitedAtMillis)"
          )
        }
      }

    fun getInstance(context: Context): PanelRipDatabase {
      return instance ?: synchronized(this) {
        instance ?: Room.databaseBuilder(
          context.applicationContext,
          PanelRipDatabase::class.java,
          "panelrip_library.db",
        ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
      }
    }
  }
}
