package com.example.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.model.BrowserBookmark
import com.example.model.BrowserHistoryEntry
import com.example.model.ChapterProgress
import com.example.model.DownloadedChapter
import com.example.model.MetadataFetchStatus
import com.example.model.ReadingStatus
import com.example.model.SeriesMetadata
import org.json.JSONArray

@Entity(
  tableName = "discovered_chapters",
  indices = [Index(value = ["seriesName"]), Index(value = ["uriString"])],
)
data class DiscoveredChapterEntity(
  @PrimaryKey val id: String,
  val seriesName: String,
  val chapterName: String,
  val fileName: String,
  val uriString: String,
  val sizeBytes: Long,
  val pageCount: Int,
  val lastModifiedMillis: Long,
  val discoveredAtMillis: Long = System.currentTimeMillis(),
  val isSeriesNameCustom: Boolean = false,
) {
  fun toModel(): DownloadedChapter =
    DownloadedChapter(
      id = id,
      seriesName = seriesName,
      chapterName = chapterName,
      fileName = fileName,
      uriString = uriString,
      sizeBytes = sizeBytes,
      pageCount = pageCount,
      lastModifiedMillis = lastModifiedMillis,
    )
}

fun DownloadedChapter.toEntity(discoveredAtMillis: Long = System.currentTimeMillis()): DiscoveredChapterEntity =
  DiscoveredChapterEntity(
    id = id,
    seriesName = seriesName,
    chapterName = chapterName,
    fileName = fileName,
    uriString = uriString,
    sizeBytes = sizeBytes,
    pageCount = pageCount,
    lastModifiedMillis = lastModifiedMillis,
    discoveredAtMillis = discoveredAtMillis,
  )

@Entity(tableName = "series_metadata")
data class SeriesMetadataEntity(
  @PrimaryKey val seriesName: String,
  val coverPath: String? = null,
  val coverUrl: String? = null,
  val author: String = "",
  val status: String = "",
  val totalChapters: String = "",
  val releaseDate: String = "",
  val mainGenre: String = "",
  val genresJson: String = "[]",
  val synopsis: String = "",
  val sourceUrl: String = "",
  val metadataSource: String = "",
  val readingStatus: String = ReadingStatus.PLAN_TO_READ.name,
  val fetchStatus: String = MetadataFetchStatus.LOCAL_ONLY.name,
  val lastUpdatedMillis: Long = 0L,
  val userReview: String = "",
  val userRating: Int = 0,
) {
  fun toModel(): SeriesMetadata {
    val parsedGenres =
      try {
        val arr = JSONArray(genresJson)
        buildList {
          for (i in 0 until arr.length()) {
            val g = arr.optString(i).trim()
            if (g.isNotEmpty()) add(g)
          }
        }
      } catch (_: Exception) {
        emptyList()
      }
    val parsedFetchStatus =
      try {
        MetadataFetchStatus.valueOf(fetchStatus)
      } catch (_: Exception) {
        MetadataFetchStatus.LOCAL_ONLY
      }
    return SeriesMetadata(
      seriesName = seriesName,
      coverPath = coverPath?.ifBlank { null },
      coverUrl = coverUrl?.ifBlank { null },
      author = author,
      status = status,
      totalChapters = totalChapters,
      releaseDate = releaseDate,
      mainGenre = mainGenre.ifBlank { parsedGenres.firstOrNull() ?: "" },
      genres = parsedGenres,
      synopsis = synopsis,
      sourceUrl = sourceUrl,
      metadataSource = metadataSource,
      readingStatus = ReadingStatus.fromValue(readingStatus),
      fetchStatus = parsedFetchStatus,
      lastUpdatedMillis = lastUpdatedMillis,
      userReview = userReview,
      userRating = userRating,
    )
  }
}

fun SeriesMetadata.toEntity(): SeriesMetadataEntity =
  SeriesMetadataEntity(
    seriesName = seriesName,
    coverPath = coverPath?.ifBlank { null },
    coverUrl = coverUrl?.ifBlank { null },
    author = author,
    status = status,
    totalChapters = totalChapters,
    releaseDate = releaseDate,
    mainGenre = mainGenre,
    genresJson =
      genres.joinToString(separator = ",", prefix = "[", postfix = "]") { g ->
        val escaped =
          g.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        "\"$escaped\""
      },
    synopsis = synopsis,
    sourceUrl = sourceUrl,
    metadataSource = metadataSource,
    readingStatus = readingStatus.name,
    fetchStatus = fetchStatus.name,
    lastUpdatedMillis = lastUpdatedMillis,
    userReview = userReview,
    userRating = userRating.coerceIn(0, 5),
  )

@Entity(tableName = "chapter_progress")
data class ChapterProgressEntity(
  @PrimaryKey val chapterId: String,
  val lastPage: Int = 1,
  val totalPages: Int = 0,
  val isCompleted: Boolean = false,
  val lastReadMillis: Long = 0L,
) {
  fun toModel(): ChapterProgress =
    ChapterProgress(
      chapterId = chapterId,
      lastPage = lastPage,
      totalPages = totalPages,
      isCompleted = isCompleted,
      lastReadMillis = lastReadMillis,
    )
}

fun ChapterProgress.toEntity(): ChapterProgressEntity =
  ChapterProgressEntity(
    chapterId = chapterId,
    lastPage = lastPage,
    totalPages = totalPages,
    isCompleted = isCompleted,
    lastReadMillis = lastReadMillis,
  )

@Entity(tableName = "browser_bookmarks")
data class BrowserBookmarkEntity(
  @PrimaryKey val url: String,
  val title: String,
  val createdAtMillis: Long = System.currentTimeMillis(),
) {
  fun toModel(): BrowserBookmark =
    BrowserBookmark(url = url, title = title, createdAtMillis = createdAtMillis)
}

fun BrowserBookmark.toEntity(): BrowserBookmarkEntity =
  BrowserBookmarkEntity(url = url, title = title, createdAtMillis = createdAtMillis)

@Entity(
  tableName = "browser_history",
  indices = [Index(value = ["visitedAtMillis"])],
)
data class BrowserHistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val url: String,
  val title: String,
  val visitedAtMillis: Long = System.currentTimeMillis(),
) {
  fun toModel(): BrowserHistoryEntry =
    BrowserHistoryEntry(id = id, url = url, title = title, visitedAtMillis = visitedAtMillis)
}
