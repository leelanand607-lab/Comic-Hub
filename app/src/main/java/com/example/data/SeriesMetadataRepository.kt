package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.data.db.PanelRipDatabase
import com.example.data.db.toEntity
import com.example.model.ChapterProgress
import com.example.model.MetadataFetchStatus
import com.example.model.ReadingStatus
import com.example.model.SeriesMetadata
import com.example.scraper.MangaUtils
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

class SeriesMetadataRepository(
  private val context: Context,
  private val storageManager: StorageManager,
  private val database: PanelRipDatabase = PanelRipDatabase.getInstance(context),
) {

  private val metadataDao = database.seriesMetadataDao()
  private val legacyMetaFile = File(context.filesDir, "series_metadata.json")
  private val legacyProgressFile = File(context.filesDir, "reading_progress.json")
  private val coversDir = File(context.filesDir, "series_covers").apply { mkdirs() }
  private val ioMutex = Mutex()
  @Volatile private var legacyMigrated = false

  val metadataFlow: Flow<Map<String, SeriesMetadata>> =
    metadataDao.observeAllMetadata().map { rows ->
      rows.associate { it.seriesName to it.toModel() }
    }

  val progressFlow: Flow<Map<String, ChapterProgress>> =
    metadataDao.observeAllProgress().map { rows ->
      rows.associate { it.chapterId to it.toModel() }
    }

  suspend fun ensureMigratedFromLegacyJson() {
    if (legacyMigrated) return
    withContext(Dispatchers.IO) {
      ioMutex.withLock {
        if (legacyMigrated) return@withLock
        try {
          if (legacyMetaFile.exists() && metadataDao.getAllMetadataOnce().isEmpty()) {
            val migrated = readLegacyMetadataMap()
            if (migrated.isNotEmpty()) {
              metadataDao.upsertMetadataList(migrated.values.map { it.toEntity() })
              AppDiagnostics.record("ROOM", "Migrated ${migrated.size} metadata record(s) into Room DB")
            }
          }
          if (legacyProgressFile.exists() && metadataDao.getAllProgressOnce().isEmpty()) {
            val migratedProgress = readLegacyProgressMap()
            if (migratedProgress.isNotEmpty()) {
              metadataDao.upsertProgressList(migratedProgress.values.map { it.toEntity() })
              AppDiagnostics.record("ROOM", "Migrated ${migratedProgress.size} chapter progress record(s) into Room DB")
            }
          }
        } catch (t: Throwable) {
          AppDiagnostics.record("WARNING", "Legacy JSON -> Room migration warning", t)
        } finally {
          legacyMigrated = true
        }
      }
    }
  }

  suspend fun loadAllMetadata(): Map<String, SeriesMetadata> =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        metadataDao.getAllMetadataOnce().associate { it.seriesName to it.toModel() }
      }
    }

  suspend fun saveSeriesMetadata(meta: SeriesMetadata, overwriteNonEmpty: Boolean = true): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val existing = metadataDao.getMetadata(meta.seriesName)?.toModel()
        val merged =
          if (existing == null) {
            val resolvedMain = meta.mainGenre.ifBlank { meta.genres.firstOrNull() ?: "" }
            meta.copy(
              mainGenre = resolvedMain,
              lastUpdatedMillis = System.currentTimeMillis(),
            )
          } else if (overwriteNonEmpty) {
            val mergedGenres = meta.genres.takeIf { it.isNotEmpty() } ?: existing.genres
            val resolvedMain =
              meta.mainGenre.ifBlank { existing.mainGenre }.ifBlank { mergedGenres.firstOrNull() ?: "" }
            val resolvedFetchStatus =
              if (meta.fetchStatus == MetadataFetchStatus.FETCHED || existing.fetchStatus == MetadataFetchStatus.FETCHED) {
                MetadataFetchStatus.FETCHED
              } else {
                meta.fetchStatus
              }
            val existingSource = existing.sourceUrl.trim()
            val incomingSource = meta.sourceUrl.trim()
            val resolvedSourceUrl =
              when {
                incomingSource.isBlank() -> existingSource
                existingSource.isBlank() -> incomingSource
                // Keep a real scraping site URL intact when enriching metadata from AniList/MAL/MU/MangaDex
                meta.metadataSource in setOf("AniList", "MyAnimeList", "MangaUpdates", "MangaUpdates (via MangaGo)", "Anime-Planet") &&
                  !MangaUtils.isSameOrSubdomainHost(existingSource, "anilist.co") &&
                  !MangaUtils.isSameOrSubdomainHost(existingSource, "myanimelist.net") &&
                  !MangaUtils.isSameOrSubdomainHost(existingSource, "mangaupdates.com") &&
                  !MangaUtils.isSameOrSubdomainHost(existingSource, "anime-planet.com") -> existingSource
                // Prefer overview URL over an individual chapter URL
                MangaUtils.isLikelySeriesOverviewUrl(existingSource) && !MangaUtils.isLikelySeriesOverviewUrl(incomingSource) -> existingSource
                else -> incomingSource
              }
            existing.copy(
              coverPath = meta.coverPath?.takeIf { it.isNotBlank() } ?: existing.coverPath,
              coverUrl = meta.coverUrl?.takeIf { it.isNotBlank() } ?: existing.coverUrl,
              author = meta.author.takeIf { it.isNotBlank() } ?: existing.author,
              status = meta.status.takeIf { it.isNotBlank() } ?: existing.status,
              totalChapters = meta.totalChapters.takeIf { it.isNotBlank() } ?: existing.totalChapters,
              releaseDate = meta.releaseDate.takeIf { it.isNotBlank() } ?: existing.releaseDate,
              mainGenre = resolvedMain,
              genres = mergedGenres,
              synopsis = meta.synopsis.takeIf { it.isNotBlank() } ?: existing.synopsis,
              sourceUrl = resolvedSourceUrl,
              metadataSource = meta.metadataSource.takeIf { it.isNotBlank() } ?: existing.metadataSource,
              fetchStatus = resolvedFetchStatus,
              lastUpdatedMillis = System.currentTimeMillis(),
              userReview = meta.userReview.takeIf { it.isNotBlank() } ?: existing.userReview,
              userRating = if (meta.userRating > 0) meta.userRating else existing.userRating,
            )
          } else {
            meta.copy(lastUpdatedMillis = System.currentTimeMillis())
          }
        metadataDao.upsertMetadata(merged.toEntity())
        merged
      }
    }

  suspend fun saveSeriesSourceUrlIfNeeded(seriesName: String, sourceUrl: String): SeriesMetadata? =
    withContext(Dispatchers.IO) {
      val cleanSeries = MangaUtils.sanitizeFilename(seriesName)
      val cleanUrl = sourceUrl.trim()
      if (cleanSeries == "Unknown" || cleanSeries == "Unknown_Series" || !MangaUtils.isSafeHttpUrl(cleanUrl)) {
        return@withContext null
      }
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val existing = metadataDao.getMetadata(cleanSeries)?.toModel()
        val existingUrl = existing?.sourceUrl?.trim().orEmpty()
        val shouldUpdate =
          when {
            existingUrl.isBlank() -> true
            existingUrl == cleanUrl -> false
            MangaUtils.isLikelySeriesOverviewUrl(existingUrl) && !MangaUtils.isLikelySeriesOverviewUrl(cleanUrl) -> false
            else -> true
          }
        if (!shouldUpdate && existing != null) {
          return@withLock existing
        }
        val updated =
          (existing ?: SeriesMetadata(seriesName = cleanSeries)).copy(
            sourceUrl = cleanUrl,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun markMetadataFetchStatus(
    seriesName: String,
    fetchStatus: MetadataFetchStatus,
  ): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val base = metadataDao.getMetadata(seriesName)?.toModel() ?: SeriesMetadata(seriesName = seriesName)
        val updated =
          base.copy(
            fetchStatus = fetchStatus,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun replaceSeriesMetadata(meta: SeriesMetadata) =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val resolvedMain = meta.mainGenre.ifBlank { meta.genres.firstOrNull() ?: "" }
        val updated =
          meta.copy(
            mainGenre = resolvedMain,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
      }
    }

  suspend fun updateReadingStatus(seriesName: String, readingStatus: ReadingStatus): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val base = metadataDao.getMetadata(seriesName)?.toModel() ?: SeriesMetadata(seriesName = seriesName)
        val updated =
          base.copy(
            readingStatus = readingStatus,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun updateUserReview(
    seriesName: String,
    review: String,
    rating: Int,
  ): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val base = metadataDao.getMetadata(seriesName)?.toModel() ?: SeriesMetadata(seriesName = seriesName)
        val updated =
          base.copy(
            userReview = review.trim(),
            userRating = rating.coerceIn(0, 5),
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun updateMainGenre(seriesName: String, mainGenre: String): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val base = metadataDao.getMetadata(seriesName)?.toModel() ?: SeriesMetadata(seriesName = seriesName)
        val trimmed = mainGenre.trim()
        val updatedGenres =
          if (trimmed.isNotEmpty() && base.genres.none { it.equals(trimmed, ignoreCase = true) }) {
            listOf(trimmed) + base.genres
          } else {
            base.genres
          }
        val updated =
          base.copy(
            mainGenre = trimmed,
            genres = updatedGenres,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun updateCover(
    seriesName: String,
    coverPath: String,
    coverUrl: String? = null,
  ): SeriesMetadata =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val base = metadataDao.getMetadata(seriesName)?.toModel() ?: SeriesMetadata(seriesName = seriesName)
        val updated =
          base.copy(
            coverPath = coverPath,
            coverUrl = coverUrl ?: base.coverUrl,
            lastUpdatedMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertMetadata(updated.toEntity())
        updated
      }
    }

  suspend fun saveCoverBytes(seriesName: String, rawBytes: ByteArray): String? =
    withContext(Dispatchers.IO) {
      try {
        val safe = MangaUtils.sanitizeFilename(seriesName)
        coversDir.listFiles()?.forEach { old ->
          if (old.name == "$safe.jpg" || (old.name.startsWith("${safe}_") && old.name.endsWith(".jpg"))) {
            old.delete()
          }
        }
        val outFile = File(coversDir, "${safe}_${System.currentTimeMillis()}.jpg")
        // Downscale oversized covers to <= 640px width and RGB_565 for crisp, low-RAM rendering
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        var sample = 1
        while (opts.outWidth / sample > 640 || opts.outHeight / sample > 1280) {
          sample *= 2
        }
        val decodeOpts =
          BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
          }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
        if (bmp != null) {
          val stream = ByteArrayOutputStream()
          bmp.compress(Bitmap.CompressFormat.JPEG, 86, stream)
          bmp.recycle()
          outFile.writeBytes(stream.toByteArray())
        } else {
          outFile.writeBytes(rawBytes)
        }
        outFile.absolutePath
      } catch (_: Exception) {
        null
      }
    }

  suspend fun ensureCoverFromCbzIfMissing(
    seriesName: String,
    cbzUriString: String,
  ): String? =
    withContext(Dispatchers.IO) {
      val safe = MangaUtils.sanitizeFilename(seriesName)
      val existingFile =
        coversDir.listFiles()?.firstOrNull { f ->
          f.length() > 100 &&
            (f.name == "$safe.jpg" || (f.name.startsWith("${safe}_") && f.name.endsWith(".jpg")))
        }
      if (existingFile != null) {
        saveSeriesMetadata(SeriesMetadata(seriesName = seriesName, coverPath = existingFile.absolutePath))
        return@withContext existingFile.absolutePath
      }
      val entries = storageManager.listCbzEntries(cbzUriString)
      val firstEntry = entries.firstOrNull { CbzReaderCache.isImageEntry(it) } ?: return@withContext null
      val bytes = storageManager.readCbzEntryBytes(cbzUriString, firstEntry) ?: return@withContext null
      val savedPath = saveCoverBytes(seriesName, bytes) ?: return@withContext null
      saveSeriesMetadata(SeriesMetadata(seriesName = seriesName, coverPath = savedPath))
      savedPath
    }

  suspend fun loadAllProgress(): Map<String, ChapterProgress> =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        metadataDao.getAllProgressOnce().associate { it.chapterId to it.toModel() }
      }
    }

  suspend fun saveChapterProgress(progress: ChapterProgress) =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val prev = metadataDao.getProgress(progress.chapterId)?.toModel()
        val mergedCompleted = (prev?.isCompleted == true) || progress.isCompleted
        val updated =
          progress.copy(
            isCompleted = mergedCompleted,
            lastReadMillis = System.currentTimeMillis(),
          )
        metadataDao.upsertProgress(updated.toEntity())
      }
    }

  suspend fun deleteSeriesMetadataAndCovers(
    seriesName: String,
    chapterIds: List<String>,
  ) =
    withContext(Dispatchers.IO) {
      ensureMigratedFromLegacyJson()
      ioMutex.withLock {
        val existing = metadataDao.getMetadata(seriesName)?.toModel()
        metadataDao.deleteMetadata(seriesName)
        chapterIds.chunked(400).forEach { chunk ->
          metadataDao.deleteProgressForChapters(chunk)
        }
        try {
          existing?.coverPath?.let { path ->
            val f = File(path)
            if (f.exists()) f.delete()
          }
          val safe = MangaUtils.sanitizeFilename(seriesName)
          coversDir.listFiles()?.forEach { file ->
            if (file.name == "$safe.jpg" || (file.name.startsWith("${safe}_") && file.name.endsWith(".jpg"))) {
              file.delete()
            }
          }
        } catch (_: Exception) {
        }
      }
    }

  private fun readLegacyMetadataMap(): Map<String, SeriesMetadata> {
    if (!legacyMetaFile.exists()) return emptyMap()
    return try {
      val root = JSONObject(legacyMetaFile.readText())
      val result = LinkedHashMap<String, SeriesMetadata>()
      val keys = root.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        val obj = root.optJSONObject(key) ?: continue
        val genresArr = obj.optJSONArray("genres")
        val genresList =
          buildList {
            if (genresArr != null) {
              for (i in 0 until genresArr.length()) {
                val g = genresArr.optString(i).trim()
                if (g.isNotEmpty()) add(g)
              }
            }
          }
        val syn = obj.optString("synopsis", "")
        val src = obj.optString("metadataSource", "")
        val fetchState =
          if (src.isNotBlank() || syn.isNotBlank() || genresList.isNotEmpty()) MetadataFetchStatus.FETCHED
          else MetadataFetchStatus.LOCAL_ONLY
        result[key] =
          SeriesMetadata(
            seriesName = obj.optString("seriesName", key),
            coverPath = obj.optString("coverPath", "").ifBlank { null },
            coverUrl = obj.optString("coverUrl", "").ifBlank { null },
            author = obj.optString("author", ""),
            status = obj.optString("status", ""),
            totalChapters = obj.optString("totalChapters", ""),
            releaseDate = obj.optString("releaseDate", ""),
            mainGenre = obj.optString("mainGenre", "").ifBlank { genresList.firstOrNull() ?: "" },
            genres = genresList,
            synopsis = syn,
            sourceUrl = obj.optString("sourceUrl", ""),
            metadataSource = src,
            readingStatus = ReadingStatus.fromValue(obj.optString("readingStatus", "")),
            fetchStatus = fetchState,
            lastUpdatedMillis = obj.optLong("lastUpdatedMillis", 0L),
          )
      }
      result
    } catch (_: Exception) {
      emptyMap()
    }
  }

  private fun readLegacyProgressMap(): Map<String, ChapterProgress> {
    if (!legacyProgressFile.exists()) return emptyMap()
    return try {
      val root = JSONObject(legacyProgressFile.readText())
      val result = LinkedHashMap<String, ChapterProgress>()
      val keys = root.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        val obj = root.optJSONObject(key) ?: continue
        result[key] =
          ChapterProgress(
            chapterId = key,
            lastPage = obj.optInt("lastPage", 1),
            totalPages = obj.optInt("totalPages", 0),
            isCompleted = obj.optBoolean("isCompleted", false),
            lastReadMillis = obj.optLong("lastReadMillis", 0L),
          )
      }
      result
    } catch (_: Exception) {
      emptyMap()
    }
  }
}
