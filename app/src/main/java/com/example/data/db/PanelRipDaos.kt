package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {

  @Query("SELECT * FROM discovered_chapters ORDER BY lastModifiedMillis DESC")
  fun observeChapters(): Flow<List<DiscoveredChapterEntity>>

  @Query("SELECT * FROM discovered_chapters")
  suspend fun getAllChaptersOnce(): List<DiscoveredChapterEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertChapter(chapter: DiscoveredChapterEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertChapters(chapters: List<DiscoveredChapterEntity>)

  @Query("UPDATE discovered_chapters SET pageCount = :pageCount WHERE id = :id")
  suspend fun updatePageCount(id: String, pageCount: Int)

  @Query("DELETE FROM discovered_chapters WHERE id = :id OR uriString = :uriString")
  suspend fun deleteChapterByIdOrUri(id: String, uriString: String)

  @Query("DELETE FROM discovered_chapters WHERE id IN (:ids)")
  suspend fun deleteChaptersByIds(ids: List<String>)

  @Query("DELETE FROM discovered_chapters WHERE seriesName = :seriesName")
  suspend fun deleteChaptersBySeries(seriesName: String)

  @Query("UPDATE discovered_chapters SET seriesName = :newName, isSeriesNameCustom = 1 WHERE seriesName = :oldName")
  suspend fun renameSeriesChapters(oldName: String, newName: String)

  @Transaction
  suspend fun syncScannedChapters(scanned: List<DiscoveredChapterEntity>) {
    val existingById = getAllChaptersOnce().associateBy { it.id }
    val scannedIds = HashSet<String>(scanned.size)
    val merged =
      scanned.map { item ->
        scannedIds.add(item.id)
        val prev = existingById[item.id]
        val preservedPages =
          if (
            item.pageCount <= 0 &&
              prev != null &&
              prev.pageCount > 0 &&
              prev.sizeBytes == item.sizeBytes &&
              prev.lastModifiedMillis == item.lastModifiedMillis
          ) {
            prev.pageCount
          } else {
            item.pageCount
          }
        val resolvedSeriesName =
          if (prev != null && prev.isSeriesNameCustom && prev.seriesName.isNotBlank()) {
            prev.seriesName
          } else {
            item.seriesName
          }
        item.copy(
          seriesName = resolvedSeriesName,
          isSeriesNameCustom = prev?.isSeriesNameCustom == true,
          pageCount = preservedPages,
          discoveredAtMillis = prev?.discoveredAtMillis ?: item.discoveredAtMillis,
        )
      }

    if (merged.isNotEmpty()) {
      upsertChapters(merged)
    }

    val staleIds = existingById.keys.filter { it !in scannedIds }
    staleIds.chunked(400).forEach { chunk ->
      deleteChaptersByIds(chunk)
    }
  }
}

@Dao
interface SeriesMetadataDao {

  @Query("SELECT * FROM series_metadata")
  fun observeAllMetadata(): Flow<List<SeriesMetadataEntity>>

  @Query("SELECT * FROM series_metadata")
  suspend fun getAllMetadataOnce(): List<SeriesMetadataEntity>

  @Query("SELECT * FROM series_metadata WHERE seriesName = :seriesName LIMIT 1")
  suspend fun getMetadata(seriesName: String): SeriesMetadataEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertMetadata(entity: SeriesMetadataEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertMetadataList(entities: List<SeriesMetadataEntity>)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertIfAbsent(entity: SeriesMetadataEntity)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertAllIfAbsent(entities: List<SeriesMetadataEntity>)

  @Query("DELETE FROM series_metadata WHERE seriesName = :seriesName")
  suspend fun deleteMetadata(seriesName: String)

  @Transaction
  suspend fun renameMetadata(oldName: String, updatedEntity: SeriesMetadataEntity) {
    if (oldName != updatedEntity.seriesName) {
      deleteMetadata(oldName)
    }
    upsertMetadata(updatedEntity)
  }

  @Query("SELECT * FROM chapter_progress")
  fun observeAllProgress(): Flow<List<ChapterProgressEntity>>

  @Query("SELECT * FROM chapter_progress")
  suspend fun getAllProgressOnce(): List<ChapterProgressEntity>

  @Query("SELECT * FROM chapter_progress WHERE chapterId = :chapterId LIMIT 1")
  suspend fun getProgress(chapterId: String): ChapterProgressEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertProgress(entity: ChapterProgressEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertProgressList(entities: List<ChapterProgressEntity>)

  @Query("DELETE FROM chapter_progress WHERE chapterId IN (:chapterIds)")
  suspend fun deleteProgressForChapters(chapterIds: List<String>)
}

@Dao
interface BrowserDataDao {
  @Query("SELECT * FROM browser_bookmarks ORDER BY createdAtMillis DESC")
  fun observeBookmarks(): Flow<List<BrowserBookmarkEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertBookmark(bookmark: BrowserBookmarkEntity)

  @Query("DELETE FROM browser_bookmarks WHERE url = :url")
  suspend fun deleteBookmarkByUrl(url: String)

  @Query("SELECT * FROM browser_history ORDER BY visitedAtMillis DESC LIMIT 200")
  fun observeRecentHistory(): Flow<List<BrowserHistoryEntity>>

  @Query("SELECT * FROM browser_history ORDER BY visitedAtMillis DESC LIMIT 1")
  suspend fun getLatestHistoryOnce(): BrowserHistoryEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertHistory(entry: BrowserHistoryEntity)

  @Query("DELETE FROM browser_history WHERE id = :id")
  suspend fun deleteHistoryById(id: Long)

  @Query("DELETE FROM browser_history")
  suspend fun clearAllHistory()

  @Query("DELETE FROM browser_history WHERE id NOT IN (SELECT id FROM browser_history ORDER BY visitedAtMillis DESC LIMIT 250)")
  suspend fun trimOldHistory()
}
