package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppThemeMode
import com.example.model.ChapterSortOrder
import com.example.model.DownloadProcessMethod
import com.example.model.DuplicateChapterPolicy
import com.example.model.MangaConstants
import com.example.model.ScrapeReliabilityMode
import com.example.scraper.MangaUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "panelrip_prefs")

data class UserPrefs(
  val themeMode: AppThemeMode = AppThemeMode.LOGO_DARK,
  val downloadMethod: DownloadProcessMethod = DownloadProcessMethod.SCAN_AND_GO_PIPELINE,
  val parallelChapterLimit: Int = MangaConstants.MAX_PARALLEL_CHAPTERS,
  val syncLatestChapterToBrowser: Boolean = false,
  val scrapeReliabilityMode: ScrapeReliabilityMode = ScrapeReliabilityMode.COMPLETE_FIRST,
  val duplicateChapterPolicy: DuplicateChapterPolicy = DuplicateChapterPolicy.ASK,
  val outputTreeUri: String? = null,
  val outputFolderLabel: String = "Downloads/PanelRip (Default)",
  val extraLibraryTreeUris: Set<String> = emptySet(),
  val importedCbzUris: Set<String> = emptySet(),
  val savedEmail: String = MangaConstants.DEFAULT_EMAIL,
  val savedPassword: String = MangaConstants.DEFAULT_PASSWORD,
  val startUrl: String = MangaConstants.DEFAULT_START_URL,
  val stopAfterChapter: String = "",
  val autoFetchOnFinish: Boolean = true,
  val compressHighQuality: Boolean = false,
  val chapterSortOrder: ChapterSortOrder = ChapterSortOrder.ALPHABETICAL,
  val desktopMode: Boolean = false,
  val hideStatusBar: Boolean = false,
  val autoHideBrowserBars: Boolean = true,
  val lastScannedSourcesSig: String = "",
)

class SettingsRepository(private val context: Context) {
  private object Keys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val DOWNLOAD_METHOD = stringPreferencesKey("download_method")
    val PARALLEL_CHAPTER_LIMIT = intPreferencesKey("parallel_chapter_limit")
    val SYNC_LATEST_CHAPTER_TO_BROWSER = booleanPreferencesKey("sync_latest_chapter_to_browser")
    val SCRAPE_RELIABILITY_MODE = stringPreferencesKey("scrape_reliability_mode")
    val DUPLICATE_CHAPTER_POLICY = stringPreferencesKey("duplicate_chapter_policy")
    val OUTPUT_TREE_URI = stringPreferencesKey("output_tree_uri")
    val OUTPUT_FOLDER_LABEL = stringPreferencesKey("output_folder_label")
    val EXTRA_LIBRARY_TREE_URIS = stringSetPreferencesKey("extra_library_tree_uris")
    val IMPORTED_CBZ_URIS = stringSetPreferencesKey("imported_cbz_uris")
    val SAVED_EMAIL = stringPreferencesKey("saved_email_v2")
    val SAVED_PASSWORD = stringPreferencesKey("saved_password_v2")
    val START_URL = stringPreferencesKey("start_url")
    val STOP_AFTER_CHAPTER = stringPreferencesKey("stop_after_chapter")
    val AUTO_FETCH_ON_FINISH = booleanPreferencesKey("auto_fetch_on_finish")
    val COMPRESS_HIGH_QUALITY = booleanPreferencesKey("compress_high_quality")
    val CHAPTER_SORT_ORDER = stringPreferencesKey("chapter_sort_order")
    val DEFAULT_DESKTOP_MODE_V3 = booleanPreferencesKey("default_desktop_mode_v3")
    val HIDE_STATUS_BAR = booleanPreferencesKey("hide_status_bar")
    val AUTO_HIDE_BROWSER_BARS = booleanPreferencesKey("auto_hide_browser_bars")
    val LAST_SCANNED_SOURCES_SIG = stringPreferencesKey("last_scanned_sources_sig")
  }

  val prefsFlow: Flow<UserPrefs> =
    context.dataStore.data.map { prefs ->
      val themeRaw = prefs[Keys.THEME_MODE]
      val parsedTheme =
        AppThemeMode.entries.firstOrNull { it.name.equals(themeRaw, ignoreCase = true) }
          ?: AppThemeMode.LOGO_DARK

      val reliabilityRaw = prefs[Keys.SCRAPE_RELIABILITY_MODE]
      val parsedReliability =
        ScrapeReliabilityMode.entries.firstOrNull { it.name.equals(reliabilityRaw, ignoreCase = true) }
          ?: ScrapeReliabilityMode.COMPLETE_FIRST

      val dupPolicyRaw = prefs[Keys.DUPLICATE_CHAPTER_POLICY]
      val parsedDupPolicy =
        DuplicateChapterPolicy.entries.firstOrNull { it.name.equals(dupPolicyRaw, ignoreCase = true) }
          ?: DuplicateChapterPolicy.ASK

      val sortRaw = prefs[Keys.CHAPTER_SORT_ORDER]
      val parsedSort =
        ChapterSortOrder.entries.firstOrNull { it.name.equals(sortRaw, ignoreCase = true) }
          ?: ChapterSortOrder.ALPHABETICAL

      val storedStart = prefs[Keys.START_URL]
      val resolvedStart =
        when {
          storedStart.isNullOrBlank() ||
            storedStart == MangaConstants.LOGIN_URL ||
            !MangaUtils.isSafeHttpUrl(storedStart) -> MangaConstants.DEFAULT_START_URL
          else -> storedStart
        }
      val decryptedPassword =
        CredentialCrypto.unprotectFromStorage(prefs[Keys.SAVED_PASSWORD])

      val methodRaw = prefs[Keys.DOWNLOAD_METHOD]
      val parsedMethod =
        DownloadProcessMethod.entries.firstOrNull { it.name.equals(methodRaw, ignoreCase = true) }
          ?: DownloadProcessMethod.SCAN_AND_GO_PIPELINE
      val parsedParallelLimit =
        (prefs[Keys.PARALLEL_CHAPTER_LIMIT] ?: MangaConstants.MAX_PARALLEL_CHAPTERS)
          .coerceIn(1, MangaConstants.MAX_PARALLEL_CHAPTERS)

      UserPrefs(
        themeMode = parsedTheme,
        downloadMethod = parsedMethod,
        parallelChapterLimit = parsedParallelLimit,
        syncLatestChapterToBrowser = prefs[Keys.SYNC_LATEST_CHAPTER_TO_BROWSER] ?: false,
        scrapeReliabilityMode = parsedReliability,
        duplicateChapterPolicy = parsedDupPolicy,
        outputTreeUri = prefs[Keys.OUTPUT_TREE_URI],
        outputFolderLabel = prefs[Keys.OUTPUT_FOLDER_LABEL] ?: "Downloads/PanelRip (Default)",
        extraLibraryTreeUris = prefs[Keys.EXTRA_LIBRARY_TREE_URIS] ?: emptySet(),
        importedCbzUris = prefs[Keys.IMPORTED_CBZ_URIS] ?: emptySet(),
        savedEmail = prefs[Keys.SAVED_EMAIL] ?: "",
        savedPassword = decryptedPassword,
        startUrl = resolvedStart,
        stopAfterChapter = prefs[Keys.STOP_AFTER_CHAPTER] ?: "",
        autoFetchOnFinish = prefs[Keys.AUTO_FETCH_ON_FINISH] ?: true,
        compressHighQuality = prefs[Keys.COMPRESS_HIGH_QUALITY] ?: false,
        chapterSortOrder = parsedSort,
        desktopMode = prefs[Keys.DEFAULT_DESKTOP_MODE_V3] ?: false,
        hideStatusBar = prefs[Keys.HIDE_STATUS_BAR] ?: false,
        autoHideBrowserBars = true,
        lastScannedSourcesSig = prefs[Keys.LAST_SCANNED_SOURCES_SIG] ?: "",
      )
    }

  suspend fun saveThemeMode(mode: AppThemeMode) {
    context.dataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode.name }
  }

  suspend fun saveDownloadMethod(method: DownloadProcessMethod) {
    context.dataStore.edit { prefs -> prefs[Keys.DOWNLOAD_METHOD] = method.name }
  }

  suspend fun saveParallelChapterLimit(limit: Int) {
    val clamped = limit.coerceIn(1, MangaConstants.MAX_PARALLEL_CHAPTERS)
    context.dataStore.edit { prefs -> prefs[Keys.PARALLEL_CHAPTER_LIMIT] = clamped }
  }

  suspend fun saveSyncLatestChapterToBrowser(enabled: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.SYNC_LATEST_CHAPTER_TO_BROWSER] = enabled }
  }

  suspend fun saveScrapeReliabilityMode(mode: ScrapeReliabilityMode) {
    context.dataStore.edit { prefs -> prefs[Keys.SCRAPE_RELIABILITY_MODE] = mode.name }
  }

  suspend fun saveDuplicateChapterPolicy(policy: DuplicateChapterPolicy) {
    context.dataStore.edit { prefs -> prefs[Keys.DUPLICATE_CHAPTER_POLICY] = policy.name }
  }

  suspend fun saveOutputFolder(treeUri: String?, label: String) {
    context.dataStore.edit { prefs ->
      if (treeUri == null) {
        prefs.remove(Keys.OUTPUT_TREE_URI)
      } else {
        prefs[Keys.OUTPUT_TREE_URI] = treeUri
      }
      prefs[Keys.OUTPUT_FOLDER_LABEL] = label
    }
  }

  suspend fun addExtraLibraryTreeUri(treeUri: String) {
    context.dataStore.edit { prefs ->
      val cur = prefs[Keys.EXTRA_LIBRARY_TREE_URIS] ?: emptySet()
      prefs[Keys.EXTRA_LIBRARY_TREE_URIS] = cur + treeUri
    }
  }

  suspend fun removeExtraLibraryTreeUri(treeUri: String) {
    context.dataStore.edit { prefs ->
      val cur = prefs[Keys.EXTRA_LIBRARY_TREE_URIS] ?: emptySet()
      prefs[Keys.EXTRA_LIBRARY_TREE_URIS] = cur - treeUri
    }
  }

  suspend fun addImportedCbzUris(uris: Collection<String>) {
    if (uris.isEmpty()) return
    context.dataStore.edit { prefs ->
      val cur = prefs[Keys.IMPORTED_CBZ_URIS] ?: emptySet()
      prefs[Keys.IMPORTED_CBZ_URIS] = cur + uris
    }
  }

  suspend fun removeImportedCbzUris(uris: Collection<String>) {
    if (uris.isEmpty()) return
    context.dataStore.edit { prefs ->
      val cur = prefs[Keys.IMPORTED_CBZ_URIS] ?: emptySet()
      prefs[Keys.IMPORTED_CBZ_URIS] = cur - uris.toSet()
    }
  }

  suspend fun saveEmail(email: String) {
    context.dataStore.edit { prefs -> prefs[Keys.SAVED_EMAIL] = email }
  }

  suspend fun savePassword(password: String) {
    val protected = CredentialCrypto.protectForStorage(password)
    context.dataStore.edit { prefs -> prefs[Keys.SAVED_PASSWORD] = protected }
  }

  suspend fun saveStartUrl(url: String) {
    if (url.isNotBlank() && !MangaUtils.isSafeHttpUrl(url)) return
    context.dataStore.edit { prefs -> prefs[Keys.START_URL] = url }
  }

  suspend fun saveStopAfterChapter(chapterValue: String) {
    context.dataStore.edit { prefs -> prefs[Keys.STOP_AFTER_CHAPTER] = chapterValue }
  }

  suspend fun saveAutoFetchOnFinish(enabled: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.AUTO_FETCH_ON_FINISH] = enabled }
  }

  suspend fun saveCompressHighQuality(enabled: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.COMPRESS_HIGH_QUALITY] = enabled }
  }

  suspend fun saveChapterSortOrder(sortOrder: ChapterSortOrder) {
    context.dataStore.edit { prefs -> prefs[Keys.CHAPTER_SORT_ORDER] = sortOrder.name }
  }

  suspend fun saveDesktopMode(enabled: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.DEFAULT_DESKTOP_MODE_V3] = enabled }
  }

  suspend fun saveHideStatusBar(hidden: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.HIDE_STATUS_BAR] = hidden }
  }

  suspend fun saveAutoHideBrowserBars(enabled: Boolean) {
    context.dataStore.edit { prefs -> prefs[Keys.AUTO_HIDE_BROWSER_BARS] = enabled }
  }

  suspend fun saveLastScannedSourcesSig(sig: String) {
    context.dataStore.edit { prefs -> prefs[Keys.LAST_SCANNED_SOURCES_SIG] = sig }
  }
}
