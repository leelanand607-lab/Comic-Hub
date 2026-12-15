package com.example.data.db

import androidx.room.withTransaction
import com.example.data.AppDiagnostics
import com.example.data.StorageManager
import com.example.model.DownloadedChapter
import com.example.model.MetadataFetchStatus
import com.example.model.SeriesMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class LibraryRepository(
  private val database: PanelRipDatabase,
  private val storageManager: StorageManager,
) {
  private val libraryDao = database.libraryDao()
  private val metadataDao = database.seriesMetadataDao()

  val chaptersFlow: Flow<List<DownloadedChapter>> =
    libraryDao.observeChapters().map { rows -> rows.map { it.toModel() } }

  suspend fun getCachedChapters(): List<DownloadedChapter> =
    withContext(Dispatchers.IO) {
      libraryDao.getAllChaptersOnce().map { it.toModel() }
    }

  suspend fun syncScannedChapters(scanned: List<DownloadedChapter>): List<DownloadedChapter> =
    withContext(Dispatchers.IO) {
      val entities = scanned.map { it.toEntity() }
      libraryDao.syncScannedChapters(entities)

      // Guarantee every discovered series has a persisted Room record so it always renders
      // in the Showcase regardless of whether online metadata fetching succeeds or is offline.
      val distinctSeries =
        scanned.map { it.seriesName }.distinct().map { series ->
          SeriesMetadata(
            seriesName = series,
            fetchStatus = MetadataFetchStatus.LOCAL_ONLY,
          ).toEntity()
        }
      if (distinctSeries.isNotEmpty()) {
        metadataDao.insertAllIfAbsent(distinctSeries)
      }

      AppDiagnostics.record(
        "ROOM",
        "Synced ${scanned.size} CBZ file(s) across ${distinctSeries.size} series into Room DB",
      )
      libraryDao.getAllChaptersOnce().map { it.toModel() }
    }

  suspend fun renameSeries(oldName: String, updatedMeta: SeriesMetadata): SeriesMetadata =
    withContext(Dispatchers.IO) {
      val cleanOld = oldName.trim()
      val cleanNew = updatedMeta.seriesName.trim().ifBlank { cleanOld }
      val resolvedMain =
        updatedMeta.mainGenre.ifBlank { updatedMeta.genres.firstOrNull() ?: "" }
      val finalMeta =
        updatedMeta.copy(
          seriesName = cleanNew,
          mainGenre = resolvedMain,
          lastUpdatedMillis = System.currentTimeMillis(),
        )
      database.withTransaction {
        if (cleanNew != cleanOld) {
          libraryDao.renameSeriesChapters(cleanOld, cleanNew)
          metadataDao.renameMetadata(cleanOld, finalMeta.toEntity())
        } else {
          metadataDao.upsertMetadata(finalMeta.toEntity())
        }
      }
      AppDiagnostics.record("ROOM", "Renamed/updated series '$cleanOld' -> '$cleanNew'")
      finalMeta
    }

  suspend fun upsertSavedChapter(chapter: DownloadedChapter) =
    withContext(Dispatchers.IO) {
      libraryDao.upsertChapter(chapter.toEntity())
      metadataDao.insertIfAbsent(
        SeriesMetadata(
          seriesName = chapter.seriesName,
          fetchStatus = MetadataFetchStatus.LOCAL_ONLY,
        ).toEntity()
      )
    }

  suspend fun updateChapterPageCount(chapterId: String, pageCount: Int) =
    withContext(Dispatchers.IO) {
      if (pageCount > 0) {
        libraryDao.updatePageCount(chapterId, pageCount)
      }
    }

  suspend fun deleteChapter(chapter: DownloadedChapter): Boolean =
    withContext(Dispatchers.IO) {
      val ok = storageManager.deleteChapter(chapter.uriString)
      if (ok) {
        libraryDao.deleteChapterByIdOrUri(chapter.id, chapter.uriString)
      }
      ok
    }

  suspend fun deleteSeries(
    seriesName: String,
    chapters: List<DownloadedChapter>,
  ): Pair<Int, Int> =
    withContext(Dispatchers.IO) {
      var deletedCount = 0
      var failedCount = 0
      chapters.forEach { chapter ->
        if (storageManager.deleteChapter(chapter.uriString)) {
          deletedCount++
        } else {
          failedCount++
        }
      }
      storageManager.deleteEmptyLocalSeriesFolder(seriesName)
      libraryDao.deleteChaptersBySeries(seriesName)
      chapters.forEach { chapter ->
        libraryDao.deleteChapterByIdOrUri(chapter.id, chapter.uriString)
      }
      AppDiagnostics.record(
        "ROOM",
        "Deleted series '$seriesName': $deletedCount file(s) deleted, $failedCount failed/external",
      )
      deletedCount to failedCount
    }
}
