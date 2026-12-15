package com.example.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.Coil
import com.example.data.AppDiagnostics
import com.example.data.CbzReaderCache
import com.example.data.SeriesMetadataFetcher
import com.example.data.SeriesMetadataRepository
import com.example.data.SettingsRepository
import com.example.data.StorageManager
import com.example.data.db.BrowserBookmarkEntity
import com.example.data.db.BrowserHistoryEntity
import com.example.data.db.LibraryRepository
import com.example.data.db.PanelRipDatabase
import com.example.model.ActiveJobConflictPrompt
import com.example.model.AppThemeMode
import com.example.model.BrowserBookmark
import com.example.model.BrowserHistoryEntry
import com.example.model.BrowserTabState
import com.example.model.ChapterProgress
import com.example.model.ChapterSortOrder
import com.example.model.DownloadedChapter
import com.example.model.DownloadProcessMethod
import com.example.model.DownloadRunBenchmark
import com.example.model.DuplicateChapterPolicy
import com.example.model.DuplicateChapterPrompt
import com.example.model.DuplicateResolutionAction
import com.example.model.DuplicateResolutionDecision
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.MainTab
import com.example.model.MangaConstants
import com.example.model.MetadataCandidate
import com.example.model.MetadataFetchStatus
import com.example.model.MetadataSourceOption
import com.example.model.QueuedDownloadSeries
import com.example.model.ReadingStatus
import com.example.model.RecentlyReadChapter
import com.example.model.RecentlyReadSeries
import com.example.model.ScrapeReliabilityMode
import com.example.model.ScraperUiState
import com.example.model.SeriesMetadata
import com.example.model.SeriesShowcaseGroup
import com.example.scraper.MangaScraperEngine
import com.example.scraper.MangaUtils
import com.example.scraper.MangagoParser
import com.example.scraper.WebViewBridge
import com.example.service.ScrapeForegroundService
import com.example.service.ScrapeNotificationCoordinator
import com.example.service.ScrapeNotificationSnapshot
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class MainViewModel(application: Application) : AndroidViewModel(application) {

  private val settingsRepository = SettingsRepository(application)
  val storageManager = StorageManager(application)
  private val database = PanelRipDatabase.getInstance(application)
  private val browserDao = database.browserDataDao()
  private val libraryRepository = LibraryRepository(database, storageManager)
  val metadataRepository = SeriesMetadataRepository(application, storageManager, database)
  val cbzReaderCache = CbzReaderCache(application)
  val webViewBridge = WebViewBridge()
  private val metadataFetcher =
    SeriesMetadataFetcher(
      canUseWebViewCookies = { webViewBridge.hasWebView() },
      mangaGoHtmlFallback = { url -> webViewBridge.fetchPageHtmlViaHelperWebView(url) },
    )

  private val tabWebViews = ConcurrentHashMap<String, WeakReference<WebView>>()
  private var lastRecordedHistoryUrl: String = ""
  @Volatile private var userRequestedStopDuringRun = false

  private val _uiState = MutableStateFlow(ScraperUiState())
  val uiState: StateFlow<ScraperUiState> = _uiState.asStateFlow()

  private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
  val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

  val bookmarks: StateFlow<List<BrowserBookmark>> =
    browserDao
      .observeBookmarks()
      .map { list -> list.map { it.toModel() } }
      .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  val history: StateFlow<List<BrowserHistoryEntry>> =
    browserDao
      .observeRecentHistory()
      .map { list -> list.map { it.toModel() } }
      .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  // Reactive Room-backed flows ensure every discovered CBZ and title renders immediately even offline
  val chapters: StateFlow<List<DownloadedChapter>> =
    libraryRepository.chaptersFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val metadataMap: StateFlow<Map<String, SeriesMetadata>> =
    metadataRepository.metadataFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

  val progressMap: StateFlow<Map<String, ChapterProgress>> =
    metadataRepository.progressFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

  private val _selectedSeriesName = MutableStateFlow<String?>(null)
  val selectedSeriesName: StateFlow<String?> = _selectedSeriesName.asStateFlow()

  private val _fetchingSeries = MutableStateFlow<Set<String>>(emptySet())
  val fetchingSeries: StateFlow<Set<String>> = _fetchingSeries.asStateFlow()

  private val autoFetchedThisSession = HashSet<String>()
  private var initialPrefsApplied = false

  val allLibraryGenres: StateFlow<List<String>> =
    metadataMap
      .map { map ->
        map.values
          .flatMap { meta ->
            buildList {
              if (meta.mainGenre.isNotBlank()) add(meta.mainGenre)
              addAll(meta.genres)
            }
          }
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .distinct()
          .sorted()
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  private val _chapterSortOrder = MutableStateFlow(ChapterSortOrder.ALPHABETICAL)

  val seriesGroups: StateFlow<List<SeriesShowcaseGroup>> =
    combine(chapters, metadataMap, progressMap, _chapterSortOrder) { chaptersList, metaMap, progMap, chapterOrder ->
      chaptersList
        .groupBy { it.seriesName }
        .map { (series, list) ->
          val sortedChapters = sortChapters(list, chapterOrder)
          val meta = metaMap[series] ?: SeriesMetadata(seriesName = series)
          val completedCount = sortedChapters.count { progMap[it.id]?.isCompleted == true }
          SeriesShowcaseGroup(
            seriesName = series,
            metadata = meta,
            chapters = sortedChapters,
            totalSizeBytes = sortedChapters.sumOf { it.sizeBytes },
            totalPages = sortedChapters.sumOf { it.pageCount },
            completedChapters = completedCount,
          )
        }
        .sortedWith(
          compareByDescending<SeriesShowcaseGroup> { group ->
            group.chapters.maxOfOrNull { it.lastModifiedMillis } ?: 0L
          }.thenBy(String.CASE_INSENSITIVE_ORDER) {
            it.seriesName.trim()
          }
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  val recentlyReadSeries: StateFlow<List<RecentlyReadSeries>> =
    combine(chapters, progressMap, metadataMap, _chapterSortOrder) { chaptersList, progMap, metaMap, chapterOrder ->
      computeRecentlyReadSeries(chaptersList, progMap, metaMap, chapterOrder)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val _isLibraryLoading = MutableStateFlow(false)
  val isLibraryLoading: StateFlow<Boolean> = _isLibraryLoading.asStateFlow()

  private val _readerChapter = MutableStateFlow<DownloadedChapter?>(null)
  val readerChapter: StateFlow<DownloadedChapter?> = _readerChapter.asStateFlow()

  private val _readerEntries = MutableStateFlow<List<String>>(emptyList())
  val readerEntries: StateFlow<List<String>> = _readerEntries.asStateFlow()

  private val _lastCrashReport = MutableStateFlow(AppDiagnostics.getLastCrashReport())
  val lastCrashReport: StateFlow<String?> = _lastCrashReport.asStateFlow()

  private val _lastScanLogs = MutableStateFlow<List<String>>(emptyList())
  val lastScanLogs: StateFlow<List<String>> = _lastScanLogs.asStateFlow()

  private var initialSourcesChecked = false

  private val logIdSeq = AtomicLong(0L)
  private val timeFormatter = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.US) }
  private val metadataSemaphore = Semaphore(2)
  private var scrapeJob: Job? = null
  private var saveProgressJob: Job? = null
  private var pendingProgressToFlush: ChapterProgress? = null
  private val sessionCompletedChapters = HashSet<String>()
  private var refreshLibraryJob: Job? = null
  private var pageCountBackfillJob: Job? = null
  private var duplicateDecisionDeferred: CompletableDeferred<DuplicateResolutionDecision>? = null

  private val networkTrimListener: (Int) -> Unit = { level ->
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
      scraperEngine.trimNetworkCaches()
      metadataFetcher.trimNetworkCaches()
    }
  }

  private val scraperEngine =
    MangaScraperEngine(
      appContext = application,
      webViewBridge = webViewBridge,
      storageManager = storageManager,
      onLog = { level, msg -> appendLog(level, msg) },
      onUpdate = { upd ->
        var updatedState: ScraperUiState? = null
        _uiState.update { cur ->
          cur.copy(
            currentSeries = upd.series ?: cur.currentSeries,
            currentChapter = upd.chapter ?: cur.currentChapter,
            statusText = upd.status ?: cur.statusText,
            progressCurrent = upd.progressCurrent ?: cur.progressCurrent,
            progressTotal = upd.progressTotal ?: cur.progressTotal,
            chaptersDone = upd.chaptersDone ?: cur.chaptersDone,
            isCloudflareActive = upd.cloudflareActive ?: cur.isCloudflareActive,
            isPaused = upd.autoPaused ?: cur.isPaused,
            activePipelineSlots = upd.activePipelineSlots ?: cur.activePipelineSlots,
            scannedChapterNumbers =
              if (upd.scannedChapterNumber != null) cur.scannedChapterNumbers + upd.scannedChapterNumber
              else cur.scannedChapterNumbers,
          ).also { updatedState = it }
        }
        updatedState?.let { pushNotificationSnapshot(it) }
      },
      onSeriesDetected = { series, sourceUrl ->
        if (sourceUrl.isNotBlank()) {
          viewModelScope.launch {
            metadataRepository.saveSeriesSourceUrlIfNeeded(series, sourceUrl)
          }
        }
        if (_uiState.value.autoFetchOnFinish) {
          ensureSeriesMetadataFromWeb(series)
        }
      },
      onChapterSaved = { savedChapter ->
        // Always evict reader caches for newly written/overwritten chapters so stale aspect ratios never stretch panels
        cbzReaderCache.evictChapterCache(savedChapter.id)
        viewModelScope.launch {
          libraryRepository.upsertSavedChapter(savedChapter)
        }
      },
      findExistingChapterInLibrary = { series, chapterName ->
        val normSeries = MangaUtils.sanitizeFilename(series)
        val normChapter = MangaUtils.sanitizeFilename(chapterName)
        chapters.value.firstOrNull { ch ->
          MangaUtils.sanitizeFilename(ch.seriesName).equals(normSeries, ignoreCase = true) &&
            MangaUtils.sanitizeFilename(ch.chapterName).equals(normChapter, ignoreCase = true)
        }
      },
      onResolveDuplicateChapter = { series, chapterName, existingFileName, existingPages, expectedPages ->
        val prompt =
          DuplicateChapterPrompt(
            seriesName = series,
            chapterName = chapterName,
            existingFileName = existingFileName,
            existingPages = existingPages,
            expectedPages = expectedPages,
          )
        val deferred = CompletableDeferred<DuplicateResolutionDecision>()
        duplicateDecisionDeferred?.cancel()
        duplicateDecisionDeferred = deferred
        _uiState.update { it.copy(duplicateChapterPrompt = prompt) }
        try {
          deferred.await()
        } finally {
          if (duplicateDecisionDeferred === deferred) {
            duplicateDecisionDeferred = null
          }
          _uiState.update { it.copy(duplicateChapterPrompt = null) }
        }
      },
    )

  private var scrapeStartedAtMillis: Long = 0L

  init {
    AppDiagnostics.registerMemoryTrimListener(networkTrimListener)
    ScrapeNotificationCoordinator.registerHandlers(
      onPauseToggle = { togglePause() },
      onStopRequested = { stopScraping() },
    )
    appendLog(LogLevel.SYSTEM, "Comic Hub ready. Sign in inside the Browser tab and open Chapter 1.")
    if (_lastCrashReport.value != null) {
      appendLog(
        LogLevel.WARNING,
        "Previous crash log captured (${AppDiagnostics.memorySummary()}). Tap Debug Report in Studio to copy/share.",
      )
    }
    viewModelScope.launch(Dispatchers.IO) {
      try {
        storageManager.pruneOrphanedScrapeSpools()
      } catch (_: Throwable) {
      }
    }
    viewModelScope.launch {
      try {
        metadataRepository.ensureMigratedFromLegacyJson()
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "Room JSON migration failed", t)
      }
    }
    viewModelScope.launch {
      settingsRepository.prefsFlow.collect { prefs ->
        val applyInputs = !initialPrefsApplied
        initialPrefsApplied = true
        val sourcesSig =
          buildLibrarySourcesSignature(
            outputTreeUri = prefs.outputTreeUri,
            extraLibraryTreeUris = prefs.extraLibraryTreeUris,
            importedCbzUris = prefs.importedCbzUris,
          )
        val isFirstStartupEmission = !initialSourcesChecked
        initialSourcesChecked = true

        _chapterSortOrder.value = prefs.chapterSortOrder
        var syncDefaultTabDesktopMode: Boolean? = null
        _uiState.update { cur ->
          val updatedTabs =
            if (applyInputs && cur.browserTabs.size == 1 && cur.browserTabs.first().id == MangaConstants.DEFAULT_DOWNLOADER_TAB_ID) {
              val first = cur.browserTabs.first()
              if (first.isDesktopMode != prefs.desktopMode) {
                syncDefaultTabDesktopMode = prefs.desktopMode
              }
              listOf(first.copy(isDesktopMode = prefs.desktopMode))
            } else {
              cur.browserTabs
            }
          cur.copy(
            themeMode = prefs.themeMode,
            downloadMethod = prefs.downloadMethod,
            parallelChapterLimit = prefs.parallelChapterLimit,
            syncLatestChapterToBrowser = prefs.syncLatestChapterToBrowser,
            scrapeReliabilityMode = prefs.scrapeReliabilityMode,
            duplicateChapterPolicy = prefs.duplicateChapterPolicy,
            outputTreeUri = prefs.outputTreeUri,
            outputFolderLabel = prefs.outputFolderLabel,
            extraLibraryTreeUris = prefs.extraLibraryTreeUris,
            importedCbzUris = prefs.importedCbzUris,
            email = if (applyInputs) prefs.savedEmail else cur.email,
            password = if (applyInputs) prefs.savedPassword else cur.password,
            startUrl = if (applyInputs) prefs.startUrl else cur.startUrl,
            stopAfterChapter = if (applyInputs) prefs.stopAfterChapter else cur.stopAfterChapter,
            autoFetchOnFinish = if (applyInputs) prefs.autoFetchOnFinish else cur.autoFetchOnFinish,
            compressHighQuality = if (applyInputs) prefs.compressHighQuality else cur.compressHighQuality,
            chapterSortOrder = prefs.chapterSortOrder,
            desktopMode = prefs.desktopMode,
            browserTabs = updatedTabs,
            hideStatusBar = prefs.hideStatusBar,
            autoHideBrowserBars = prefs.autoHideBrowserBars,
            isBrowserBarsHidden = if (prefs.autoHideBrowserBars) cur.isBrowserBarsHidden else false,
          )
        }
        syncDefaultTabDesktopMode?.let { mode ->
          applyDesktopModeToTabWebView(
            tabId = MangaConstants.DEFAULT_DOWNLOADER_TAB_ID,
            desktop = mode,
            reloadIfLoaded = true,
          )
        }
        if (isFirstStartupEmission) {
          // Use the persistent Room library cache immediately instead of re-scanning all device
          // folders on every app launch. Only auto-scan if Room is empty (first run) or the saved
          // folder/import configuration changed since the last scan.
          val cachedCount =
            try {
              libraryRepository.getCachedChapters().size
            } catch (_: Throwable) {
              0
            }
          val shouldAutoScanOnStartup =
            cachedCount == 0 ||
              (prefs.lastScannedSourcesSig.isNotBlank() && prefs.lastScannedSourcesSig != sourcesSig)
          if (shouldAutoScanOnStartup) {
            refreshLibrary(showFeedback = false)
          } else {
            if (prefs.lastScannedSourcesSig.isBlank()) {
              settingsRepository.saveLastScannedSourcesSig(sourcesSig)
            }
            appendLog(
              LogLevel.SYSTEM,
              "Loaded $cachedCount cached chapter(s) from library cache (skipped startup folder rescan).",
            )
          }
        }
      }
    }
  }

  fun selectTab(tab: MainTab) {
    // Room's chaptersFlow is live and always up-to-date; do not rescan storage on every tab tap.
    _uiState.update { it.copy(activeTab = tab, isSettingsOpen = false, isBrowserBarsHidden = false) }
  }

  fun openSettings() {
    _uiState.update { it.copy(isSettingsOpen = true, isBrowserBarsHidden = false) }
  }

  fun closeSettings() {
    _uiState.update { it.copy(isSettingsOpen = false) }
  }

  fun setThemeMode(mode: AppThemeMode) {
    _uiState.update { it.copy(themeMode = mode) }
    viewModelScope.launch { settingsRepository.saveThemeMode(mode) }
  }

  fun setDownloadMethod(method: DownloadProcessMethod) {
    _uiState.update {
      it.copy(
        downloadMethod = method,
        snackbarMessage = "Download method: ${method.label}",
      )
    }
    viewModelScope.launch { settingsRepository.saveDownloadMethod(method) }
  }

  fun setParallelChapterLimit(limit: Int) {
    val clamped = limit.coerceIn(1, MangaConstants.MAX_PARALLEL_CHAPTERS)
    _uiState.update {
      it.copy(
        parallelChapterLimit = clamped,
        snackbarMessage = "Pipeline parallel chapters: $clamped",
      )
    }
    viewModelScope.launch { settingsRepository.saveParallelChapterLimit(clamped) }
  }

  fun setSyncLatestChapterToBrowser(enabled: Boolean) {
    _uiState.update { it.copy(syncLatestChapterToBrowser = enabled) }
    viewModelScope.launch { settingsRepository.saveSyncLatestChapterToBrowser(enabled) }
  }

  fun clearDownloadBenchmarks() {
    _uiState.update {
      it.copy(
        downloadBenchmarks = emptyList(),
        snackbarMessage = "Cleared download benchmark history",
      )
    }
  }

  fun exportBenchmarksText(): String {
    val runs = _uiState.value.downloadBenchmarks
    if (runs.isEmpty()) return "No download benchmark runs recorded yet."
    return buildString {
      appendLine("=== Comic Hub Download Diagnostics ===")
      runs.forEachIndexed { idx, run ->
        val secPerCh =
          if (run.chaptersSaved > 0) String.format(Locale.US, "%.1fs/ch", (run.elapsedMs / 1000.0) / run.chaptersSaved)
          else "—"
        val statusTag = if (run.stoppedEarly) "STOPPED" else "COMPLETE"
        appendLine(
          "#${idx + 1} [${run.completedAt}] ${run.methodLabel} (${run.reliabilityLabel}) • $statusTag",
        )
        appendLine(
          "   Series: ${run.seriesLabel} | ${run.chaptersSaved} ch | ${run.panelsSaved} panels (${run.failedPanels} failed) | ${MangaUtils.formatBytes(run.totalBytes)} | Time: ${MangaUtils.formatDuration(run.elapsedMs)} | Avg: ${MangaUtils.formatSpeed(run.totalBytes, run.elapsedMs)} ($secPerCh)",
        )
      }
    }.trimEnd()
  }

  fun setScrapeReliabilityMode(mode: ScrapeReliabilityMode) {
    _uiState.update {
      it.copy(
        scrapeReliabilityMode = mode,
        snackbarMessage = "Scrape mode: ${mode.label}",
      )
    }
    viewModelScope.launch { settingsRepository.saveScrapeReliabilityMode(mode) }
  }

  fun setDuplicateChapterPolicy(policy: DuplicateChapterPolicy) {
    _uiState.update { it.copy(duplicateChapterPolicy = policy) }
    viewModelScope.launch { settingsRepository.saveDuplicateChapterPolicy(policy) }
  }

  fun handleNotificationTabIntent(tabName: String?) {
    val tab =
      when (tabName) {
        ScrapeNotificationCoordinator.TAB_BROWSER -> MainTab.BROWSER
        ScrapeNotificationCoordinator.TAB_LIBRARY -> MainTab.LIBRARY
        ScrapeNotificationCoordinator.TAB_SCRAPER -> MainTab.SCRAPER
        else -> return
      }
    selectTab(tab)
  }

  fun selectSeries(seriesName: String?) {
    _selectedSeriesName.value = seriesName
  }

  fun toggleHideStatusBar() {
    val next = !_uiState.value.hideStatusBar
    _uiState.update { it.copy(hideStatusBar = next) }
    viewModelScope.launch { settingsRepository.saveHideStatusBar(next) }
  }

  fun toggleShowPanelLabels() {
    _uiState.update { it.copy(showPanelLabels = !it.showPanelLabels) }
  }

  fun resolveDuplicateChapterPrompt(action: DuplicateResolutionAction, applyToAll: Boolean) {
    val deferred = duplicateDecisionDeferred
    _uiState.update { it.copy(duplicateChapterPrompt = null) }
    deferred?.complete(DuplicateResolutionDecision(action = action, applyToAll = applyToAll))
  }

  fun clearSnackbar() {
    _uiState.update { it.copy(snackbarMessage = null) }
  }

  fun showSnackbarMessage(message: String) {
    if (message.isBlank()) return
    _uiState.update { it.copy(snackbarMessage = message) }
  }

  fun registerTabWebView(tabId: String, webView: WebView) {
    tabWebViews[tabId] = WeakReference(webView)
    val state = _uiState.value
    if (tabId == state.activeBrowserTabId) {
      val tab = state.browserTabs.firstOrNull { it.id == tabId }
      webViewBridge.attachAndSync(webView, tab?.url, tab?.title, tab?.isLoading == true)
    }
  }

  fun unregisterTabWebView(tabId: String, webView: WebView) {
    webViewBridge.detach(webView)
    val existing = tabWebViews[tabId]?.get()
    if (existing == null || existing === webView) {
      tabWebViews.remove(tabId)
    }
  }

  fun toggleAutoHideBrowserBars() {
    val next = !_uiState.value.autoHideBrowserBars
    _uiState.update {
      it.copy(
        autoHideBrowserBars = next,
        isBrowserBarsHidden = if (!next) false else it.isBrowserBarsHidden,
        snackbarMessage =
          if (next) "Auto-hide bars on scroll enabled"
          else "Auto-hide bars on scroll disabled",
      )
    }
    viewModelScope.launch { settingsRepository.saveAutoHideBrowserBars(next) }
  }

  fun setBrowserBarsHidden(hidden: Boolean) {
    if (hidden && _uiState.value.activeTab != MainTab.BROWSER) return
    if (_uiState.value.isBrowserBarsHidden == hidden) return
    _uiState.update { it.copy(isBrowserBarsHidden = hidden) }
  }

  fun selectBrowserTab(tabId: String) {
    var selectedTab: BrowserTabState? = null
    _uiState.update { cur ->
      val target = cur.browserTabs.firstOrNull { it.id == tabId } ?: return@update cur
      selectedTab = target
      cur.copy(
        activeBrowserTabId = target.id,
        browserUrl = target.url,
        addressBarText = target.addressBarText,
        pageTitle = target.title,
        canGoBack = target.canGoBack,
        canGoForward = target.canGoForward,
        isPageLoading = target.isLoading,
        isCloudflareActive = target.isCloudflareActive,
        isBrowserBarsHidden = false,
      )
    }
    val target = selectedTab ?: return
    tabWebViews[target.id]?.get()?.let { wv ->
      webViewBridge.attachAndSync(wv, target.url, target.title, target.isLoading)
    }
  }

  fun createNewBrowserTab(initialUrl: String? = null, switchToTab: Boolean = true) {
    val fallbackUrl =
      _uiState.value.startUrl.trim().takeIf { MangaUtils.isSafeHttpUrl(it) }
        ?: MangaConstants.DEFAULT_START_URL
    val cleanUrl =
      initialUrl?.trim()?.takeIf { MangaUtils.isSafeHttpUrl(it) } ?: fallbackUrl
    val nextTabNum = _uiState.value.browserTabs.size + 1
    val defaultDesktop = _uiState.value.desktopMode
    val newTab =
      BrowserTabState(
        id = "tab_${UUID.randomUUID()}",
        title = "Tab $nextTabNum",
        url = cleanUrl,
        addressBarText = cleanUrl,
        isLoading = true,
        isDesktopMode = defaultDesktop,
      )
    _uiState.update { cur ->
      if (switchToTab) {
        cur.copy(
          activeTab = MainTab.BROWSER,
          browserTabs = cur.browserTabs + newTab,
          activeBrowserTabId = newTab.id,
          browserUrl = cleanUrl,
          addressBarText = cleanUrl,
          pageTitle = newTab.title,
          canGoBack = false,
          canGoForward = false,
          isPageLoading = true,
          isCloudflareActive = false,
          isBrowserBarsHidden = false,
        )
      } else {
        cur.copy(
          browserTabs = cur.browserTabs + newTab,
          snackbarMessage = "Opened in background tab",
        )
      }
    }
  }

  fun openUrlInBackgroundTab(url: String) {
    val clean = url.trim()
    if (clean.isBlank()) return
    if (!MangaUtils.isSafeHttpUrl(clean)) {
      _uiState.update { it.copy(snackbarMessage = "Blocked unsafe or invalid URL") }
      return
    }
    createNewBrowserTab(clean, switchToTab = false)
  }

  fun resumeSeriesDownload(seriesName: String, sourceUrl: String) {
    val clean = sourceUrl.trim()
    if (!MangaUtils.isSafeHttpUrl(clean)) {
      _uiState.update {
        it.copy(snackbarMessage = "Add a valid Source URL in Edit Series to resume downloads")
      }
      return
    }
    openUrlInBrowser(clean, inNewTab = false)
    _uiState.update {
      it.copy(
        snackbarMessage = "Opened source for $seriesName — tap Scrape to resume missing chapters",
      )
    }
  }

  fun closeBrowserTab(tabId: String) {
    val current = _uiState.value
    if (current.browserTabs.size <= 1) {
      _uiState.update { it.copy(snackbarMessage = "At least one browser tab must remain open") }
      return
    }
    if (current.isRunning && current.scrapingTabId == tabId) {
      _uiState.update { it.copy(snackbarMessage = "Stop active scrape before closing this tab") }
      return
    }
    tabWebViews.remove(tabId)?.get()?.let { webViewBridge.detach(it) }
    var nextActiveTab: BrowserTabState? = null
    _uiState.update { cur ->
      val idx = cur.browserTabs.indexOfFirst { it.id == tabId }
      if (idx < 0) return@update cur
      val remaining = cur.browserTabs.filterNot { it.id == tabId }
      if (remaining.isEmpty()) return@update cur
      val nextActive =
        if (cur.activeBrowserTabId == tabId) {
          remaining.getOrNull((idx - 1).coerceAtLeast(0)) ?: remaining.first()
        } else {
          remaining.firstOrNull { it.id == cur.activeBrowserTabId } ?: remaining.first()
        }
      nextActiveTab = nextActive
      cur.copy(
        browserTabs = remaining,
        activeBrowserTabId = nextActive.id,
        browserUrl = nextActive.url,
        addressBarText = nextActive.addressBarText,
        pageTitle = nextActive.title,
        canGoBack = nextActive.canGoBack,
        canGoForward = nextActive.canGoForward,
        isPageLoading = nextActive.isLoading,
        isCloudflareActive = nextActive.isCloudflareActive,
        isBrowserBarsHidden = false,
      )
    }
    val nextTab = nextActiveTab
    if (nextTab != null) {
      tabWebViews[nextTab.id]?.get()?.let { wv ->
        webViewBridge.attachAndSync(wv, nextTab.url, nextTab.title, nextTab.isLoading)
      }
    }
  }

  fun onAddressBarChanged(text: String) {
    _uiState.update { cur ->
      val updatedTabs =
        cur.browserTabs.map { tab ->
          if (tab.id == cur.activeBrowserTabId) tab.copy(addressBarText = text) else tab
        }
      cur.copy(addressBarText = text, browserTabs = updatedTabs)
    }
  }

  fun navigateToAddressBar() {
    val raw = _uiState.value.addressBarText.trim()
    if (raw.isEmpty()) return
    val normalized =
      when {
        raw.startsWith("http://", ignoreCase = true) ||
          raw.startsWith("https://", ignoreCase = true) -> raw
        "." in raw && " " !in raw -> "https://$raw"
        else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
      }
    openUrlInBrowser(normalized)
  }

  fun openUrlInBrowser(url: String, inNewTab: Boolean = false) {
    val clean = url.trim()
    if (clean.isBlank()) return
    if (!MangaUtils.isSafeHttpUrl(clean)) {
      _uiState.update { it.copy(snackbarMessage = "Blocked unsafe or invalid URL") }
      return
    }
    if (inNewTab) {
      createNewBrowserTab(clean)
      return
    }
    viewModelScope.launch {
      val activeId = _uiState.value.activeBrowserTabId
      _uiState.update { cur ->
        val updatedTabs =
          cur.browserTabs.map { tab ->
            if (tab.id == activeId) tab.copy(url = clean, addressBarText = clean, isLoading = true)
            else tab
          }
        cur.copy(
          activeTab = MainTab.BROWSER,
          browserTabs = updatedTabs,
          browserUrl = clean,
          addressBarText = clean,
          isBrowserBarsHidden = false,
        )
      }
      loadUrlInTab(activeId, clean)
    }
  }

  private suspend fun loadUrlInTab(tabId: String, url: String) {
    if (!MangaUtils.isSafeHttpUrl(url)) return
    withContext(Dispatchers.Main) {
      val wv = tabWebViews[tabId]?.get()
      if (wv != null) {
        if (!_uiState.value.isRunning && tabId == _uiState.value.activeBrowserTabId) {
          webViewBridge.attachAndSync(wv, url, null, true)
        }
        wv.loadUrl(url)
      } else {
        webViewBridge.loadUrl(url)
      }
    }
  }

  fun openLoginPage() {
    val rawStart = _uiState.value.startUrl.trim().ifBlank { MangaConstants.DEFAULT_START_URL }
    val normalized =
      when {
        rawStart.startsWith("http://", ignoreCase = true) ||
          rawStart.startsWith("https://", ignoreCase = true) -> rawStart
        else -> "https://$rawStart"
      }
    if (!MangaUtils.isSafeHttpUrl(normalized)) {
      _uiState.update { it.copy(snackbarMessage = "Invalid Start URL; check Configuration") }
      return
    }
    openUrlInBrowser(normalized)
    appendLog(LogLevel.INFO, "Opened Start URL in the in-app browser: $normalized")
  }

  fun goBack() {
    val activeId = _uiState.value.activeBrowserTabId
    viewModelScope.launch {
      withContext(Dispatchers.Main) { tabWebViews[activeId]?.get()?.goBack() }
    }
  }

  fun goForward() {
    val activeId = _uiState.value.activeBrowserTabId
    viewModelScope.launch {
      withContext(Dispatchers.Main) { tabWebViews[activeId]?.get()?.goForward() }
    }
  }

  fun reloadPage() {
    val activeId = _uiState.value.activeBrowserTabId
    viewModelScope.launch {
      withContext(Dispatchers.Main) { tabWebViews[activeId]?.get()?.reload() }
    }
  }

  private suspend fun applyDesktopModeToTabWebView(
    tabId: String,
    desktop: Boolean,
    reloadIfLoaded: Boolean = true,
  ) {
    val ua = if (desktop) MangaConstants.DESKTOP_USER_AGENT else MangaConstants.MOBILE_USER_AGENT
    withContext(Dispatchers.Main) {
      tabWebViews[tabId]?.get()?.let { wv ->
        wv.settings.userAgentString = ua
        wv.settings.useWideViewPort = desktop
        wv.settings.loadWithOverviewMode = desktop
        if (reloadIfLoaded) {
          wv.reload()
        }
      }
    }
  }

  fun toggleDesktopMode() {
    val activeTab = activeBrowserTab() ?: return
    val targetTabId = activeTab.id
    val next = !activeTab.isDesktopMode
    viewModelScope.launch {
      _uiState.update { cur ->
        val updatedTabs =
          cur.browserTabs.map { tab ->
            if (tab.id == targetTabId) tab.copy(isDesktopMode = next) else tab
          }
        cur.copy(
          browserTabs = updatedTabs,
          snackbarMessage = if (next) "Desktop site enabled for this tab" else "Mobile site enabled for this tab",
        )
      }
      applyDesktopModeToTabWebView(tabId = targetTabId, desktop = next, reloadIfLoaded = true)
    }
  }

  fun toggleDefaultDesktopMode() {
    val next = !_uiState.value.desktopMode
    val ua = if (next) MangaConstants.DESKTOP_USER_AGENT else MangaConstants.MOBILE_USER_AGENT
    viewModelScope.launch {
      settingsRepository.saveDesktopMode(next)
      webViewBridge.setHelperDesktopMode(ua)
      _uiState.update {
        it.copy(
          desktopMode = next,
          snackbarMessage =
            if (next) "New tabs default to Desktop site"
            else "New tabs default to Mobile site",
        )
      }
    }
  }

  fun onWebViewStateChanged(
    tabId: String,
    url: String?,
    title: String?,
    canBack: Boolean,
    canForward: Boolean,
    loading: Boolean,
  ) {
    val currentState = _uiState.value
    val bridgeTabId = currentState.scrapingTabId ?: currentState.activeBrowserTabId
    val prevTab = currentState.browserTabs.firstOrNull { it.id == tabId }
    val prevLoading = prevTab?.isLoading == true

    if (tabId == bridgeTabId) {
      webViewBridge.updateNavigationState(url, title, loading)
    }

    val lowerTitle = (title ?: "").lowercase(Locale.US)
    val cf = "just a moment" in lowerTitle || "attention required" in lowerTitle

    _uiState.update { cur ->
      val updatedTabs =
        cur.browserTabs.map { tab ->
          if (tab.id != tabId) {
            tab
          } else {
            val newUrl = if (!url.isNullOrBlank()) url else tab.url
            val newTitle =
              title?.takeIf { it.isNotBlank() }
                ?: tab.title.ifBlank { "Tab" }
            tab.copy(
              url = newUrl,
              addressBarText =
                if (!url.isNullOrBlank() && url != tab.url) url else tab.addressBarText,
              title = newTitle,
              canGoBack = canBack,
              canGoForward = canForward,
              isLoading = loading,
              isCloudflareActive = cf,
            )
          }
        }
      if (cur.activeBrowserTabId == tabId) {
        val activeTab = updatedTabs.firstOrNull { it.id == tabId }
        cur.copy(
          browserTabs = updatedTabs,
          browserUrl = activeTab?.url ?: cur.browserUrl,
          addressBarText = activeTab?.addressBarText ?: cur.addressBarText,
          pageTitle = activeTab?.title ?: cur.pageTitle,
          canGoBack = canBack,
          canGoForward = canForward,
          isPageLoading = loading,
          isCloudflareActive = cf,
          isBrowserBarsHidden = if (!prevLoading && loading) false else cur.isBrowserBarsHidden,
        )
      } else {
        cur.copy(browserTabs = updatedTabs)
      }
    }

    if (prevLoading && !loading && !url.isNullOrBlank() && !cf) {
      recordHistoryVisit(url, title ?: "")
      if (tabId == bridgeTabId && !currentState.isRunning) {
        viewModelScope.launch { captureCurrentPageSeriesInfo(showFeedback = false) }
      }
    }
  }

  private fun recordHistoryVisit(url: String, title: String) {
    val cleanUrl = url.trim()
    if (!MangaUtils.isSafeHttpUrl(cleanUrl)) return
    if (cleanUrl == "about:blank" || cleanUrl == lastRecordedHistoryUrl) return
    lastRecordedHistoryUrl = cleanUrl
    val cleanTitle =
      title.trim().takeIf { it.isNotBlank() && !it.equals("about:blank", true) }
        ?: Uri.parse(cleanUrl).host.orEmpty().ifBlank { cleanUrl }
    viewModelScope.launch(Dispatchers.IO) {
      try {
        val latest = browserDao.getLatestHistoryOnce()
        if (latest?.url == cleanUrl && System.currentTimeMillis() - latest.visitedAtMillis < 15_000L) {
          return@launch
        }
        browserDao.insertHistory(
          BrowserHistoryEntity(
            url = cleanUrl,
            title = cleanTitle,
            visitedAtMillis = System.currentTimeMillis(),
          )
        )
        browserDao.trimOldHistory()
      } catch (_: Exception) {
      }
    }
  }

  fun toggleBookmark(urlOverride: String? = null, titleOverride: String? = null) {
    val active = activeBrowserTab()
    val rawUrl = (urlOverride ?: active?.url ?: _uiState.value.browserUrl).trim()
    if (!MangaUtils.isSafeHttpUrl(rawUrl)) {
      _uiState.update { it.copy(snackbarMessage = "Open a valid webpage to bookmark") }
      return
    }
    val exists = bookmarks.value.any { it.url == rawUrl }
    viewModelScope.launch {
      if (exists) {
        browserDao.deleteBookmarkByUrl(rawUrl)
        _uiState.update { it.copy(snackbarMessage = "Bookmark removed") }
      } else {
        val cleanTitle =
          (titleOverride ?: active?.title ?: _uiState.value.pageTitle)
            .trim()
            .ifBlank { Uri.parse(rawUrl).host ?: rawUrl }
        browserDao.upsertBookmark(
          BrowserBookmarkEntity(
            url = rawUrl,
            title = cleanTitle,
            createdAtMillis = System.currentTimeMillis(),
          )
        )
        _uiState.update { it.copy(snackbarMessage = "Bookmarked: ${cleanTitle.take(28)}") }
      }
    }
  }

  fun removeBookmark(url: String) {
    viewModelScope.launch {
      browserDao.deleteBookmarkByUrl(url)
      _uiState.update { it.copy(snackbarMessage = "Bookmark removed") }
    }
  }

  fun deleteHistoryEntry(id: Long) {
    viewModelScope.launch {
      browserDao.deleteHistoryById(id)
    }
  }

  fun clearHistory() {
    lastRecordedHistoryUrl = ""
    viewModelScope.launch {
      browserDao.clearAllHistory()
      _uiState.update { it.copy(snackbarMessage = "Browser history cleared") }
    }
  }

  private fun activeBrowserTab(): BrowserTabState? {
    val state = _uiState.value
    return state.browserTabs.firstOrNull { it.id == state.activeBrowserTabId }
      ?: state.browserTabs.firstOrNull()
  }

  fun captureCurrentPageSeriesInfo(showFeedback: Boolean = true) {
    viewModelScope.launch {
      try {
        val details = webViewBridge.readSeriesDetails() ?: run {
          if (showFeedback) {
            _uiState.update { it.copy(snackbarMessage = "Could not detect series info on this page") }
          }
          return@launch
        }
        // Only auto-save if we have at least synopsis, coverUrl, genres, or author (so login pages aren't saved)
        val hasRichDetails =
          !details.coverUrl.isNullOrBlank() ||
            details.synopsis.isNotBlank() ||
            details.genres.isNotEmpty() ||
            details.author.isNotBlank()
        if (!hasRichDetails) {
          if (showFeedback) {
            _uiState.update { it.copy(snackbarMessage = "Open a series overview page to capture cover & synopsis") }
          }
          return@launch
        }

        var coverPath: String? = null
        val coverUrl = details.coverUrl
        if (!coverUrl.isNullOrBlank()) {
          val referer = webViewBridge.getLiveUrl()
          val bytes = scraperEngine.downloadImageBytes(coverUrl, referer)
          if (bytes != null) {
            coverPath = metadataRepository.saveCoverBytes(details.seriesName, bytes)
          }
        }

        val saved =
          metadataRepository.saveSeriesMetadata(
            details.copy(
              coverPath = coverPath,
              fetchStatus = MetadataFetchStatus.FETCHED,
            ),
            overwriteNonEmpty = true,
          )

        if (showFeedback) {
          _uiState.update { it.copy(snackbarMessage = "Saved showcase info for ${saved.seriesName}") }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "captureCurrentPageSeriesInfo failed", t)
        if (showFeedback) {
          _uiState.update { it.copy(snackbarMessage = "Could not read series info: ${t.message ?: "error"}") }
        }
      }
    }
  }

  fun updateSeriesMetadata(originalSeriesName: String, meta: SeriesMetadata) {
    viewModelScope.launch {
      val saved = libraryRepository.renameSeries(originalSeriesName, meta)
      if (_selectedSeriesName.value == originalSeriesName) {
        _selectedSeriesName.value = saved.seriesName
      }
      if (originalSeriesName != saved.seriesName) {
        appendLog(LogLevel.SYSTEM, "Renamed series '$originalSeriesName' -> '${saved.seriesName}'")
      }
      _uiState.update { it.copy(snackbarMessage = "Updated ${saved.seriesName} details") }
    }
  }

  fun setReadingStatus(seriesName: String, status: ReadingStatus) {
    viewModelScope.launch {
      metadataRepository.updateReadingStatus(seriesName, status)
    }
  }

  fun setMainGenre(seriesName: String, mainGenre: String) {
    viewModelScope.launch {
      metadataRepository.updateMainGenre(seriesName, mainGenre)
      _uiState.update { it.copy(snackbarMessage = "Main genre set to $mainGenre") }
    }
  }

  fun saveUserReview(seriesName: String, review: String, rating: Int) {
    viewModelScope.launch {
      metadataRepository.updateUserReview(seriesName, review, rating)
      _uiState.update { it.copy(snackbarMessage = "Saved your review for $seriesName") }
    }
  }

  fun updateCoverFromUri(seriesName: String, imageUri: Uri) {
    viewModelScope.launch {
      var tooLarge = false
      val bytes =
        withContext(Dispatchers.IO) {
          try {
            getApplication<Application>().contentResolver.openInputStream(imageUri)?.use { input ->
              val buf = ByteArray(16 * 1024)
              val out = java.io.ByteArrayOutputStream()
              var total = 0
              while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_COVER_BYTES) {
                  tooLarge = true
                  return@use null
                }
                out.write(buf, 0, read)
              }
              out.toByteArray()
            }
          } catch (_: Exception) {
            null
          }
        }
      if (tooLarge) {
        _uiState.update { it.copy(snackbarMessage = "Selected cover image exceeds 12 MB limit") }
        return@launch
      }
      if (bytes == null || bytes.isEmpty()) {
        _uiState.update { it.copy(snackbarMessage = "Could not read selected image") }
        return@launch
      }
      val path = metadataRepository.saveCoverBytes(seriesName, bytes)
      if (path != null) {
        metadataRepository.updateCover(seriesName, path)
        _uiState.update { it.copy(snackbarMessage = "Updated cover for $seriesName") }
      } else {
        _uiState.update { it.copy(snackbarMessage = "Could not save cover image") }
      }
    }
  }

  fun updateCoverFromUrl(seriesName: String, imageUrl: String) {
    val cleanUrl = imageUrl.trim()
    if (!MangaUtils.isSafeHttpUrl(cleanUrl)) {
      _uiState.update { it.copy(snackbarMessage = "Enter a valid http(s) image URL") }
      return
    }
    viewModelScope.launch {
      _fetchingSeries.update { it + seriesName }
      try {
        val bytes =
          metadataFetcher.fetchCoverBytes(cleanUrl)
            ?: scraperEngine.downloadImageBytes(cleanUrl, cleanUrl)
        if (bytes == null) {
          _uiState.update { it.copy(snackbarMessage = "Failed to download cover image") }
          return@launch
        }
        val path = metadataRepository.saveCoverBytes(seriesName, bytes)
        if (path != null) {
          metadataRepository.updateCover(seriesName, path, coverUrl = cleanUrl)
          _uiState.update { it.copy(snackbarMessage = "Updated cover for $seriesName") }
        }
      } finally {
        _fetchingSeries.update { it - seriesName }
      }
    }
  }

  fun updateCoverFromChapterPage(
    seriesName: String,
    chapter: DownloadedChapter,
    entryName: String,
  ) {
    viewModelScope.launch {
      val bytes =
        cbzReaderCache.readEntryBytes(
          chapterId = chapter.id,
          uriString = chapter.uriString,
          entryName = entryName,
          storageManager = storageManager,
        )
      if (bytes == null) {
        _uiState.update { it.copy(snackbarMessage = "Could not extract page from chapter") }
        return@launch
      }
      val path = metadataRepository.saveCoverBytes(seriesName, bytes)
      if (path != null) {
        metadataRepository.updateCover(seriesName, path)
        _uiState.update { it.copy(snackbarMessage = "Cover set from ${chapter.chapterName}") }
      }
    }
  }

  suspend fun listChapterEntriesForCover(chapter: DownloadedChapter): List<String> {
    return cbzReaderCache.prepareChapterAndListEntries(
      chapterId = chapter.id,
      uriString = chapter.uriString,
      storageManager = storageManager,
      fileNameHint = chapter.fileName,
    )
  }

  fun ensureSeriesMetadataFromWeb(seriesName: String) {
    if (seriesName.isBlank() || seriesName.equals("Unknown", ignoreCase = true)) return
    val existing = metadataMap.value[seriesName]
    val needsLookup =
      existing == null ||
        (existing.fetchStatus != MetadataFetchStatus.UNAVAILABLE &&
          (existing.coverUrl.isNullOrBlank() ||
            existing.releaseDate.isBlank() ||
            existing.mainGenre.isBlank() ||
            existing.totalChapters.isBlank() ||
            existing.synopsis.isBlank()))
    if (!needsLookup || !autoFetchedThisSession.add(seriesName)) return
    fetchSeriesMetadataFromWeb(
      seriesName = seriesName,
      customQuery = null,
      sourceOption = MetadataSourceOption.AUTO,
      showFeedback = false,
      logToScraper = true,
    )
  }

  fun fetchAllMissingMetadata() {
    val groups = seriesGroups.value
    if (groups.isEmpty()) return
    viewModelScope.launch {
      try {
        var fetchedCount = 0
        for (group in groups) {
          val meta = group.metadata
          val missingAny =
            meta.coverUrl.isNullOrBlank() ||
              meta.releaseDate.isBlank() ||
              meta.mainGenre.isBlank() ||
              meta.totalChapters.isBlank() ||
              meta.synopsis.isBlank()
          if (missingAny) {
            val ok =
              fetchMetadataInternal(
                seriesName = group.seriesName,
                customQuery = null,
                sourceOption = MetadataSourceOption.AUTO,
                logToScraper = false,
              )
            if (ok) fetchedCount++
          }
        }
        _uiState.update {
          it.copy(
            snackbarMessage =
              if (fetchedCount > 0) "Updated cover & info for $fetchedCount series"
              else "All series info is up to date",
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "fetchAllMissingMetadata failed", t)
        _uiState.update { it.copy(snackbarMessage = "Info refresh hit an error (see Debug Report)") }
      }
    }
  }

  fun fetchSeriesMetadataFromWeb(
    seriesName: String,
    customQuery: String? = null,
    sourceOption: MetadataSourceOption = MetadataSourceOption.AUTO,
    showFeedback: Boolean = true,
    logToScraper: Boolean = false,
  ) {
    viewModelScope.launch {
      val ok =
        try {
          fetchMetadataInternal(
            seriesName = seriesName,
            customQuery = customQuery,
            sourceOption = sourceOption,
            logToScraper = logToScraper,
          )
        } catch (ce: CancellationException) {
          throw ce
        } catch (t: Throwable) {
          AppDiagnostics.record("ERROR", "fetchSeriesMetadataFromWeb crashed for '$seriesName'", t)
          false
        }
      if (showFeedback) {
        _uiState.update {
          it.copy(
            snackbarMessage =
              if (ok) "Fetched info & cover for $seriesName"
              else "No match found online for \"${customQuery?.ifBlank { seriesName } ?: seriesName}\"",
          )
        }
      }
    }
  }

  private suspend fun fetchMetadataInternal(
    seriesName: String,
    customQuery: String?,
    sourceOption: MetadataSourceOption,
    logToScraper: Boolean,
  ): Boolean {
    if (seriesName.isBlank()) return false
    _fetchingSeries.update { it + seriesName }
    return try {
      val fetched =
        metadataSemaphore.withPermit {
          metadataFetcher.searchSeries(
            seriesName = seriesName,
            queryOverride = customQuery,
            sourceOption = sourceOption,
          )
        }
      if (fetched == null) {
        metadataRepository.markMetadataFetchStatus(seriesName, MetadataFetchStatus.UNAVAILABLE)
        if (logToScraper) {
          appendLog(LogLevel.INFO, "Online lookup for \"$seriesName\" returned no match.")
        }
        return false
      }

      var coverPath: String? = null
      val coverUrl = fetched.coverUrl
      if (!coverUrl.isNullOrBlank()) {
        val bytes =
          metadataFetcher.fetchCoverBytes(coverUrl)
            ?: scraperEngine.downloadImageBytes(coverUrl, fetched.sourceUrl.ifBlank { coverUrl })
        if (bytes != null) {
          coverPath = metadataRepository.saveCoverBytes(seriesName, bytes)
        }
      }

      val saved =
        metadataRepository.saveSeriesMetadata(
          fetched.copy(
            coverPath = coverPath,
            fetchStatus = MetadataFetchStatus.FETCHED,
          ),
          overwriteNonEmpty = true,
        )

      if (logToScraper) {
        val summaryParts =
          buildList {
            if (saved.mainGenre.isNotBlank()) add(saved.mainGenre)
            if (saved.releaseDate.isNotBlank()) add(saved.releaseDate)
            if (saved.totalChapters.isNotBlank()) add("${saved.totalChapters} ch")
          }
        val detailNote = if (summaryParts.isNotEmpty()) " (${summaryParts.joinToString(" • ")})" else ""
        val src = saved.metadataSource.ifBlank { "Web" }
        appendLog(LogLevel.SUCCESS, "Fetched showcase info for \"$seriesName\" via $src$detailNote")
      }
      true
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      metadataRepository.markMetadataFetchStatus(seriesName, MetadataFetchStatus.UNAVAILABLE)
      AppDiagnostics.record("ERROR", "fetchMetadataInternal failed for '$seriesName'", t)
      if (logToScraper) {
        appendLog(LogLevel.WARNING, "Online lookup failed for \"$seriesName\": ${t.message ?: t.javaClass.simpleName}")
      }
      false
    } finally {
      _fetchingSeries.update { it - seriesName }
    }
  }

  suspend fun searchMetadataCandidates(
    seriesName: String,
    customQuery: String,
    sourceOption: MetadataSourceOption,
  ): List<MetadataCandidate> {
    return try {
      metadataFetcher.searchCandidates(
        seriesName = seriesName,
        queryOverride = customQuery,
        sourceOption = sourceOption,
      )
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Candidate search failed for '$seriesName'", t)
      emptyList()
    }
  }

  fun applyMetadataCandidate(
    originalSeriesName: String,
    candidate: MetadataCandidate,
    keepLocalTitle: Boolean = true,
  ) {
    viewModelScope.launch {
      _fetchingSeries.update { it + originalSeriesName }
      try {
        val targetName =
          if (keepLocalTitle) originalSeriesName
          else MangaUtils.sanitizeFilename(candidate.canonicalTitle).ifBlank { originalSeriesName }

        var coverPath: String? = null
        val coverUrl = candidate.metadata.coverUrl
        if (!coverUrl.isNullOrBlank()) {
          val bytes =
            metadataFetcher.fetchCoverBytes(coverUrl)
              ?: scraperEngine.downloadImageBytes(
                coverUrl,
                candidate.metadata.sourceUrl.ifBlank { coverUrl },
              )
          if (bytes != null) {
            coverPath = metadataRepository.saveCoverBytes(targetName, bytes)
          }
        }

        val readyMeta =
          candidate.metadata.copy(
            seriesName = targetName,
            coverPath = coverPath,
            fetchStatus = MetadataFetchStatus.FETCHED,
          )
        if (targetName != originalSeriesName) {
          val renamed = libraryRepository.renameSeries(originalSeriesName, readyMeta)
          if (_selectedSeriesName.value == originalSeriesName) {
            _selectedSeriesName.value = renamed.seriesName
          }
        } else {
          metadataRepository.saveSeriesMetadata(readyMeta, overwriteNonEmpty = true)
        }
        val srcLabel = candidate.metadata.metadataSource.ifBlank { "Web" }
        appendLog(
          LogLevel.SUCCESS,
          "Applied $srcLabel match '${candidate.canonicalTitle}' to '$targetName'",
        )
        _uiState.update { it.copy(snackbarMessage = "Applied $srcLabel info to $targetName") }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "applyMetadataCandidate failed for '$originalSeriesName'", t)
        _uiState.update { it.copy(snackbarMessage = "Could not apply match: ${t.message ?: "error"}") }
      } finally {
        _fetchingSeries.update { it - originalSeriesName }
      }
    }
  }

  fun updateEmail(value: String) {
    _uiState.update { it.copy(email = value) }
    viewModelScope.launch { settingsRepository.saveEmail(value.trim()) }
  }

  fun updatePassword(value: String) {
    _uiState.update { it.copy(password = value) }
    viewModelScope.launch { settingsRepository.savePassword(value) }
  }

  fun updateStartUrl(value: String) {
    _uiState.update { it.copy(startUrl = value) }
    viewModelScope.launch { settingsRepository.saveStartUrl(value.trim()) }
  }

  fun updateStopAfterChapter(value: String) {
    val filtered = value.filter { it.isDigit() || it == '.' }
    _uiState.update { it.copy(stopAfterChapter = filtered) }
    viewModelScope.launch { settingsRepository.saveStopAfterChapter(filtered.trim()) }
  }

  fun setAutoFetchOnFinish(enabled: Boolean) {
    _uiState.update { it.copy(autoFetchOnFinish = enabled) }
    viewModelScope.launch { settingsRepository.saveAutoFetchOnFinish(enabled) }
  }

  fun setCompressHighQuality(enabled: Boolean) {
    _uiState.update { it.copy(compressHighQuality = enabled) }
    viewModelScope.launch { settingsRepository.saveCompressHighQuality(enabled) }
  }

  fun setChapterSortOrder(order: ChapterSortOrder) {
    _chapterSortOrder.value = order
    _uiState.update { it.copy(chapterSortOrder = order) }
    viewModelScope.launch { settingsRepository.saveChapterSortOrder(order) }
  }

  fun autofillInBrowser() {
    val email = _uiState.value.email.trim()
    val pass = _uiState.value.password
    if (email.isBlank() || pass.isBlank()) {
      _uiState.update { it.copy(snackbarMessage = "Enter email and password first") }
      return
    }
    viewModelScope.launch {
      val activeId = _uiState.value.activeBrowserTabId
      _uiState.update { it.copy(activeTab = MainTab.BROWSER) }
      val ok = autofillInTabWebView(activeId, email, pass)
      if (ok) {
        appendLog(LogLevel.WARNING, "Credentials autofilled. Solve CAPTCHA and tap Sign In.")
        _uiState.update { it.copy(snackbarMessage = "Credentials filled — complete CAPTCHA to sign in") }
      } else {
        appendLog(LogLevel.WARNING, "Login fields (#email / #password) not found on this page.")
        _uiState.update { it.copy(snackbarMessage = "Open the login page first to autofill") }
      }
    }
  }

  private suspend fun autofillInTabWebView(tabId: String, email: String, password: String): Boolean {
    return withContext(Dispatchers.Main) {
      val wv = tabWebViews[tabId]?.get() ?: return@withContext false
      val url = wv.url ?: ""
      if (!MangaUtils.isHttpsUrl(url)) return@withContext false
      val res =
        withTimeoutOrNull(4_000L) {
          suspendCancellableCoroutine<String?> { cont ->
            wv.evaluateJavascript(MangaUtils.jsAutofillLogin(email, password)) { r ->
              if (cont.isActive) cont.resume(r)
            }
          }
        }
      res == "true"
    }
  }

  fun clearBrowserCookies() {
    CookieManager.getInstance().removeAllCookies {
      CookieManager.getInstance().flush()
      appendLog(LogLevel.SYSTEM, "Cleared browser cookies.")
      _uiState.update { it.copy(snackbarMessage = "Cookies cleared") }
    }
  }

  fun clearAllAppCaches() {
    viewModelScope.launch {
      webViewBridge.clearWebViewCaches()
      scraperEngine.trimNetworkCaches()
      metadataFetcher.trimNetworkCaches()
      val imageLoader = Coil.imageLoader(getApplication())
      imageLoader.memoryCache?.clear()
      withContext(Dispatchers.Main) {
        tabWebViews.values.forEach { ref ->
          try {
            ref.get()?.clearCache(true)
          } catch (_: Throwable) {
          }
        }
      }
      val freedReaderBytes = cbzReaderCache.clearAllCaches()
      var freedExtraBytes = 0L
      withContext(Dispatchers.IO) {
        try {
          val coilDir = imageLoader.diskCache?.directory?.toFile()
          if (coilDir != null && coilDir.exists()) {
            coilDir.walkTopDown().filter { it.isFile }.forEach { freedExtraBytes += it.length() }
          }
          imageLoader.diskCache?.clear()
        } catch (_: Throwable) {
        }
        if (!_uiState.value.isRunning) {
          val spoolDir = storageManager.scrapeSpoolDir()
          spoolDir.walkTopDown().filter { it.isFile }.forEach { freedExtraBytes += it.length() }
          spoolDir.listFiles()?.forEach { it.deleteRecursively() }
        }
      }
      val totalFreed = freedReaderBytes + freedExtraBytes
      val label =
        if (totalFreed > 0L) "Cleared caches (${MangaUtils.formatBytes(totalFreed)} freed)"
        else "Cleared WebView, cover & reader cache"
      appendLog(LogLevel.SYSTEM, label)
      _uiState.update { it.copy(snackbarMessage = label) }
    }
  }

  fun onSafFolderPicked(uri: Uri?) {
    if (uri == null) return
    val app = getApplication<Application>()
    try {
      val flags =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
      app.contentResolver.takePersistableUriPermission(uri, flags)
    } catch (e: Exception) {
      appendLog(LogLevel.WARNING, "Could not persist RW permission for output folder: ${e.message}")
    }
    val label = storageManager.resolveSafDisplayName(uri)
    val uriStr = uri.toString()
    _uiState.update { it.copy(outputTreeUri = uriStr, outputFolderLabel = label) }
    viewModelScope.launch {
      settingsRepository.saveOutputFolder(uriStr, label)
      appendLog(LogLevel.SYSTEM, "Output folder set to: $label ($uriStr)")
      refreshLibrary(showFeedback = true, focusLabel = label)
    }
  }

  fun resetToDefaultFolder() {
    _uiState.update {
      it.copy(outputTreeUri = null, outputFolderLabel = "Downloads/PanelRip (Default)")
    }
    viewModelScope.launch {
      settingsRepository.saveOutputFolder(null, "Downloads/PanelRip (Default)")
      appendLog(LogLevel.SYSTEM, "Output folder reset to Downloads/PanelRip.")
      refreshLibrary(showFeedback = true)
    }
  }

  fun addLibraryFolder(uri: Uri?) {
    if (uri == null) return
    val app = getApplication<Application>()
    var permGranted = false
    try {
      app.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
      )
      permGranted = true
    } catch (_: Exception) {
    }
    if (!permGranted) {
      try {
        app.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        permGranted = true
      } catch (e: Exception) {
        appendLog(
          LogLevel.WARNING,
          "Persistable read permission failed for $uri (${e.message ?: e.javaClass.simpleName}) — trying temporary access",
        )
      }
    }
    val label = storageManager.resolveSafDisplayName(uri)
    val uriStr = uri.toString()
    val updatedSet = _uiState.value.extraLibraryTreeUris + uriStr
    _uiState.update {
      it.copy(
        extraLibraryTreeUris = updatedSet,
        snackbarMessage = "Scanning CBZ/CBR/PDF files in $label...",
      )
    }
    viewModelScope.launch {
      settingsRepository.addExtraLibraryTreeUri(uriStr)
      appendLog(LogLevel.SYSTEM, "Added showcase folder: '$label' ($uriStr, persistedPerm=$permGranted)")
      refreshLibrary(showFeedback = true, focusLabel = label)
    }
  }

  fun removeLibraryFolder(uriString: String) {
    val updatedSet = _uiState.value.extraLibraryTreeUris - uriString
    _uiState.update { it.copy(extraLibraryTreeUris = updatedSet) }
    viewModelScope.launch {
      settingsRepository.removeExtraLibraryTreeUri(uriString)
      appendLog(LogLevel.SYSTEM, "Removed showcase folder: $uriString")
      _uiState.update { it.copy(snackbarMessage = "Removed folder from Showcase") }
      refreshLibrary(showFeedback = false)
    }
  }

  fun importCbzFiles(uris: List<Uri>) {
    if (uris.isEmpty()) return
    val app = getApplication<Application>()
    val validUris = mutableListOf<String>()
    uris.forEach { uri ->
      try {
        app.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      } catch (e: Exception) {
        appendLog(LogLevel.WARNING, "Persistable permission warning for $uri: ${e.message}")
      }
      validUris.add(uri.toString())
    }
    val updatedImported = _uiState.value.importedCbzUris + validUris
    _uiState.update { it.copy(importedCbzUris = updatedImported) }
    viewModelScope.launch {
      settingsRepository.addImportedCbzUris(validUris)
      appendLog(LogLevel.SYSTEM, "Imported ${validUris.size} comic URI(s) into Showcase.")
      refreshLibrary(showFeedback = true, focusLabel = "${validUris.size} selected file(s)")
    }
  }

  fun resolveFolderDisplayName(uriString: String): String {
    return try {
      storageManager.resolveSafDisplayName(Uri.parse(uriString))
    } catch (_: Exception) {
      "Library Folder"
    }
  }

  fun startScraping() {
    val activeTab = activeBrowserTab()
    val targetTabId = activeTab?.id ?: _uiState.value.activeBrowserTabId
    val targetWebView = tabWebViews[targetTabId]?.get()
    if (targetWebView != null) {
      webViewBridge.attachAndSync(
        targetWebView,
        activeTab?.url,
        activeTab?.title,
        activeTab?.isLoading == true,
      )
    }

    val candidateUrl =
      (activeTab?.url?.takeIf { MangaUtils.isSafeHttpUrl(it) }
        ?: webViewBridge.getCurrentUrl().takeIf { MangaUtils.isSafeHttpUrl(it) }
        ?: _uiState.value.browserUrl)
        .trim()

    if (!MangaUtils.isSafeHttpUrl(candidateUrl) || !MangagoParser.isMangagoUrl(candidateUrl)) {
      _uiState.update {
        it.copy(snackbarMessage = "Open a Mangago series or chapter in the Browser tab first")
      }
      return
    }

    val requestedTitle = MangagoParser.cleanDisplaySeriesName(activeTab?.title ?: _uiState.value.pageTitle, candidateUrl)

    // If a download is already active, inform the user and offer Stop & Start, Add to Queue, or Continue Current
    if (_uiState.value.isRunning) {
      val cur = _uiState.value
      _uiState.update {
        it.copy(
          activeJobConflictPrompt =
            ActiveJobConflictPrompt(
              activeSeriesTitle = cur.currentSeries.takeIf { s -> s.isNotBlank() && s != "Idle" } ?: "Current Series",
              activeChapter = cur.currentChapter,
              requestedSeriesTitle = requestedTitle,
              requestedUrl = candidateUrl,
            )
        )
      }
      return
    }

    launchHeadlessScrape(
      startUrl = candidateUrl,
      seriesDisplayHint = requestedTitle,
      stopAfterOverride = null,
    )
  }

  fun dismissActiveJobConflict() {
    _uiState.update { it.copy(activeJobConflictPrompt = null) }
  }

  fun enqueueRequestedSeries() {
    val prompt = _uiState.value.activeJobConflictPrompt ?: return
    val normalizedDesktopUrl = MangagoParser.toDesktopMangagoUrl(prompt.requestedUrl)
    val requestedSlug = MangagoParser.extractSeriesSlug(normalizedDesktopUrl)
    val existing = _uiState.value.queuedSeries
    val alreadyQueued =
      existing.any { item ->
        val itemSlug = MangagoParser.extractSeriesSlug(item.url)
        (requestedSlug != null && itemSlug == requestedSlug) ||
          item.url.equals(normalizedDesktopUrl, ignoreCase = true)
      }
    if (alreadyQueued) {
      _uiState.update {
        it.copy(
          activeJobConflictPrompt = null,
          snackbarMessage = "\"${prompt.requestedSeriesTitle}\" is already in the download queue",
        )
      }
      return
    }
    val entry =
      QueuedDownloadSeries(
        id = UUID.randomUUID().toString(),
        title = prompt.requestedSeriesTitle,
        url = normalizedDesktopUrl,
      )
    val nextCount = existing.size + 1
    _uiState.update {
      it.copy(
        activeJobConflictPrompt = null,
        queuedSeries = it.queuedSeries + entry,
        snackbarMessage = "Added \"${entry.title}\" to queue (#$nextCount)",
      )
    }
    appendLog(LogLevel.SYSTEM, "Queued \"${entry.title}\" for download after current series finishes (#$nextCount).")
  }

  fun removeQueuedSeries(id: String) {
    _uiState.update { cur ->
      cur.copy(queuedSeries = cur.queuedSeries.filterNot { it.id == id })
    }
  }

  fun stopCurrentAndStartRequestedSeries() {
    val prompt = _uiState.value.activeJobConflictPrompt ?: return
    _uiState.update { it.copy(activeJobConflictPrompt = null) }
    viewModelScope.launch {
      val previousJob = scrapeJob
      if (_uiState.value.isRunning) {
        userRequestedStopDuringRun = true
        scraperEngine.requestStop()
        duplicateDecisionDeferred?.cancel()
        duplicateDecisionDeferred = null
        _uiState.update {
          it.copy(
            isPaused = false,
            duplicateChapterPrompt = null,
            statusText = "Switching to ${prompt.requestedSeriesTitle}...",
          )
        }
        try {
          previousJob?.join()
        } catch (_: CancellationException) {
        }
      }
      launchHeadlessScrape(
        startUrl = prompt.requestedUrl,
        seriesDisplayHint = prompt.requestedSeriesTitle,
        stopAfterOverride = "",
      )
    }
  }

  private fun launchHeadlessScrape(
    startUrl: String,
    seriesDisplayHint: String,
    stopAfterOverride: String?,
  ) {
    if (_uiState.value.isRunning) return

    val app = getApplication<Application>()
    userRequestedStopDuringRun = false
    scrapeStartedAtMillis = System.currentTimeMillis()
    ScrapeNotificationCoordinator.cancelCompletionNotification(app)

    val activeParallelLimit = _uiState.value.parallelChapterLimit.coerceIn(1, MangaConstants.MAX_PARALLEL_CHAPTERS)
    val runMethodLabel = "Mangago Headless (${activeParallelLimit}x)"
    val desktopStartUrl = MangagoParser.toDesktopMangagoUrl(startUrl)

    var startedState: ScraperUiState? = null
    _uiState.update {
      it.copy(
        isRunning = true,
        isPaused = false,
        scrapingTabId = null, // Headless download never hijacks or locks any Browser tab
        activeDownloadSeriesUrl = desktopStartUrl,
        currentSeries = seriesDisplayHint.ifBlank { "Mangago" },
        currentChapter = "",
        progressCurrent = 0,
        progressTotal = 0,
        chaptersDone = 0,
        activePipelineSlots = emptyList(),
        scannedChapterNumbers = emptySet(),
        statusText = "Starting $runMethodLabel...",
      ).also { s -> startedState = s }
    }
    startedState?.let { pushNotificationSnapshot(it) }
    ScrapeForegroundService.start(app)
    appendLog(
      LogLevel.SYSTEM,
      "Started headless download for \"$seriesDisplayHint\" using $runMethodLabel (Browser untouched).",
    )

    scrapeJob =
      viewModelScope.launch {
        val treeUri = _uiState.value.outputTreeUri
        val stopAfter = (stopAfterOverride ?: _uiState.value.stopAfterChapter).trim()
        val compressHq = _uiState.value.compressHighQuality
        val reliabilityMode = ScrapeReliabilityMode.COMPLETE_FIRST
        val duplicatePolicy = _uiState.value.duplicateChapterPolicy
        var totalChaptersDone = 0
        var totalBytesDownloaded = 0L
        var totalElapsedMs = 0L
        var totalPanelsSaved = 0
        var totalFailedPanels = 0
        val allTouchedSeries = LinkedHashSet<String>()
        var lastSeriesBeforeFinish = seriesDisplayHint
        var wasStopped = false
        var stoppedByTargetChapter = false

        try {
          if (!userRequestedStopDuringRun) {
            val result =
              scraperEngine.runScrapeLoop(
                outputTreeUri = treeUri,
                stopAfterChapter = stopAfter,
                stopAfterChapterProvider = {
                  if (stopAfterOverride != null) stopAfterOverride.trim()
                  else _uiState.value.stopAfterChapter.trim()
                },
                compressHighQuality = compressHq,
                reliabilityMode = reliabilityMode,
                duplicatePolicy = duplicatePolicy,
                parallelChapterLimit = activeParallelLimit,
                syncLatestChapterToBrowser = false,
                startUrlOverride = desktopStartUrl,
              )
            totalChaptersDone += result.chaptersDone
            totalBytesDownloaded += result.totalBytes
            totalElapsedMs = result.totalElapsedMs
            totalPanelsSaved += result.totalPanelsSaved
            totalFailedPanels += result.totalFailedPanels
            allTouchedSeries += result.touchedSeries
            lastSeriesBeforeFinish = _uiState.value.currentSeries.takeIf { it.isNotBlank() && it != "Idle" } ?: seriesDisplayHint
            stoppedByTargetChapter = result.reachedStopChapter
            wasStopped =
              userRequestedStopDuringRun || scraperEngine.wasStopRequested() || scrapeJob?.isCancelled == true
            if (
              MangaUtils.isLikelySeriesOverviewUrl(desktopStartUrl) &&
                allTouchedSeries.size == 1
            ) {
              metadataRepository.saveSeriesSourceUrlIfNeeded(allTouchedSeries.first(), desktopStartUrl)
            }
          } else {
            wasStopped = true
          }
        } finally {
          val liveStopTarget = (stopAfterOverride ?: _uiState.value.stopAfterChapter).trim().ifBlank { stopAfter }
          val panelsPerSecSuffix =
            if (totalPanelsSaved > 0 && totalElapsedMs > 0L) {
              val pps = String.format(Locale.US, "%.1f panels/s", (totalPanelsSaved * 1000.0) / totalElapsedMs)
              " • $pps"
            } else {
              ""
            }
          val timingSuffix =
            if (totalChaptersDone > 0 && totalElapsedMs > 0L) {
              val dur = MangaUtils.formatDuration(totalElapsedMs)
              if (totalBytesDownloaded > 0L) {
                " • $dur$panelsPerSecSuffix • avg ${MangaUtils.formatSpeed(totalBytesDownloaded, totalElapsedMs)}"
              } else {
                " • $dur$panelsPerSecSuffix"
              }
            } else {
              ""
            }
          val msg =
            when {
              stoppedByTargetChapter && liveStopTarget.isNotEmpty() ->
                "Stopped after Chapter $liveStopTarget ($totalChaptersDone chapter(s) saved$timingSuffix)."
              wasStopped ->
                "Stopped. $totalChaptersDone chapter(s) processed$timingSuffix."
              else ->
                "Finished. $totalChaptersDone chapter(s) processed$timingSuffix."
            }
          appendLog(LogLevel.SYSTEM, msg)
          val recordedBenchmark =
            if (totalChaptersDone > 0 || totalFailedPanels > 0) {
              val seriesLabel =
                when {
                  allTouchedSeries.size == 1 -> allTouchedSeries.first()
                  allTouchedSeries.size > 1 -> "${allTouchedSeries.first()} (+${allTouchedSeries.size - 1})"
                  else -> lastSeriesBeforeFinish.ifBlank { "Series" }
                }
              val stamp = timeFormatter.get()?.format(Date()) ?: ""
              DownloadRunBenchmark(
                id = System.currentTimeMillis(),
                completedAt = stamp,
                methodLabel = runMethodLabel,
                reliabilityLabel = "Strict Complete-Only",
                seriesLabel = seriesLabel,
                chaptersSaved = totalChaptersDone,
                panelsSaved = totalPanelsSaved,
                failedPanels = totalFailedPanels,
                totalBytes = totalBytesDownloaded,
                elapsedMs = totalElapsedMs.coerceAtLeast(1L),
                stoppedEarly = wasStopped && !stoppedByTargetChapter,
              )
            } else {
              null
            }

          var nextQueued: QueuedDownloadSeries? = null
          var finishedState: ScraperUiState? = null
          _uiState.update { cur ->
            val updatedBenchmarks =
              if (recordedBenchmark != null) {
                (listOf(recordedBenchmark) + cur.downloadBenchmarks).take(20)
              } else {
                cur.downloadBenchmarks
              }
            val remainingQueue =
              if (!wasStopped && cur.queuedSeries.isNotEmpty()) {
                nextQueued = cur.queuedSeries.first()
                cur.queuedSeries.drop(1)
              } else {
                cur.queuedSeries
              }
            cur.copy(
              isRunning = false,
              isPaused = false,
              scrapingTabId = null,
              activeDownloadSeriesUrl = "",
              isCloudflareActive = false,
              activePipelineSlots = emptyList(),
              scannedChapterNumbers = emptySet(),
              downloadBenchmarks = updatedBenchmarks,
              queuedSeries = remainingQueue,
              statusText = msg,
              currentSeries = "Idle",
              currentChapter = "",
              snackbarMessage = if (nextQueued != null) "Starting next queued series: ${nextQueued!!.title}" else msg,
            ).also { s -> finishedState = s }
          }
          finishedState?.let { pushNotificationSnapshot(it) }
          if (nextQueued == null) {
            ScrapeForegroundService.finish(app)
            val seriesHint = allTouchedSeries.firstOrNull() ?: lastSeriesBeforeFinish
            val elapsedForNotif =
              if (totalElapsedMs > 0L) MangaUtils.formatDuration(totalElapsedMs) else null
            ScrapeNotificationCoordinator.postCompletionNotification(
              context = app,
              chaptersDone = totalChaptersDone,
              wasStopped = wasStopped,
              seriesHint = seriesHint,
              elapsedSummary = elapsedForNotif,
            )
          }
          if (allTouchedSeries.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
              val allCached = chapters.value
              allTouchedSeries.forEach { series ->
                val existingMeta = metadataMap.value[series]
                val existingCoverExists =
                  existingMeta?.coverPath?.let { java.io.File(it).exists() } == true
                if (!existingCoverExists) {
                  val seriesChapters = allCached.filter { it.seriesName == series }
                  if (seriesChapters.isNotEmpty()) {
                    val firstSorted = sortChapters(seriesChapters, ChapterSortOrder.ALPHABETICAL).first()
                    metadataRepository.ensureCoverFromCbzIfMissing(series, firstSorted.uriString)
                  }
                }
              }
            }
          }
          if (_uiState.value.autoFetchOnFinish && allTouchedSeries.isNotEmpty()) {
            appendLog(
              LogLevel.INFO,
              "Auto-fetching cover & info for ${allTouchedSeries.size} scraped series...",
            )
            allTouchedSeries.forEach { series ->
              ensureSeriesMetadataFromWeb(series)
            }
          }
          // Automatically start the next queued series when this run completed naturally
          nextQueued?.let { queued ->
            viewModelScope.launch {
              delay(200L)
              launchHeadlessScrape(
                startUrl = queued.url,
                seriesDisplayHint = queued.title,
                stopAfterOverride = queued.stopAfterChapter,
              )
            }
          }
        }
      }
  }

  fun togglePause() {
    if (!_uiState.value.isRunning) return
    val nextPaused = !_uiState.value.isPaused
    scraperEngine.setPaused(nextPaused)
    var pausedState: ScraperUiState? = null
    _uiState.update {
      it.copy(
        isPaused = nextPaused,
        isCloudflareActive = if (!nextPaused) false else it.isCloudflareActive,
        statusText = if (nextPaused) "Paused" else "Resumed...",
      ).also { s -> pausedState = s }
    }
    pausedState?.let { pushNotificationSnapshot(it) }
    appendLog(LogLevel.SYSTEM, if (nextPaused) "Paused processing..." else "Resumed processing...")
  }

  fun stopScraping() {
    if (!_uiState.value.isRunning) return
    userRequestedStopDuringRun = true
    scraperEngine.requestStop()
    duplicateDecisionDeferred?.cancel()
    duplicateDecisionDeferred = null
    var stoppingState: ScraperUiState? = null
    _uiState.update {
      it.copy(
        isPaused = false,
        duplicateChapterPrompt = null,
        activeJobConflictPrompt = null,
        statusText = "Stopping...",
      ).also { s -> stoppingState = s }
    }
    stoppingState?.let { pushNotificationSnapshot(it) }
    appendLog(LogLevel.SYSTEM, "Stop requested...")
  }

  private fun pushNotificationSnapshot(state: ScraperUiState) {
    ScrapeNotificationCoordinator.update(
      ScrapeNotificationSnapshot(
        isRunning = state.isRunning,
        isPaused = state.isPaused,
        cloudflareActive = state.isCloudflareActive,
        series = state.currentSeries,
        chapter = state.currentChapter,
        statusText = state.statusText,
        progressCurrent = state.progressCurrent,
        progressTotal = state.progressTotal,
        chaptersDone = state.chaptersDone,
        startedAtMillis = scrapeStartedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
      )
    )
  }

  fun dismissCrashReport() {
    AppDiagnostics.clearLastCrashReport()
    _lastCrashReport.value = null
  }

  fun clearLogs() {
    _logs.value = emptyList()
  }

  fun exportLogsText(): String {
    return _logs.value.joinToString("\n") { "[${it.timestamp}] [${it.level}] ${it.message}" }
  }

  fun buildFullDiagnosticReport(): String {
    val benchSection =
      if (_uiState.value.downloadBenchmarks.isNotEmpty()) {
        exportBenchmarksText() + "\n\n"
      } else {
        ""
      }
    return benchSection + AppDiagnostics.buildFullDiagnosticReport(exportLogsText())
  }

  fun exportLogsToFolder() {
    viewModelScope.launch {
      val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
      val fileName = "ComicHub_Logs_$stamp.txt"
      val report = buildFullDiagnosticReport()
      val state = _uiState.value
      val res =
        storageManager.saveExportedLog(
          fileName = fileName,
          content = report,
          treeUriString = state.outputTreeUri,
        )
      if (res.success) {
        val baseLabel =
          if (state.outputTreeUri != null) state.outputFolderLabel else "Downloads/PanelRip"
        val msg = "Exported logs to $baseLabel/${StorageManager.EXPORT_APPLICATION_FOLDER}/$fileName"
        appendLog(LogLevel.SUCCESS, msg)
        _uiState.update { it.copy(snackbarMessage = msg) }
      } else {
        val err = res.error ?: "Could not save log file"
        appendLog(LogLevel.ERROR, "Log export failed: $err")
        _uiState.update { it.copy(snackbarMessage = "Log export failed: $err") }
      }
    }
  }

  fun exportApkToFolder() {
    viewModelScope.launch {
      val state = _uiState.value
      val res = storageManager.saveExportedApk(state.outputTreeUri)
      if (res.success) {
        val baseLabel =
          if (state.outputTreeUri != null) state.outputFolderLabel else "Downloads/PanelRip"
        val msg = "Exported APK to $baseLabel/${StorageManager.EXPORT_APPLICATION_FOLDER}/ComicHub.apk"
        appendLog(LogLevel.SUCCESS, msg)
        _uiState.update { it.copy(snackbarMessage = msg) }
      } else {
        val err = res.error ?: "Could not export APK file"
        appendLog(LogLevel.ERROR, "APK export failed: $err")
        _uiState.update { it.copy(snackbarMessage = "APK export failed: $err") }
      }
    }
  }

  fun refreshLibrary(showFeedback: Boolean = false, focusLabel: String? = null) {
    refreshLibraryJob?.cancel()
    refreshLibraryJob =
      viewModelScope.launch {
        _isLibraryLoading.value = true
        try {
          val state = _uiState.value
          val allTreeUris =
            buildList {
              state.outputTreeUri?.takeIf { it.isNotBlank() }?.let { add(it) }
              addAll(state.extraLibraryTreeUris)
            }
          val scanResult =
            storageManager.listDownloadedChaptersWithReport(allTreeUris, state.importedCbzUris)
          val scanned = scanResult.chapters
          val synced = libraryRepository.syncScannedChapters(scanned)
          val scannedSig =
            buildLibrarySourcesSignature(
              outputTreeUri = state.outputTreeUri,
              extraLibraryTreeUris = state.extraLibraryTreeUris,
              importedCbzUris = state.importedCbzUris,
            )
          settingsRepository.saveLastScannedSourcesSig(scannedSig)
          val seriesCount = synced.map { it.seriesName }.distinct().size
          _isLibraryLoading.value = false

          val formattedLines =
            buildList {
              scanResult.sourceLogs.forEach { log ->
                add(log.formatLine())
              }
              add(
                "Total synced to Room: ${synced.size} file(s) across $seriesCount series" +
                  if (scanResult.duplicatesMerged > 0) " (${scanResult.duplicatesMerged} duplicate(s) merged)"
                  else "",
              )
            }
          _lastScanLogs.value = formattedLines

          scanResult.sourceLogs.forEach { srcLog ->
            val level =
              when {
                srcLog.errors.isNotEmpty() -> LogLevel.WARNING
                srcLog.sourceLabel.startsWith("SAF[") && srcLog.cbzFound == 0 -> LogLevel.WARNING
                else -> LogLevel.INFO
              }
            appendLog(level, "[SCAN] ${srcLog.formatLine()}")
          }
          appendLog(
            LogLevel.SYSTEM,
            "[SCAN] Library synced: ${synced.size} comic file(s) across $seriesCount series.",
          )

          if (showFeedback) {
            val feedbackText =
              if (focusLabel != null) {
                val matchingLog =
                  scanResult.sourceLogs.lastOrNull {
                    it.sourceLabel.contains(focusLabel, ignoreCase = true)
                  }
                if (matchingLog != null && matchingLog.cbzFound == 0) {
                  "No CBZ/CBR/PDF found in $focusLabel (${matchingLog.directoriesVisited} folders, ${matchingLog.nonCbzSkipped} skipped — check Scan Log)"
                } else if (matchingLog != null) {
                  "Added $focusLabel: ${matchingLog.cbzFound} comic(s) • Total $seriesCount series"
                } else {
                  "Scanned $focusLabel: ${synced.size} file(s) across $seriesCount series"
                }
              } else {
                "Showcase synced: ${synced.size} file(s) across $seriesCount series"
              }
            _uiState.update { it.copy(snackbarMessage = feedbackText) }
          }

          val missingPageCount = synced.filter { it.pageCount <= 0 }
          if (missingPageCount.isNotEmpty()) {
            pageCountBackfillJob?.cancel()
            pageCountBackfillJob =
              viewModelScope.launch(Dispatchers.IO) {
                try {
                  for (chapter in missingPageCount) {
                    val count = storageManager.computeAndCachePageCount(chapter)
                    if (count > 0) {
                      libraryRepository.updateChapterPageCount(chapter.id, count)
                    }
                  }
                } catch (ce: CancellationException) {
                  throw ce
                } catch (t: Throwable) {
                  AppDiagnostics.record("WARNING", "Page count backfill failed", t)
                }
              }
          }

          // Ensure every newly scanned series has a local cover thumbnail, and only look up web
          // metadata if autoFetchOnFinish is enabled and the series hasn't already been checked.
          val shouldAutoFetchMeta = _uiState.value.autoFetchOnFinish
          synced.groupBy { it.seriesName }.forEach { (series, seriesChapters) ->
            val existingMeta = metadataMap.value[series]
            val existingCoverExists =
              existingMeta?.coverPath?.let { java.io.File(it).exists() } == true
            if (!existingCoverExists && seriesChapters.isNotEmpty()) {
              val firstSorted = sortChapters(seriesChapters, ChapterSortOrder.ALPHABETICAL).first()
              metadataRepository.ensureCoverFromCbzIfMissing(series, firstSorted.uriString)
            }
            if (
              shouldAutoFetchMeta &&
                existingMeta?.fetchStatus != MetadataFetchStatus.FETCHED &&
                existingMeta?.fetchStatus != MetadataFetchStatus.UNAVAILABLE
            ) {
              ensureSeriesMetadataFromWeb(series)
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (t: Throwable) {
          AppDiagnostics.record("ERROR", "refreshLibrary failed", t)
          appendLog(LogLevel.ERROR, "[SCAN] Library scan crashed: ${t.message ?: t.javaClass.simpleName}")
          if (showFeedback) {
            _uiState.update { it.copy(snackbarMessage = "Folder scan failed: ${t.message ?: "error"}") }
          }
        } finally {
          _isLibraryLoading.value = false
        }
      }
  }

  fun deleteChapter(chapter: DownloadedChapter) {
    viewModelScope.launch {
      val ok = libraryRepository.deleteChapter(chapter)
      if (ok) {
        cbzReaderCache.evictChapterCache(chapter.id)
        if (chapter.uriString in _uiState.value.importedCbzUris) {
          val remainingImported = _uiState.value.importedCbzUris - chapter.uriString
          settingsRepository.removeImportedCbzUris(listOf(chapter.uriString))
          _uiState.update { it.copy(importedCbzUris = remainingImported) }
          settingsRepository.saveLastScannedSourcesSig(
            buildLibrarySourcesSignature(
              outputTreeUri = _uiState.value.outputTreeUri,
              extraLibraryTreeUris = _uiState.value.extraLibraryTreeUris,
              importedCbzUris = remainingImported,
            )
          )
        }
        _uiState.update { it.copy(snackbarMessage = "Deleted ${chapter.fileName}") }
      } else {
        _uiState.update { it.copy(snackbarMessage = "Could not delete ${chapter.fileName}") }
      }
    }
  }

  fun deleteSeries(seriesName: String) {
    viewModelScope.launch {
      val targetChapters = chapters.value.filter { it.seriesName == seriesName }
      if (_readerChapter.value?.seriesName == seriesName) {
        closeCbzReader()
      }
      if (_selectedSeriesName.value == seriesName) {
        _selectedSeriesName.value = null
      }
      autoFetchedThisSession.remove(seriesName)

      val importedToRemove =
        targetChapters.map { it.uriString }.filter { it in _uiState.value.importedCbzUris }
      if (importedToRemove.isNotEmpty()) {
        settingsRepository.removeImportedCbzUris(importedToRemove)
        val remainingImported = _uiState.value.importedCbzUris - importedToRemove.toSet()
        _uiState.update { it.copy(importedCbzUris = remainingImported) }
        settingsRepository.saveLastScannedSourcesSig(
          buildLibrarySourcesSignature(
            outputTreeUri = _uiState.value.outputTreeUri,
            extraLibraryTreeUris = _uiState.value.extraLibraryTreeUris,
            importedCbzUris = remainingImported,
          )
        )
      }

      val (deletedCount, failedCount) = libraryRepository.deleteSeries(seriesName, targetChapters)
      metadataRepository.deleteSeriesMetadataAndCovers(
        seriesName = seriesName,
        chapterIds = targetChapters.map { it.id },
      )
      targetChapters.forEach { ch ->
        sessionCompletedChapters.remove(ch.id)
        cbzReaderCache.evictChapterCache(ch.id)
      }

      val msg =
        if (failedCount == 0) {
          "Deleted \"$seriesName\" ($deletedCount chapter file(s))"
        } else {
          "Removed \"$seriesName\" ($deletedCount deleted, $failedCount external left on device)"
        }
      _uiState.update { it.copy(snackbarMessage = msg) }
      appendLog(LogLevel.SYSTEM, msg)
    }
  }

  fun openCbzReader(chapter: DownloadedChapter) {
    viewModelScope.launch {
      try {
        AppDiagnostics.record("READER", "Opening ${chapter.seriesName} - ${chapter.chapterName}")
        val entries =
          cbzReaderCache.prepareChapterAndListEntries(
            chapterId = chapter.id,
            uriString = chapter.uriString,
            storageManager = storageManager,
            fileNameHint = chapter.fileName,
          )
        if (entries.isEmpty()) {
          _uiState.update { it.copy(snackbarMessage = "No readable pages in ${chapter.fileName}") }
          return@launch
        }
        val currentMeta = metadataMap.value[chapter.seriesName]
        if (currentMeta == null || currentMeta.readingStatus == ReadingStatus.PLAN_TO_READ) {
          setReadingStatus(chapter.seriesName, ReadingStatus.READING)
        }

        val initialPg = resolveInitialReaderPage(progressMap.value[chapter.id], entries.size)
        val anchorIdx = (initialPg - 1).coerceIn(0, entries.lastIndex)
        cbzReaderCache.preindexWindowAspectRatiosSync(
          chapterId = chapter.id,
          uriString = chapter.uriString,
          entries = entries,
          anchorIndex = anchorIdx,
        )
        cbzReaderCache.preindexChapterAspectRatios(
          chapterId = chapter.id,
          uriString = chapter.uriString,
          entries = entries,
          anchorIndex = anchorIdx,
        )
        cbzReaderCache.prewarmInitialWindow(
          chapterId = chapter.id,
          uriString = chapter.uriString,
          entries = entries,
          anchorIndex = anchorIdx,
          storageManager = storageManager,
        )

        _readerChapter.value = chapter
        _readerEntries.value = entries

        // Record opening immediately so "Recently Read" updates right away
        saveChapterReadProgress(chapter, initialPg, entries.size)

        val (_, nextChapter) = getAdjacentChapters(chapter)
        if (nextChapter != null) {
          cbzReaderCache.prewarmChapter(
            chapterId = nextChapter.id,
            uriString = nextChapter.uriString,
            storageManager = storageManager,
            fileNameHint = nextChapter.fileName,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "openCbzReader failed for ${chapter.fileName}", t)
        _uiState.update { it.copy(snackbarMessage = "Could not open ${chapter.fileName}") }
      }
    }
  }

  fun closeCbzReader() {
    pendingProgressToFlush?.let { prog ->
      pendingProgressToFlush = null
      saveProgressJob?.cancel()
      viewModelScope.launch { metadataRepository.saveChapterProgress(prog) }
    }
    _readerChapter.value = null
    _readerEntries.value = emptyList()
  }

  fun markChapterCompleted(chapter: DownloadedChapter, totalPagesOverride: Int = 0) {
    val resolvedTotal =
      totalPagesOverride.takeIf { it > 0 }
        ?: _readerEntries.value.size.takeIf { it > 0 && _readerChapter.value?.id == chapter.id }
        ?: chapter.pageCount.coerceAtLeast(1)
    sessionCompletedChapters.add(chapter.id)
    if (pendingProgressToFlush?.chapterId == chapter.id) {
      pendingProgressToFlush = null
      saveProgressJob?.cancel()
    }
    val completedProgress =
      ChapterProgress(
        chapterId = chapter.id,
        lastPage = resolvedTotal,
        totalPages = resolvedTotal,
        isCompleted = true,
      )
    viewModelScope.launch {
      metadataRepository.saveChapterProgress(completedProgress)
    }
  }

  fun saveChapterReadProgress(chapter: DownloadedChapter, currentPage: Int, totalPages: Int) {
    if (totalPages <= 0) return
    val prev = progressMap.value[chapter.id]
    val isDone =
      (prev?.isCompleted == true) ||
        (chapter.id in sessionCompletedChapters) ||
        currentPage >= totalPages
    if (isDone) {
      sessionCompletedChapters.add(chapter.id)
    }
    val clampedPage =
      if (chapter.id in sessionCompletedChapters && isDone && prev?.lastPage == totalPages) {
        totalPages
      } else {
        currentPage.coerceIn(1, totalPages)
      }
    if (prev != null && prev.lastPage == clampedPage && prev.isCompleted == isDone && prev.lastReadMillis > 0L) {
      return
    }
    val progress =
      ChapterProgress(
        chapterId = chapter.id,
        lastPage = clampedPage,
        totalPages = totalPages,
        isCompleted = isDone,
      )
    pendingProgressToFlush = progress
    saveProgressJob?.cancel()
    saveProgressJob =
      viewModelScope.launch {
        delay(250)
        pendingProgressToFlush = null
        metadataRepository.saveChapterProgress(progress)
      }
  }

  fun getAdjacentChapters(current: DownloadedChapter): Pair<DownloadedChapter?, DownloadedChapter?> {
    val group = seriesGroups.value.firstOrNull { it.seriesName == current.seriesName } ?: return null to null
    val idx = group.chapters.indexOfFirst { it.id == current.id }
    if (idx < 0) return null to null
    val prev = group.chapters.getOrNull(idx - 1)
    val next = group.chapters.getOrNull(idx + 1)
    return prev to next
  }

  fun openNextChapterInReader() {
    val cur = _readerChapter.value ?: return
    val totalPages = _readerEntries.value.size
    markChapterCompleted(cur, totalPages)
    val (_, next) = getAdjacentChapters(cur)
    if (next != null) {
      openCbzReader(next)
    }
  }

  fun openPrevChapterInReader() {
    val cur = _readerChapter.value ?: return
    val (prev, _) = getAdjacentChapters(cur)
    if (prev != null) {
      openCbzReader(prev)
    }
  }

  private fun appendLog(level: LogLevel, message: String) {
    AppDiagnostics.record(level.name, message)
    val stamp = timeFormatter.get()?.format(Date()) ?: ""
    val entry =
      LogEntry(
        id = logIdSeq.incrementAndGet(),
        timestamp = stamp,
        level = level,
        message = message,
      )
    _logs.update { current ->
      val updated = current + entry
      if (updated.size > 400) updated.takeLast(400) else updated
    }
  }

  override fun onCleared() {
    AppDiagnostics.unregisterMemoryTrimListener(networkTrimListener)
    ScrapeNotificationCoordinator.clearHandlers()
    scraperEngine.requestStop()
    scraperEngine.trimNetworkCaches()
    metadataFetcher.trimNetworkCaches()
    duplicateDecisionDeferred?.cancel()
    duplicateDecisionDeferred = null
    ScrapeForegroundService.finish(getApplication())
    scrapeJob?.cancel()
    saveProgressJob?.cancel()
    refreshLibraryJob?.cancel()
    pageCountBackfillJob?.cancel()
    cbzReaderCache.release()
    super.onCleared()
  }

  companion object {
    private val TOKEN_REGEX = Regex("\\d+|\\D+")
    private const val MAX_COVER_BYTES = 12 * 1024 * 1024

    fun resolveInitialReaderPage(progress: ChapterProgress?, totalPages: Int): Int {
      if (totalPages <= 0) return 1
      if (progress == null) return 1
      if (progress.isCompleted && progress.lastPage >= totalPages) return 1
      return progress.lastPage.coerceIn(1, totalPages)
    }

    fun computeRecentlyReadSeries(
      chapters: List<DownloadedChapter>,
      progressMap: Map<String, ChapterProgress>,
      metadataMap: Map<String, SeriesMetadata> = emptyMap(),
      sortOrder: ChapterSortOrder = ChapterSortOrder.ALPHABETICAL,
      limit: Int = 12,
    ): List<RecentlyReadSeries> {
      return chapters
        .groupBy { it.seriesName }
        .mapNotNull { (seriesName, seriesChapters) ->
          val sortedChapters = sortChapters(seriesChapters, sortOrder)
          var lastReadChapter: DownloadedChapter? = null
          var lastProg: ChapterProgress? = null
          for (ch in sortedChapters) {
            val prog = progressMap[ch.id] ?: continue
            if (prog.lastReadMillis > 0L && (lastProg == null || prog.lastReadMillis > lastProg.lastReadMillis)) {
              lastReadChapter = ch
              lastProg = prog
            }
          }
          val latestChapter = lastReadChapter ?: return@mapNotNull null
          val latestProg = lastProg ?: return@mapNotNull null
          val completedCount = sortedChapters.count { progressMap[it.id]?.isCompleted == true }
          val resumeChapter =
            if (latestProg.isCompleted) {
              val latestIndex = sortedChapters.indexOfFirst { it.id == latestChapter.id }
              val afterLatest =
                if (latestIndex >= 0) sortedChapters.drop(latestIndex + 1) else sortedChapters
              afterLatest.firstOrNull { progressMap[it.id]?.isCompleted != true }
                ?: sortedChapters.firstOrNull { progressMap[it.id]?.isCompleted != true }
                ?: latestChapter
            } else {
              latestChapter
            }
          RecentlyReadSeries(
            seriesName = seriesName,
            lastReadChapter = latestChapter,
            resumeChapter = resumeChapter,
            lastChapterProgress = latestProg,
            coverPath = metadataMap[seriesName]?.coverPath,
            completedChapters = completedCount,
            totalChapters = sortedChapters.size,
            lastReadMillis = latestProg.lastReadMillis,
          )
        }
        .sortedByDescending { it.lastReadMillis }
        .take(limit)
    }

    fun computeRecentlyReadChapters(
      chapters: List<DownloadedChapter>,
      progressMap: Map<String, ChapterProgress>,
      metadataMap: Map<String, SeriesMetadata> = emptyMap(),
      limit: Int = 12,
    ): List<RecentlyReadChapter> {
      return chapters
        .mapNotNull { ch ->
          val prog = progressMap[ch.id] ?: return@mapNotNull null
          if (prog.lastReadMillis <= 0L) return@mapNotNull null
          RecentlyReadChapter(
            chapter = ch,
            progress = prog,
            coverPath = metadataMap[ch.seriesName]?.coverPath,
          )
        }
        .sortedByDescending { it.progress.lastReadMillis }
        .take(limit)
    }

    fun naturalAlphaCompare(a: String, b: String): Int {
      val cleanA = a.trim()
      val cleanB = b.trim()
      val tokensA = TOKEN_REGEX.findAll(cleanA).map { it.value }.toList()
      val tokensB = TOKEN_REGEX.findAll(cleanB).map { it.value }.toList()
      val count = minOf(tokensA.size, tokensB.size)
      for (i in 0 until count) {
        val ta = tokensA[i]
        val tb = tokensB[i]
        val numA = ta.toBigIntegerOrNull()
        val numB = tb.toBigIntegerOrNull()
        val cmp =
          when {
            numA != null && numB != null -> numA.compareTo(numB)
            else -> ta.compareTo(tb, ignoreCase = true)
          }
        if (cmp != 0) return cmp
      }
      return tokensA.size.compareTo(tokensB.size)
    }

    fun sortChapters(
      chapters: List<DownloadedChapter>,
      order: ChapterSortOrder = ChapterSortOrder.ALPHABETICAL,
    ): List<DownloadedChapter> {
      return when (order) {
        ChapterSortOrder.ALPHABETICAL ->
          chapters.sortedWith { a, b ->
            val nameCmp = naturalAlphaCompare(a.chapterName, b.chapterName)
            if (nameCmp != 0) nameCmp
            else {
              val timeCmp = a.lastModifiedMillis.compareTo(b.lastModifiedMillis)
              if (timeCmp != 0) timeCmp
              else naturalAlphaCompare(a.fileName, b.fileName)
            }
          }
        ChapterSortOrder.ALPHABETICAL_DESC ->
          chapters.sortedWith { a, b ->
            val nameCmp = naturalAlphaCompare(b.chapterName, a.chapterName)
            if (nameCmp != 0) nameCmp
            else {
              val timeCmp = b.lastModifiedMillis.compareTo(a.lastModifiedMillis)
              if (timeCmp != 0) timeCmp
              else naturalAlphaCompare(b.fileName, a.fileName)
            }
          }
        ChapterSortOrder.CHRONOLOGICAL_DESC ->
          chapters.sortedWith { a, b ->
            val timeCmp = b.lastModifiedMillis.compareTo(a.lastModifiedMillis)
            if (timeCmp != 0) timeCmp
            else naturalAlphaCompare(a.chapterName, b.chapterName)
          }
        ChapterSortOrder.CHRONOLOGICAL_ASC ->
          chapters.sortedWith { a, b ->
            val timeCmp = a.lastModifiedMillis.compareTo(b.lastModifiedMillis)
            if (timeCmp != 0) timeCmp
            else naturalAlphaCompare(a.chapterName, b.chapterName)
          }
      }
    }

    internal fun buildLibrarySourcesSignature(
      outputTreeUri: String?,
      extraLibraryTreeUris: Set<String>,
      importedCbzUris: Set<String>,
    ): String {
      val out = outputTreeUri?.trim().orEmpty()
      val extras =
        extraLibraryTreeUris
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .sorted()
          .joinToString(",")
      val imports =
        importedCbzUris
          .map { it.trim() }
          .filter { it.isNotEmpty() }
          .sorted()
          .joinToString(",")
      return "out=$out|extra=$extras|imp=$imports"
    }
  }
}
