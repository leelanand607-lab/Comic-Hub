package com.example.model

import androidx.compose.runtime.Immutable

enum class MainTab {
  BROWSER,
  SCRAPER,
  LIBRARY,
}

enum class AppThemeMode(val label: String, val subtitle: String) {
  LOGO_DARK("Logo Dark", "Deep charcoal ink & lavender matched to the Comic Hub emblem"),
  LIGHT("Paper Light", "Warm manga paper alabaster with royal violet accents"),
  SYSTEM("Follow System", "Automatically matches your Android dark or light theme"),
}

enum class DownloadProcessMethod(val label: String, val shortLabel: String, val description: String) {
  SCAN_AND_GO_PIPELINE(
    label = "Mangago Headless Engine",
    shortLabel = "Mangago Headless",
    description = "Dedicated Mangago desktop-HTML headless parser with 6-chapter prefetch, 30 adaptive HTTP/2 workers (AIMD 4–10/host), underscore-host alias SNI, and strict complete-only CBZ packing",
  ),
}

enum class ScrapeReliabilityMode(val label: String, val description: String) {
  COMPLETE_FIRST(
    "Complete-First Verified",
    "Full top-to-bottom strip scan, canvas descrambling, and 100% pixel verification before advancing chapters",
  ),
  BALANCED_FAST(
    "Balanced Fast",
    "Faster scroll sweep with strict image verification and in-place retry recovery",
  ),
}

enum class DuplicateChapterPolicy(val label: String, val description: String) {
  ASK("Ask each time", "Prompt to skip or re-download when a chapter already exists"),
  SKIP_EXISTING("Skip existing", "Automatically skip chapters already saved on device"),
  OVERWRITE("Always re-download", "Re-download and replace existing chapter archives"),
}

enum class ChapterSortOrder(val label: String) {
  ALPHABETICAL("A-Z, then Date"),
  ALPHABETICAL_DESC("Z-A, then Date"),
  CHRONOLOGICAL_DESC("Newest first"),
  CHRONOLOGICAL_ASC("Oldest first"),
}

enum class LogLevel {
  INFO,
  WARNING,
  ERROR,
  SUCCESS,
  CHAPTER,
  SYSTEM,
}

enum class ReadingStatus(val label: String) {
  PLAN_TO_READ("Plan to Read"),
  READING("Reading"),
  COMPLETED("Completed"),
  ON_HOLD("On Hold"),
  DROPPED("Dropped");

  companion object {
    fun fromValue(raw: String?): ReadingStatus {
      if (raw.isNullOrBlank()) return PLAN_TO_READ
      return entries.firstOrNull {
        it.name.equals(raw.trim(), ignoreCase = true) ||
          it.label.equals(raw.trim(), ignoreCase = true)
      } ?: PLAN_TO_READ
    }
  }
}

enum class MetadataSourceOption(val label: String) {
  AUTO("Auto (MangaGo + MangaUpdates)"),
  MANGAGO("MangaGo"),
  MANGAUPDATES("MangaUpdates"),
  ANIME_PLANET("Anime-Planet"),
  ANILIST("AniList"),
  MYANIMELIST("MyAnimeList"),
  MANGADEX("MangaDex"),
}

@Immutable
data class MetadataCandidate(
  val canonicalTitle: String,
  val alternativeTitles: List<String> = emptyList(),
  val matchScore: Double = 0.0,
  val metadata: SeriesMetadata,
)

@Immutable
data class LogEntry(
  val id: Long,
  val timestamp: String,
  val level: LogLevel,
  val message: String,
)

@Immutable
data class DownloadedChapter(
  val id: String,
  val seriesName: String,
  val chapterName: String,
  val fileName: String,
  val uriString: String,
  val sizeBytes: Long,
  val pageCount: Int,
  val lastModifiedMillis: Long,
)

enum class MetadataFetchStatus {
  LOCAL_ONLY,
  FETCHED,
  UNAVAILABLE,
}

@Immutable
data class SeriesMetadata(
  val seriesName: String,
  val coverPath: String? = null,
  val coverUrl: String? = null,
  val author: String = "",
  val status: String = "",
  val totalChapters: String = "",
  val releaseDate: String = "",
  val mainGenre: String = "",
  val genres: List<String> = emptyList(),
  val synopsis: String = "",
  val sourceUrl: String = "",
  val metadataSource: String = "",
  val readingStatus: ReadingStatus = ReadingStatus.PLAN_TO_READ,
  val fetchStatus: MetadataFetchStatus = MetadataFetchStatus.LOCAL_ONLY,
  val lastUpdatedMillis: Long = 0L,
  val userReview: String = "",
  val userRating: Int = 0,
)

@Immutable
data class ChapterProgress(
  val chapterId: String,
  val lastPage: Int = 1,
  val totalPages: Int = 0,
  val isCompleted: Boolean = false,
  val lastReadMillis: Long = 0L,
)

@Immutable
data class SeriesShowcaseGroup(
  val seriesName: String,
  val metadata: SeriesMetadata,
  val chapters: List<DownloadedChapter>,
  val totalSizeBytes: Long,
  val totalPages: Int,
  val completedChapters: Int,
)

@Immutable
data class RecentlyReadChapter(
  val chapter: DownloadedChapter,
  val progress: ChapterProgress,
  val coverPath: String? = null,
)

@Immutable
data class RecentlyReadSeries(
  val seriesName: String,
  val lastReadChapter: DownloadedChapter,
  val resumeChapter: DownloadedChapter,
  val lastChapterProgress: ChapterProgress,
  val coverPath: String? = null,
  val completedChapters: Int = 0,
  val totalChapters: Int = 0,
  val lastReadMillis: Long = 0L,
)

enum class DuplicateResolutionAction {
  SKIP,
  DOWNLOAD,
}

data class DuplicateResolutionDecision(
  val action: DuplicateResolutionAction,
  val applyToAll: Boolean,
)

data class DuplicateChapterPrompt(
  val seriesName: String,
  val chapterName: String,
  val existingFileName: String,
  val existingPages: Int,
  val expectedPages: Int?,
)

@Immutable
data class QueuedDownloadSeries(
  val id: String,
  val title: String,
  val url: String,
  val stopAfterChapter: String = "",
)

@Immutable
data class ActiveJobConflictPrompt(
  val activeSeriesTitle: String,
  val activeChapter: String,
  val requestedSeriesTitle: String,
  val requestedUrl: String,
)

@Immutable
data class BrowserTabState(
  val id: String,
  val title: String = "MangaGo",
  val url: String = MangaConstants.DEFAULT_START_URL,
  val addressBarText: String = MangaConstants.DEFAULT_START_URL,
  val canGoBack: Boolean = false,
  val canGoForward: Boolean = false,
  val isLoading: Boolean = false,
  val isCloudflareActive: Boolean = false,
  val isDesktopMode: Boolean = false,
)

@Immutable
data class BrowserBookmark(
  val url: String,
  val title: String,
  val createdAtMillis: Long = System.currentTimeMillis(),
)

@Immutable
data class BrowserHistoryEntry(
  val id: Long = 0L,
  val url: String,
  val title: String,
  val visitedAtMillis: Long = System.currentTimeMillis(),
)

enum class PipelineStage(val label: String) {
  PRELOADING("Preloading"),
  SCANNING("Scanning"),
  DOWNLOADING("Downloading"),
  RECOVERING("Recovering"),
  PACKING("Packing CBZ"),
}

@Immutable
data class PipelineSlotStatus(
  val chapterKey: String,
  val seriesName: String,
  val chapterName: String,
  val stage: PipelineStage,
  val progressCurrent: Int = 0,
  val progressTotal: Int = 0,
)

@Immutable
data class DownloadRunBenchmark(
  val id: Long,
  val completedAt: String,
  val methodLabel: String,
  val reliabilityLabel: String,
  val seriesLabel: String,
  val chaptersSaved: Int,
  val panelsSaved: Int,
  val failedPanels: Int,
  val totalBytes: Long,
  val elapsedMs: Long,
  val stoppedEarly: Boolean,
)

@Immutable
data class ScraperUiState(
  val activeTab: MainTab = MainTab.LIBRARY,
  val isSettingsOpen: Boolean = false,
  val themeMode: AppThemeMode = AppThemeMode.LOGO_DARK,
  val downloadMethod: DownloadProcessMethod = DownloadProcessMethod.SCAN_AND_GO_PIPELINE,
  val parallelChapterLimit: Int = MangaConstants.MAX_PARALLEL_CHAPTERS,
  val syncLatestChapterToBrowser: Boolean = false,
  val scrapeReliabilityMode: ScrapeReliabilityMode = ScrapeReliabilityMode.COMPLETE_FIRST,
  val duplicateChapterPolicy: DuplicateChapterPolicy = DuplicateChapterPolicy.ASK,
  val downloadBenchmarks: List<DownloadRunBenchmark> = emptyList(),
  val browserUrl: String = MangaConstants.DEFAULT_START_URL,
  val addressBarText: String = MangaConstants.DEFAULT_START_URL,
  val pageTitle: String = "",
  val canGoBack: Boolean = false,
  val canGoForward: Boolean = false,
  val isPageLoading: Boolean = false,
  val desktopMode: Boolean = false,
  val hideStatusBar: Boolean = false,
  val showPanelLabels: Boolean = false,
  val isCloudflareActive: Boolean = false,
  val browserTabs: List<BrowserTabState> =
    listOf(
      BrowserTabState(
        id = MangaConstants.DEFAULT_DOWNLOADER_TAB_ID,
        title = "Tab 1",
        url = MangaConstants.DEFAULT_START_URL,
        addressBarText = MangaConstants.DEFAULT_START_URL,
      )
    ),
  val activeBrowserTabId: String = MangaConstants.DEFAULT_DOWNLOADER_TAB_ID,
  val scrapingTabId: String? = null,
  val autoHideBrowserBars: Boolean = true,
  val isBrowserBarsHidden: Boolean = false,
  val isRunning: Boolean = false,
  val isPaused: Boolean = false,
  val currentSeries: String = "Idle",
  val currentChapter: String = "",
  val statusText: String = "Open a manga site, sign in if needed, then go to any chapter",
  val progressCurrent: Int = 0,
  val progressTotal: Int = 0,
  val chaptersDone: Int = 0,
  val activePipelineSlots: List<PipelineSlotStatus> = emptyList(),
  val email: String = MangaConstants.DEFAULT_EMAIL,
  val password: String = MangaConstants.DEFAULT_PASSWORD,
  val startUrl: String = MangaConstants.DEFAULT_START_URL,
  val stopAfterChapter: String = "",
  val scannedChapterNumbers: Set<Double> = emptySet(),
  val autoFetchOnFinish: Boolean = true,
  val compressHighQuality: Boolean = false,
  val chapterSortOrder: ChapterSortOrder = ChapterSortOrder.ALPHABETICAL,
  val outputTreeUri: String? = null,
  val outputFolderLabel: String = "Downloads/PanelRip (Default)",
  val extraLibraryTreeUris: Set<String> = emptySet(),
  val importedCbzUris: Set<String> = emptySet(),
  val duplicateChapterPrompt: DuplicateChapterPrompt? = null,
  val activeDownloadSeriesUrl: String = "",
  val queuedSeries: List<QueuedDownloadSeries> = emptyList(),
  val activeJobConflictPrompt: ActiveJobConflictPrompt? = null,
  val snackbarMessage: String? = null,
)

object MangaConstants {
  const val DEFAULT_DOWNLOADER_TAB_ID = "tab_downloader_default"
  const val DEFAULT_START_URL = "https://www.mangago.me/"
  const val DEFAULT_EMAIL = ""
  const val DEFAULT_PASSWORD = ""
  const val LOGIN_URL =
    "https://www.mangago.me/home/accounts/login/?redir=https%3A%2F%2Fwww.mangago.me%2Fhome%2Fnotification%2F"
  const val BASE_URL = "https://www.mangago.me"
  const val MAX_WORKERS = 40
  const val HOST_AIMD_MIN = 6
  const val HOST_AIMD_INITIAL = 12
  const val HOST_AIMD_MAX = 16
  const val HEADLESS_PREFETCH_DEPTH = 6
  const val MAX_PARALLEL_CHAPTERS = 3
  const val RECOVERY_WORKERS = 4

  const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
      "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
  const val MOBILE_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
      "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
}
