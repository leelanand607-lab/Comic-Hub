package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.ActiveJobConflictPrompt
import com.example.model.DuplicateChapterPrompt
import com.example.model.DuplicateResolutionAction
import com.example.model.MainTab
import com.example.model.SeriesShowcaseGroup
import com.example.service.ScrapeNotificationCoordinator
import com.example.ui.BrowserScreen
import com.example.ui.CbzReaderOverlay
import com.example.ui.LibraryScreen
import com.example.ui.MainViewModel
import com.example.ui.ScraperScreen
import com.example.ui.SettingsScreen
import com.example.ui.rememberHelperWebView
import com.example.ui.rememberMultiTabWebViews
import com.example.ui.theme.ComicAccentRuleGradient
import com.example.ui.theme.ComicPrimaryButtonGradient
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.PanelRipTheme

class MainActivity : ComponentActivity() {
  private val pendingNotificationTab = mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    pendingNotificationTab.value = intent?.getStringExtra(ScrapeNotificationCoordinator.EXTRA_OPEN_TAB)
    enableEdgeToEdge()
    setContent {
      PanelRipApp(
        initialNotificationTab = pendingNotificationTab.value,
        onConsumedNotificationTab = { pendingNotificationTab.value = null },
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    pendingNotificationTab.value = intent.getStringExtra(ScrapeNotificationCoordinator.EXTRA_OPEN_TAB)
  }
}

@Composable
fun PanelRipApp(
  initialNotificationTab: String? = null,
  onConsumedNotificationTab: () -> Unit = {},
  viewModel: MainViewModel = viewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val logs by viewModel.logs.collectAsStateWithLifecycle()
  val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
  val history by viewModel.history.collectAsStateWithLifecycle()
  val seriesGroups by viewModel.seriesGroups.collectAsStateWithLifecycle()
  val recentlyReadSeries by viewModel.recentlyReadSeries.collectAsStateWithLifecycle()
  val selectedSeriesName by viewModel.selectedSeriesName.collectAsStateWithLifecycle()
  val progressMap by viewModel.progressMap.collectAsStateWithLifecycle()
  val fetchingSeries by viewModel.fetchingSeries.collectAsStateWithLifecycle()
  val allLibraryGenres by viewModel.allLibraryGenres.collectAsStateWithLifecycle()
  val isLibraryLoading by viewModel.isLibraryLoading.collectAsStateWithLifecycle()
  val isReaderOpen by viewModel.readerChapter.collectAsStateWithLifecycle()
  val lastCrashReport by viewModel.lastCrashReport.collectAsStateWithLifecycle()
  val lastScanLogs by viewModel.lastScanLogs.collectAsStateWithLifecycle()

  val snackbarHostState = remember { SnackbarHostState() }
  val localView = LocalView.current
  var pendingCoverSeries by remember { mutableStateOf<String?>(null) }
  var longPressedLinkUrl by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(uiState.hideStatusBar) {
    val window = (localView.context as? Activity)?.window ?: return@LaunchedEffect
    val controller = WindowCompat.getInsetsController(window, localView)
    controller.systemBarsBehavior =
      WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (uiState.hideStatusBar) {
      controller.hide(WindowInsetsCompat.Type.statusBars())
    } else {
      controller.show(WindowInsetsCompat.Type.statusBars())
    }
  }

  LaunchedEffect(uiState.snackbarMessage) {
    val msg = uiState.snackbarMessage ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(msg)
    viewModel.clearSnackbar()
  }

  val folderPickerLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocumentTree()) { uri ->
      viewModel.onSafFolderPicked(uri)
    }

  val libraryFolderPickerLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocumentTree()) { uri ->
      viewModel.addLibraryFolder(uri)
    }

  val cbzImportLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      viewModel.importCbzFiles(uris)
    }

  val coverPickerLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.PickVisualMedia()) { uri ->
      val targetSeries = pendingCoverSeries
      pendingCoverSeries = null
      if (uri != null && targetSeries != null) {
        viewModel.updateCoverFromUri(targetSeries, uri)
      }
    }

  var notificationPermCheckNonce by remember { mutableStateOf(0) }
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        notificationPermCheckNonce++
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(contract = ActivityResultContracts.RequestPermission()) {
      notificationPermCheckNonce++
    }

  val context = localView.context
  val startScrapingWithNotifPermission: () -> Unit = {
    if (
      Build.VERSION.SDK_INT >= 33 &&
        !ScrapeNotificationCoordinator.hasNotificationPermission(context)
    ) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    viewModel.startScraping()
  }

  val openBatteryOptimizationSettings: () -> Unit = {
    val appDetailsIntent =
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
      }
    val batteryListIntent =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
      } else {
        appDetailsIntent
      }
    try {
      context.startActivity(batteryListIntent)
    } catch (_: Throwable) {
      try {
        context.startActivity(appDetailsIntent)
      } catch (_: Throwable) {
      }
    }
  }

  val openLiveAlertSettings: () -> Unit = {
    if (
      Build.VERSION.SDK_INT >= 33 &&
        !ScrapeNotificationCoordinator.hasNotificationPermission(context)
    ) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else if (Build.VERSION.SDK_INT >= 36) {
      val intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
          putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
      try {
        context.startActivity(intent)
      } catch (_: Throwable) {
        val fallback =
          Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
          }
        context.startActivity(fallback)
      }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
          putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
      context.startActivity(intent)
    } else {
      val intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = Uri.fromParts("package", context.packageName, null)
        }
      context.startActivity(intent)
    }
  }

  LaunchedEffect(initialNotificationTab) {
    val tab = initialNotificationTab ?: return@LaunchedEffect
    viewModel.handleNotificationTabIntent(tab)
    onConsumedNotificationTab()
  }

  var hasMountedBrowser by remember { mutableStateOf(false) }
  val needsBrowserWebViews = uiState.activeTab != MainTab.LIBRARY || uiState.isRunning
  LaunchedEffect(needsBrowserWebViews) {
    if (needsBrowserWebViews) hasMountedBrowser = true
  }
  val mountBrowser = hasMountedBrowser || needsBrowserWebViews

  if (!uiState.isSettingsOpen && uiState.activeTab != MainTab.LIBRARY && isReaderOpen == null && selectedSeriesName == null) {
    BackHandler { viewModel.selectTab(MainTab.LIBRARY) }
  }

  val scaffoldInsets =
    if (uiState.hideStatusBar) {
      WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    } else {
      WindowInsets.safeDrawing
    }

  PanelRipTheme(themeMode = uiState.themeMode) {
  Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    Scaffold(
      containerColor = MaterialTheme.colorScheme.background,
      contentWindowInsets = scaffoldInsets,
      snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
      Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (mountBrowser) {
              val tabWebViews =
                rememberMultiTabWebViews(
                  webViewBridge = viewModel.webViewBridge,
                  tabs = uiState.browserTabs,
                  desktopMode = uiState.desktopMode,
                  onRegisterTabWebView = viewModel::registerTabWebView,
                  onUnregisterTabWebView = viewModel::unregisterTabWebView,
                  onScrollHideChanged = viewModel::setBrowserBarsHidden,
                  onLinkLongPressed = { url -> longPressedLinkUrl = url },
                  onStateChanged = viewModel::onWebViewStateChanged,
                )

              val helperWebView =
                rememberHelperWebView(
                  webViewBridge = viewModel.webViewBridge,
                  desktopMode = uiState.desktopMode,
                )

              BrowserScreen(
                tabWebViews = tabWebViews,
                helperWebView = helperWebView,
                uiState = uiState,
                bookmarks = bookmarks,
                history = history,
                isVisible = uiState.activeTab == MainTab.BROWSER && isReaderOpen == null && !uiState.isSettingsOpen,
                onAddressBarChanged = viewModel::onAddressBarChanged,
                onNavigateToAddress = viewModel::navigateToAddressBar,
                onBack = viewModel::goBack,
                onForward = viewModel::goForward,
                onReload = viewModel::reloadPage,
                onHomeLogin = viewModel::openLoginPage,
                onAutofill = viewModel::autofillInBrowser,
                onToggleDesktopMode = viewModel::toggleDesktopMode,
                onToggleHideStatusBar = viewModel::toggleHideStatusBar,
                onToggleAutoHideBrowserBars = viewModel::toggleAutoHideBrowserBars,
                onSaveSeriesInfo = { viewModel.captureCurrentPageSeriesInfo(showFeedback = true) },
                onClearCookies = viewModel::clearBrowserCookies,
                onSelectBrowserTab = viewModel::selectBrowserTab,
                onNewBrowserTab = { viewModel.createNewBrowserTab() },
                onCloseBrowserTab = viewModel::closeBrowserTab,
                onOpenUrlInTab = { url, newTab -> viewModel.openUrlInBrowser(url, inNewTab = newTab) },
                onOpenUrlInBackgroundTab = viewModel::openUrlInBackgroundTab,
                longPressedLinkUrl = longPressedLinkUrl,
                onDismissLinkContextMenu = { longPressedLinkUrl = null },
                onLinkCopied = { viewModel.showSnackbarMessage("Link copied to clipboard") },
                onToggleBookmark = { viewModel.toggleBookmark() },
                onDeleteBookmark = viewModel::removeBookmark,
                onDeleteHistoryEntry = viewModel::deleteHistoryEntry,
                onClearHistory = viewModel::clearHistory,
                onShowBrowserBars = { viewModel.setBrowserBarsHidden(false) },
                onStartScraping = startScrapingWithNotifPermission,
                onTogglePause = viewModel::togglePause,
                onStopScraping = viewModel::stopScraping,
                onOpenSettings = viewModel::openSettings,
              )
            }

            if (uiState.activeTab == MainTab.SCRAPER) {
              Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
              ) {
                ScraperScreen(
                  uiState = uiState,
                  logs = logs,
                  lastCrashReport = lastCrashReport,
                  notificationCheckKey = notificationPermCheckNonce,
                  onOpenSettings = viewModel::openSettings,
                  onOpenNotificationOrLiveAlertSettings = openLiveAlertSettings,
                  onOpenBatteryOptimizationSettings = openBatteryOptimizationSettings,
                  onDismissCrashReport = viewModel::dismissCrashReport,
                  onStopAfterChapterChanged = viewModel::updateStopAfterChapter,
                  onOpenBrowserLogin = viewModel::openLoginPage,
                  onOpenBrowserTab = { viewModel.selectTab(MainTab.BROWSER) },
                  onStartScraping = startScrapingWithNotifPermission,
                  onTogglePause = viewModel::togglePause,
                  onStopScraping = viewModel::stopScraping,
                  onRemoveQueuedSeries = viewModel::removeQueuedSeries,
                  onClearLogs = viewModel::clearLogs,
                  exportLogsText = viewModel::exportLogsText,
                  exportFullDebugReport = viewModel::buildFullDiagnosticReport,
                  onExportLogsToFolder = viewModel::exportLogsToFolder,
                )
              }
            } else if (uiState.activeTab == MainTab.LIBRARY) {
              Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
              ) {
                LibraryScreen(
                  seriesGroups = seriesGroups,
                  recentlyReadSeries = recentlyReadSeries,
                  selectedSeriesName = selectedSeriesName,
                  chapterSortOrder = uiState.chapterSortOrder,
                  progressMap = progressMap,
                  fetchingSeries = fetchingSeries,
                  allLibraryGenres = allLibraryGenres,
                  isLoading = isLibraryLoading,
                  outputFolderLabel = uiState.outputFolderLabel,
                  extraLibraryTreeUris = uiState.extraLibraryTreeUris,
                  lastScanLogs = lastScanLogs,
                  hideStatusBar = uiState.hideStatusBar,
                  storageManager = viewModel.storageManager,
                  cbzReaderCache = viewModel.cbzReaderCache,
                  resolveFolderLabel = viewModel::resolveFolderDisplayName,
                  onChangeChapterSortOrder = viewModel::setChapterSortOrder,
                  onAddLibraryFolder = { libraryFolderPickerLauncher.launch(null) },
                  onRemoveLibraryFolder = viewModel::removeLibraryFolder,
                  onImportCbzFiles = {
                    cbzImportLauncher.launch(
                      arrayOf(
                        "application/vnd.comicbook+zip",
                        "application/x-cbz",
                        "application/vnd.comicbook-rar",
                        "application/x-cbr",
                        "application/x-rar-compressed",
                        "application/vnd.rar",
                        "application/pdf",
                        "application/zip",
                        "application/octet-stream",
                        "*/*",
                      )
                    )
                  },
                  onToggleHideStatusBar = viewModel::toggleHideStatusBar,
                  onSelectSeries = viewModel::selectSeries,
                  onRefresh = { viewModel.refreshLibrary(showFeedback = true) },
                  onFetchAllMissingInfo = viewModel::fetchAllMissingMetadata,
                  onFetchSeriesOnline = { name, query, src ->
                    viewModel.fetchSeriesMetadataFromWeb(
                      seriesName = name,
                      customQuery = query,
                      sourceOption = src,
                      showFeedback = true,
                    )
                  },
                  onSearchMetadataCandidates = viewModel::searchMetadataCandidates,
                  onApplyMetadataCandidate = viewModel::applyMetadataCandidate,
                  onChangeReadingStatus = viewModel::setReadingStatus,
                  onChangeMainGenre = viewModel::setMainGenre,
                  onSaveUserReview = viewModel::saveUserReview,
                  onPickCoverFromGallery = { name ->
                    pendingCoverSeries = name
                    coverPickerLauncher.launch(
                      PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                  },
                  onSetCoverFromUrl = viewModel::updateCoverFromUrl,
                  onSetCoverFromChapterPage = viewModel::updateCoverFromChapterPage,
                  onListChapterEntriesForCover = viewModel::listChapterEntriesForCover,
                  onReadChapter = viewModel::openCbzReader,
                  onDeleteChapter = viewModel::deleteChapter,
                  onDeleteSeries = viewModel::deleteSeries,
                  onUpdateSeriesMetadata = viewModel::updateSeriesMetadata,
                  onOpenSourceUrl = { srcUrl -> viewModel.openUrlInBrowser(srcUrl) },
                  onResumeSeriesDownload = viewModel::resumeSeriesDownload,
                  onOpenSettings = viewModel::openSettings,
                )
            }
          }
        }
      }

    val showFloatingSwitcher =
      !uiState.isSettingsOpen &&
        isReaderOpen == null &&
        !(uiState.activeTab == MainTab.BROWSER && uiState.isBrowserBarsHidden)
    AnimatedVisibility(
      visible = showFloatingSwitcher,
      enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 8 },
      exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 8 },
      modifier = Modifier.fillMaxSize(),
    ) {
      FloatingPanelCircleSwitcher(
        activeTab = uiState.activeTab,
        isScraping = uiState.isRunning,
        extraBottomOffset = 18.dp,
        onSelectTab = viewModel::selectTab,
      )
    }

    if (uiState.isSettingsOpen) {
      SettingsScreen(
        uiState = uiState,
        logs = logs,
        lastCrashReport = lastCrashReport,
        batteryCheckKey = notificationPermCheckNonce,
        onOpenBatteryOptimizationSettings = openBatteryOptimizationSettings,
        onClose = viewModel::closeSettings,
        onSelectThemeMode = viewModel::setThemeMode,
        onSelectParallelChapterLimit = viewModel::setParallelChapterLimit,
        onToggleSyncLatestChapterToBrowser = viewModel::setSyncLatestChapterToBrowser,
        onClearDownloadBenchmarks = viewModel::clearDownloadBenchmarks,
        exportBenchmarksText = viewModel::exportBenchmarksText,
        onSelectReliabilityMode = viewModel::setScrapeReliabilityMode,
        onSelectDuplicatePolicy = viewModel::setDuplicateChapterPolicy,
        onStopAfterChapterChanged = viewModel::updateStopAfterChapter,
        onPickFolder = { folderPickerLauncher.launch(null) },
        onResetFolder = viewModel::resetToDefaultFolder,
        onToggleCompressHighQuality = viewModel::setCompressHighQuality,
        onToggleAutoFetch = viewModel::setAutoFetchOnFinish,
        onToggleHideStatusBar = viewModel::toggleHideStatusBar,
        onToggleAutoHideBrowserBars = viewModel::toggleAutoHideBrowserBars,
        onToggleShowPanelLabels = viewModel::toggleShowPanelLabels,
        onToggleDesktopMode = viewModel::toggleDefaultDesktopMode,
        onStartUrlChanged = viewModel::updateStartUrl,
        onEmailChanged = viewModel::updateEmail,
        onPasswordChanged = viewModel::updatePassword,
        onAutofillInBrowser = viewModel::autofillInBrowser,
        onClearAllCaches = viewModel::clearAllAppCaches,
        onClearCookies = viewModel::clearBrowserCookies,
        onClearLogs = viewModel::clearLogs,
        exportLogsText = viewModel::exportLogsText,
        exportFullDebugReport = viewModel::buildFullDiagnosticReport,
        onExportLogsToFolder = viewModel::exportLogsToFolder,
        onExportApkToFolder = viewModel::exportApkToFolder,
      )
    }

    CbzReaderHost(
      viewModel = viewModel,
      seriesGroups = seriesGroups,
      hideStatusBar = uiState.hideStatusBar,
      showPanelLabels = uiState.showPanelLabels,
    )

    uiState.duplicateChapterPrompt?.let { prompt ->
      DuplicateChapterPromptDialog(
        prompt = prompt,
        onResolve = viewModel::resolveDuplicateChapterPrompt,
      )
    }

    uiState.activeJobConflictPrompt?.let { prompt ->
      ActiveJobConflictPromptDialog(
        prompt = prompt,
        onStopAndStart = viewModel::stopCurrentAndStartRequestedSeries,
        onAddToQueue = viewModel::enqueueRequestedSeries,
        onContinueCurrent = viewModel::dismissActiveJobConflict,
      )
    }
  }
  }
}

@Composable
private fun CbzReaderHost(
  viewModel: MainViewModel,
  seriesGroups: List<SeriesShowcaseGroup>,
  hideStatusBar: Boolean,
  showPanelLabels: Boolean,
) {
  val readerChapter by viewModel.readerChapter.collectAsStateWithLifecycle()
  val readerEntries by viewModel.readerEntries.collectAsStateWithLifecycle()

  readerChapter?.let { chapter ->
    val adjacent = remember(chapter.id, seriesGroups) { viewModel.getAdjacentChapters(chapter) }
    val initialPg =
      remember(chapter.id, readerEntries.size) {
        MainViewModel.resolveInitialReaderPage(viewModel.progressMap.value[chapter.id], readerEntries.size)
      }
    val pageChangeCallback =
      remember(chapter.id) {
        { pg: Int, total: Int -> viewModel.saveChapterReadProgress(chapter, pg, total) }
      }
    CbzReaderOverlay(
      chapter = chapter,
      entries = readerEntries,
      initialPage = initialPg,
      hasPrevChapter = adjacent.first != null,
      hasNextChapter = adjacent.second != null,
      hideStatusBar = hideStatusBar,
      showPanelLabels = showPanelLabels,
      onToggleHideStatusBar = viewModel::toggleHideStatusBar,
      onToggleShowPanelLabels = viewModel::toggleShowPanelLabels,
      onPrevChapter = viewModel::openPrevChapterInReader,
      onNextChapter = viewModel::openNextChapterInReader,
      onPageChanged = pageChangeCallback,
      storageManager = viewModel.storageManager,
      cbzReaderCache = viewModel.cbzReaderCache,
      onClose = viewModel::closeCbzReader,
    )
  }
}

@Composable
private fun DuplicateChapterPromptDialog(
  prompt: DuplicateChapterPrompt,
  onResolve: (DuplicateResolutionAction, Boolean) -> Unit,
) {
  var applyToAll by
    remember(prompt.seriesName, prompt.chapterName, prompt.existingFileName) {
      mutableStateOf(false)
    }
  val pageInfo =
    if (prompt.expectedPages != null && prompt.expectedPages > 0) {
      "${prompt.existingPages} / ${prompt.expectedPages} pages already saved"
    } else if (prompt.existingPages > 0) {
      "${prompt.existingPages} pages already saved"
    } else {
      "File with the same name already exists"
    }

  AlertDialog(
    onDismissRequest = {},
    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    containerColor = MaterialTheme.colorScheme.surface,
    icon = {
      Icon(
        imageVector = Icons.Default.WarningAmber,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
      )
    },
    title = {
      Text(
        text = "Chapter Already Exists",
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Bold,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = prompt.seriesName,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = "\"${prompt.existingFileName}\" already exists ($pageInfo). Skip it or download it again?",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clickable(role = Role.Checkbox) { applyToAll = !applyToAll }
              .padding(vertical = 4.dp)
              .testTag("duplicate_apply_all_checkbox"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(
            checked = applyToAll,
            onCheckedChange = null,
            colors =
              CheckboxDefaults.colors(
                checkedColor = MaterialTheme.colorScheme.primary,
                checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant,
              ),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "Continue this choice for all chapters in this download",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onResolve(DuplicateResolutionAction.DOWNLOAD, applyToAll) },
        colors =
          ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
          ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(),
        modifier =
          Modifier.minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(6.dp))
            .background(ComicPrimaryButtonGradient)
            .testTag("duplicate_download_btn"),
      ) {
        Text(
          "Download",
          fontWeight = FontWeight.Bold,
          modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
        )
      }
    },
    dismissButton = {
      OutlinedButton(
        onClick = { onResolve(DuplicateResolutionAction.SKIP, applyToAll) },
        modifier = Modifier.minimumInteractiveComponentSize().testTag("duplicate_skip_btn"),
      ) {
        Text("Skip", color = MaterialTheme.colorScheme.onSurface)
      }
    },
  )
}

@Composable
private fun ActiveJobConflictPromptDialog(
  prompt: ActiveJobConflictPrompt,
  onStopAndStart: () -> Unit,
  onAddToQueue: () -> Unit,
  onContinueCurrent: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onContinueCurrent,
    containerColor = MaterialTheme.colorScheme.surface,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Default.Downloading,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(22.dp),
        )
        Text(
          text = "Download Already Running",
          color = MaterialTheme.colorScheme.onSurface,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
        )
        IconButton(
          onClick = onContinueCurrent,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("conflict_close_btn"),
        ) {
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Continue current download",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val activeLabel =
          if (prompt.activeChapter.isNotBlank()) {
            "${prompt.activeSeriesTitle} (${prompt.activeChapter})"
          } else {
            prompt.activeSeriesTitle
          }
        Text(
          text = "Currently downloading: $activeLabel",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = "What would you like to do with \"${prompt.requestedSeriesTitle}\"?",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Button(
          onClick = onStopAndStart,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = Color.Transparent,
              contentColor = Color.White,
            ),
          contentPadding = androidx.compose.foundation.layout.PaddingValues(),
          modifier =
            Modifier.fillMaxWidth()
              .height(48.dp)
              .clip(RoundedCornerShape(6.dp))
              .background(ComicPrimaryButtonGradient)
              .testTag("conflict_stop_and_start_btn"),
        ) {
          Icon(
            imageVector = Icons.Default.StopCircle,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text("Stop Current & Start This", fontWeight = FontWeight.Bold)
        }
        FilledTonalButton(
          onClick = onAddToQueue,
          modifier =
            Modifier.fillMaxWidth()
              .height(48.dp)
              .testTag("conflict_add_to_queue_btn"),
        ) {
          Icon(
            imageVector = Icons.Default.Queue,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text("Add to Queue (Up Next)", fontWeight = FontWeight.SemiBold)
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onContinueCurrent,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("conflict_continue_btn"),
      ) {
        Text("Keep Running", color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    },
  )
}

@Composable
private fun FloatingPanelCircleSwitcher(
  activeTab: MainTab,
  isScraping: Boolean,
  extraBottomOffset: Dp,
  onSelectTab: (MainTab) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }

  BackHandler(enabled = expanded) {
    expanded = false
  }

  val animatedBottomOffset by
    animateDpAsState(
      targetValue = extraBottomOffset,
      animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
      label = "panel_switcher_bottom_offset",
    )

  fun tabLabel(tab: MainTab): String =
    when (tab) {
      MainTab.LIBRARY -> "Shelf"
      MainTab.BROWSER -> "Browser"
      MainTab.SCRAPER -> "Scraper"
    }

  fun tabIcon(tab: MainTab): ImageVector =
    when (tab) {
      MainTab.LIBRARY -> Icons.Filled.CollectionsBookmark
      MainTab.BROWSER -> Icons.Filled.Language
      MainTab.SCRAPER -> Icons.Filled.Dashboard
    }

  val otherTabs =
    remember(activeTab) {
      listOf(MainTab.LIBRARY, MainTab.BROWSER, MainTab.SCRAPER).filter { it != activeTab }
    }

  Box(modifier = Modifier.fillMaxSize()) {
    AnimatedVisibility(
      visible = expanded,
      enter = fadeIn(tween(160)),
      exit = fadeOut(tween(140)),
      modifier = Modifier.fillMaxSize(),
    ) {
      Box(
        modifier =
          Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
              interactionSource = remember { MutableInteractionSource() },
              indication = null,
            ) {
              expanded = false
            },
      )
    }

    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier =
        Modifier.align(Alignment.BottomEnd)
          .navigationBarsPadding()
          .padding(end = 16.dp, bottom = animatedBottomOffset),
    ) {
      AnimatedVisibility(
        visible = expanded,
        enter =
          fadeIn(tween(150)) +
            scaleIn(
              initialScale = 0.72f,
              animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            ) +
            slideInVertically(
              animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            ) { it / 2 },
        exit =
          fadeOut(tween(120)) +
            scaleOut(targetScale = 0.78f, animationSpec = tween(120)) +
            slideOutVertically(tween(120)) { it / 3 },
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          otherTabs.forEach { tab ->
            val label = tabLabel(tab)
            val showDot = tab == MainTab.SCRAPER && isScraping
            PanelOrbButton(
              size = 58.dp,
              icon = tabIcon(tab),
              label = label,
              isPrimary = false,
              showLiveDot = showDot,
              contentDesc = "Switch to $label",
              testTagName = "nav_${tab.name.lowercase()}",
              onClick = {
                expanded = false
                onSelectTab(tab)
              },
            )
          }
        }
      }

      val activeLabel = tabLabel(activeTab)
      Box(contentAlignment = Alignment.Center) {
        AnimatedContent(
          targetState = activeTab,
          transitionSpec = {
            (fadeIn(tween(160)) + scaleIn(initialScale = 0.84f, animationSpec = tween(160)))
              .togetherWith(fadeOut(tween(120)) + scaleOut(targetScale = 0.88f, animationSpec = tween(120)))
          },
          label = "active_panel_orb",
        ) { tab ->
          val label = tabLabel(tab)
          PanelOrbButton(
            size = 64.dp,
            icon = tabIcon(tab),
            label = label,
            isPrimary = true,
            showLiveDot = isScraping,
            contentDesc = "$activeLabel panel — tap to switch panel",
            testTagName = "nav_circle_trigger",
            onClick = { expanded = !expanded },
          )
        }
      }
    }
  }
}

@Composable
private fun PanelOrbButton(
  size: Dp,
  icon: ImageVector,
  label: String,
  isPrimary: Boolean,
  showLiveDot: Boolean,
  contentDesc: String,
  testTagName: String,
  onClick: () -> Unit,
) {
  val containerColor =
    if (isPrimary) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant
  val contentColor =
    if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

  Box(modifier = Modifier.size(size)) {
    Surface(
      onClick = onClick,
      shape = CircleShape,
      color = containerColor,
      tonalElevation = if (isPrimary) 8.dp else 4.dp,
      shadowElevation = if (isPrimary) 10.dp else 6.dp,
      modifier =
        Modifier.fillMaxSize()
          .minimumInteractiveComponentSize()
          .then(
            if (isPrimary) {
              Modifier.border(2.dp, ComicAccentRuleGradient, CircleShape)
            } else {
              Modifier.border(1.25.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f), CircleShape)
            }
          )
          .semantics { contentDescription = contentDesc }
          .testTag(testTagName),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = contentColor,
          modifier = Modifier.size(if (isPrimary) 22.dp else 20.dp),
        )
        Spacer(modifier = Modifier.height(1.dp))
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 10.sp),
          color = if (isPrimary) MaterialTheme.colorScheme.onSurface else contentColor,
          fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.SemiBold,
          maxLines = 1,
        )
      }
    }

    if (showLiveDot) {
      Box(
        modifier =
          Modifier.align(Alignment.TopEnd)
            .padding(top = 3.dp, end = 3.dp)
            .size(11.dp)
            .clip(CircleShape)
            .background(ComicSuccess)
            .border(1.5.dp, containerColor, CircleShape),
      )
    }
  }
}
