package com.example.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.example.R
import com.example.data.CbzReaderCache
import com.example.data.StorageManager
import com.example.model.ChapterProgress
import com.example.model.ChapterSortOrder
import com.example.model.DownloadedChapter
import com.example.model.MetadataCandidate
import com.example.model.MetadataFetchStatus
import com.example.model.MetadataSourceOption
import com.example.model.ReadingStatus
import com.example.model.RecentlyReadSeries
import com.example.model.SeriesMetadata
import com.example.model.SeriesShowcaseGroup
import com.example.scraper.MangaUtils
import com.example.ui.theme.ComicAccentRuleGradient
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicBrandGradient
import com.example.ui.theme.ComicCrimson
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicGoldButtonGradient
import com.example.ui.theme.ComicHeaderAmbientGradient
import com.example.ui.theme.ComicInfoSky
import com.example.ui.theme.ComicInkBg
import com.example.ui.theme.ComicPrimaryButtonGradient
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.ComicSuccessGradient
import com.example.ui.theme.ComicYellow
import com.example.ui.theme.MonoFontFamily
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ShelfSortOption(val label: String, val shortLabel: String) {
  DATE_DESC("Date (Newest first)", "Newest"),
  DATE_ASC("Date (Oldest first)", "Oldest"),
  NAME_ASC("Name (A–Z)", "A–Z"),
  NAME_DESC("Name (Z–A)", "Z–A"),
}

private val ShelfMonthYearFormat: ThreadLocal<SimpleDateFormat> =
  object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM yyyy", Locale.US)
  }

private fun formatShelfMonthYear(ts: Long): String =
  if (ts > 0L) ShelfMonthYearFormat.get()?.format(Date(ts)) ?: "—" else "—"

private val CoverFallbackGradient =
  Brush.linearGradient(listOf(ComicCrimson.copy(alpha = 0.55f), ComicAmber.copy(alpha = 0.42f)))
private val CoverPosterFallbackGradient =
  Brush.linearGradient(listOf(ComicCrimson, ComicAmber))
private val CoverBottomScrimGradient =
  Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f)))
private val RecentCompletedBorderGradient =
  Brush.horizontalGradient(listOf(ComicSuccess.copy(alpha = 0.65f), ComicYellow.copy(alpha = 0.45f)))
private val RecentActiveBorderGradient =
  Brush.horizontalGradient(listOf(ComicCrimson.copy(alpha = 0.62f), ComicAmber.copy(alpha = 0.48f)))
private val RecentCompletedBgGradient =
  Brush.horizontalGradient(listOf(ComicSuccess.copy(alpha = 0.20f), ComicYellow.copy(alpha = 0.08f), Color.Transparent))
private val RecentActiveBgGradient =
  Brush.horizontalGradient(listOf(ComicCrimson.copy(alpha = 0.24f), ComicAmber.copy(alpha = 0.12f), Color.Transparent))
private val ChapterCompletedFillGradient =
  Brush.horizontalGradient(
    listOf(
      ComicSuccess.copy(alpha = 0.28f),
      ComicAmber.copy(alpha = 0.16f),
      ComicSuccess.copy(alpha = 0.10f),
    )
  )
private val ChapterInProgressFillGradient =
  Brush.horizontalGradient(
    listOf(
      ComicCrimson.copy(alpha = 0.34f),
      ComicAmber.copy(alpha = 0.22f),
      ComicYellow.copy(alpha = 0.12f),
    )
  )

internal fun ReadingStatus.accentColor(): Color =
  when (this) {
    ReadingStatus.PLAN_TO_READ -> ComicAmber
    ReadingStatus.READING -> ComicYellow
    ReadingStatus.COMPLETED -> ComicSuccess
    ReadingStatus.ON_HOLD -> ComicInfoSky
    ReadingStatus.DROPPED -> ComicCrimson
  }

@Composable
fun LibraryScreen(
  seriesGroups: List<SeriesShowcaseGroup>,
  recentlyReadSeries: List<RecentlyReadSeries>,
  selectedSeriesName: String?,
  chapterSortOrder: ChapterSortOrder,
  progressMap: Map<String, ChapterProgress>,
  fetchingSeries: Set<String>,
  allLibraryGenres: List<String>,
  isLoading: Boolean,
  outputFolderLabel: String,
  extraLibraryTreeUris: Set<String>,
  lastScanLogs: List<String>,
  hideStatusBar: Boolean,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
  resolveFolderLabel: (String) -> String,
  onChangeChapterSortOrder: (ChapterSortOrder) -> Unit,
  onAddLibraryFolder: () -> Unit,
  onRemoveLibraryFolder: (String) -> Unit,
  onImportCbzFiles: () -> Unit,
  onToggleHideStatusBar: () -> Unit,
  onSelectSeries: (String?) -> Unit,
  onRefresh: () -> Unit,
  onFetchAllMissingInfo: () -> Unit,
  onFetchSeriesOnline: (seriesName: String, customQuery: String?, source: MetadataSourceOption) -> Unit,
  onSearchMetadataCandidates: suspend (seriesName: String, customQuery: String, source: MetadataSourceOption) -> List<MetadataCandidate>,
  onApplyMetadataCandidate: (originalSeriesName: String, candidate: MetadataCandidate, keepLocalTitle: Boolean) -> Unit,
  onChangeReadingStatus: (seriesName: String, status: ReadingStatus) -> Unit,
  onChangeMainGenre: (seriesName: String, mainGenre: String) -> Unit,
  onSaveUserReview: (seriesName: String, review: String, rating: Int) -> Unit = { _, _, _ -> },
  onPickCoverFromGallery: (seriesName: String) -> Unit,
  onSetCoverFromUrl: (seriesName: String, url: String) -> Unit,
  onSetCoverFromChapterPage: (seriesName: String, chapter: DownloadedChapter, entryName: String) -> Unit,
  onListChapterEntriesForCover: suspend (DownloadedChapter) -> List<String>,
  onReadChapter: (DownloadedChapter) -> Unit,
  onDeleteChapter: (DownloadedChapter) -> Unit,
  onDeleteSeries: (seriesName: String) -> Unit,
  onUpdateSeriesMetadata: (originalSeriesName: String, updated: SeriesMetadata) -> Unit,
  onOpenSourceUrl: (String) -> Unit,
  onResumeSeriesDownload: (seriesName: String, sourceUrl: String) -> Unit = { _, url -> onOpenSourceUrl(url) },
  onOpenSettings: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val selectedGroup =
    remember(seriesGroups, selectedSeriesName) {
      seriesGroups.firstOrNull { it.seriesName == selectedSeriesName }
    }

  if (selectedGroup != null) {
    SeriesDetailScreen(
      group = selectedGroup,
      chapterSortOrder = chapterSortOrder,
      progressMap = progressMap,
      isFetching = selectedGroup.seriesName in fetchingSeries,
      allLibraryGenres = allLibraryGenres,
      hideStatusBar = hideStatusBar,
      storageManager = storageManager,
      cbzReaderCache = cbzReaderCache,
      onChangeChapterSortOrder = onChangeChapterSortOrder,
      onToggleHideStatusBar = onToggleHideStatusBar,
      onBack = { onSelectSeries(null) },
      onFetchOnline = { query, source ->
        onFetchSeriesOnline(selectedGroup.seriesName, query, source)
      },
      onSearchCandidates = { query, source ->
        onSearchMetadataCandidates(selectedGroup.seriesName, query, source)
      },
      onApplyCandidate = { candidate, keepLocal ->
        onApplyMetadataCandidate(selectedGroup.seriesName, candidate, keepLocal)
      },
      onChangeReadingStatus = { status ->
        onChangeReadingStatus(selectedGroup.seriesName, status)
      },
      onChangeMainGenre = { genre ->
        onChangeMainGenre(selectedGroup.seriesName, genre)
      },
      onSaveUserReview = { review, rating ->
        onSaveUserReview(selectedGroup.seriesName, review, rating)
      },
      onPickCoverFromGallery = { onPickCoverFromGallery(selectedGroup.seriesName) },
      onSetCoverFromUrl = { url -> onSetCoverFromUrl(selectedGroup.seriesName, url) },
      onSetCoverFromChapterPage = { ch, entry ->
        onSetCoverFromChapterPage(selectedGroup.seriesName, ch, entry)
      },
      onListChapterEntriesForCover = onListChapterEntriesForCover,
      onReadChapter = onReadChapter,
      onDeleteChapter = onDeleteChapter,
      onDeleteSeries = { onDeleteSeries(selectedGroup.seriesName) },
      onUpdateMetadata = { updated ->
        onUpdateSeriesMetadata(selectedGroup.seriesName, updated)
      },
      onOpenSourceUrl = onOpenSourceUrl,
      onResumeSeriesDownload = { url ->
        onResumeSeriesDownload(selectedGroup.seriesName, url)
      },
      modifier = modifier,
    )
    return
  }

  var searchQuery by remember { mutableStateOf("") }
  var showSearchBar by remember { mutableStateOf(false) }
  var activeStatusFilter by remember { mutableStateOf<ReadingStatus?>(null) }
  var activeGenreFilter by remember { mutableStateOf<String?>(null) }
  var activeSortOption by remember { mutableStateOf(ShelfSortOption.DATE_DESC) }
  var showSortMenu by remember { mutableStateOf(false) }
  var showFilterDialog by remember { mutableStateOf(false) }
  var showSourcesDialog by remember { mutableStateOf(false) }
  var showHeaderMenu by remember { mutableStateOf(false) }
  var pendingDeleteSeries by remember { mutableStateOf<SeriesShowcaseGroup?>(null) }
  var pendingReviewSeries by remember { mutableStateOf<SeriesShowcaseGroup?>(null) }

  val availableGenres =
    remember(allLibraryGenres, seriesGroups) {
      val seen = LinkedHashMap<String, String>()
      (allLibraryGenres +
        seriesGroups.flatMap { g ->
          buildList {
            if (g.metadata.mainGenre.isNotBlank()) add(g.metadata.mainGenre)
            addAll(g.metadata.genres)
          }
        })
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .forEach { genre ->
          val key = genre.lowercase(Locale.US)
          if (key !in seen) seen[key] = genre
        }
      seen.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

  val hasActiveFilters = activeStatusFilter != null || activeGenreFilter != null

  val filteredGroups =
    remember(seriesGroups, searchQuery, activeStatusFilter, activeGenreFilter, activeSortOption) {
      val filtered =
        seriesGroups.filter { g ->
          val matchesSearch =
            searchQuery.isBlank() ||
              g.seriesName.contains(searchQuery, ignoreCase = true) ||
              g.metadata.mainGenre.contains(searchQuery, ignoreCase = true) ||
              g.metadata.author.contains(searchQuery, ignoreCase = true) ||
              g.metadata.genres.any { it.contains(searchQuery, ignoreCase = true) }

          val matchesStatus =
            activeStatusFilter == null || g.metadata.readingStatus == activeStatusFilter

          val matchesGenre =
            activeGenreFilter == null ||
              g.metadata.mainGenre.equals(activeGenreFilter, ignoreCase = true) ||
              g.metadata.genres.any { it.equals(activeGenreFilter, ignoreCase = true) }

          matchesSearch && matchesStatus && matchesGenre
        }
      when (activeSortOption) {
        ShelfSortOption.DATE_DESC ->
          filtered.sortedWith(
            compareByDescending<SeriesShowcaseGroup> { group ->
              group.chapters.maxOfOrNull { it.lastModifiedMillis } ?: 0L
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.seriesName.trim() }
          )
        ShelfSortOption.DATE_ASC ->
          filtered.sortedWith(
            compareBy<SeriesShowcaseGroup> { group ->
              group.chapters.maxOfOrNull { it.lastModifiedMillis } ?: Long.MAX_VALUE
            }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.seriesName.trim() }
          )
        ShelfSortOption.NAME_ASC ->
          filtered.sortedWith(
            compareBy<SeriesShowcaseGroup, String>(String.CASE_INSENSITIVE_ORDER) { it.seriesName.trim() }
          )
        ShelfSortOption.NAME_DESC ->
          filtered.sortedWith(
            compareByDescending<SeriesShowcaseGroup, String>(String.CASE_INSENSITIVE_ORDER) { it.seriesName.trim() }
          )
      }
    }

  val visibleRecentlyRead =
    remember(recentlyReadSeries, searchQuery, activeStatusFilter, activeGenreFilter, filteredGroups) {
      val allowSection =
        activeStatusFilter == null || activeStatusFilter == ReadingStatus.READING
      if (!allowSection) {
        emptyList()
      } else {
        val allowedNames =
          if (activeGenreFilter != null) filteredGroups.map { it.seriesName }.toSet() else null
        recentlyReadSeries.filter { entry ->
          val matchesGenre = allowedNames == null || entry.seriesName in allowedNames
          val matchesSearch =
            searchQuery.isBlank() ||
              entry.seriesName.contains(searchQuery, ignoreCase = true) ||
              entry.lastReadChapter.chapterName.contains(searchQuery, ignoreCase = true) ||
              entry.resumeChapter.chapterName.contains(searchQuery, ignoreCase = true)
          matchesGenre && matchesSearch
        }
      }
    }

  val totalBytes = remember(seriesGroups) { seriesGroups.sumOf { it.totalSizeBytes } }

  Box(
    modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    contentAlignment = Alignment.TopCenter,
  ) {
    Box(
      modifier = Modifier.fillMaxWidth().height(120.dp).background(ComicHeaderAmbientGradient)
    )
    Column(modifier = Modifier.widthIn(max = 960.dp).fillMaxSize()) {
      // Plain Material 3 Shelf Header (NO chapter counts)
      Row(
        modifier =
          Modifier.fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          modifier = Modifier.weight(1f),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Image(
            painter = painterResource(id = R.drawable.ic_comic_hub_logo),
            contentDescription = stringResource(R.string.cd_app_logo),
            contentScale = ContentScale.Crop,
            modifier =
              Modifier.size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
          )
          Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = "Comic",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = " Shelf",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
              )
            }
            Text(
              text = "${seriesGroups.size} series • ${MangaUtils.formatBytes(totalBytes)}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        IconButton(
          onClick = { showSourcesDialog = true },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("manage_sources_btn"),
        ) {
          Icon(
            imageVector = Icons.Default.CreateNewFolder,
            contentDescription = "Add folder or files",
            tint = MaterialTheme.colorScheme.primary,
          )
        }
        if (seriesGroups.isNotEmpty()) {
          IconButton(
            onClick = {
              showSearchBar = !showSearchBar
              if (!showSearchBar) searchQuery = ""
            },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("shelf_search_toggle_btn"),
          ) {
            Icon(
              imageVector = if (showSearchBar) Icons.Default.Close else Icons.Default.Search,
              contentDescription = if (showSearchBar) "Close search" else "Search shelf",
              tint =
                if (showSearchBar) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Box {
          IconButton(
            onClick = { showHeaderMenu = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("shelf_more_menu_btn"),
          ) {
            if (fetchingSeries.isNotEmpty()) {
              CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = ComicYellow,
              )
            } else {
              Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "Shelf options",
              )
            }
          }
          DropdownMenu(
            expanded = showHeaderMenu,
            onDismissRequest = { showHeaderMenu = false },
          ) {
            if (seriesGroups.isNotEmpty()) {
              DropdownMenuItem(
                text = { Text("Fetch Covers & Info Online") },
                leadingIcon = { Icon(Icons.Default.TravelExplore, contentDescription = null, tint = ComicYellow) },
                onClick = {
                  showHeaderMenu = false
                  onFetchAllMissingInfo()
                },
              )
            }
            DropdownMenuItem(
              text = { Text(if (hideStatusBar) "Show Status Bar" else "Hide Status Bar") },
              leadingIcon = {
                Icon(
                  imageVector = if (hideStatusBar) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                  contentDescription = null,
                )
              },
              onClick = {
                showHeaderMenu = false
                onToggleHideStatusBar()
              },
            )
            DropdownMenuItem(
              text = { Text("Refresh Shelf") },
              leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
              onClick = {
                showHeaderMenu = false
                onRefresh()
              },
            )
            DropdownMenuItem(
              text = { Text("Settings") },
              leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
              onClick = {
                showHeaderMenu = false
                onOpenSettings()
              },
            )
          }
        }
      }

      Box(
        modifier =
          Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .height(2.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(ComicAccentRuleGradient)
      )

      if (seriesGroups.isNotEmpty()) {
        AnimatedVisibility(visible = showSearchBar || searchQuery.isNotEmpty()) {
          OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search name, main genre, author...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
              if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { searchQuery = "" }) {
                  Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
              }
            },
            singleLine = true,
            shape = RoundedCornerShape(4.dp),
            modifier =
              Modifier.fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .testTag("showcase_search_input"),
          )
        }

        Row(
          modifier =
            Modifier.fillMaxWidth()
              .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val activeSummary =
            buildList {
              add(activeSortOption.shortLabel)
              activeStatusFilter?.let { add(it.label) }
              activeGenreFilter?.let { add(it) }
            }.joinToString(" • ")

          Text(
            text = activeSummary,
            style = MaterialTheme.typography.labelMedium,
            color =
              if (hasActiveFilters) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (hasActiveFilters) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )

          if (hasActiveFilters) {
            TextButton(
              onClick = {
                activeStatusFilter = null
                activeGenreFilter = null
              },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
              modifier = Modifier.testTag("shelf_clear_filters_inline_btn"),
            ) {
              Text(
                text = "Reset",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }

          Box {
            IconButton(
              onClick = { showSortMenu = true },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("shelf_sort_btn"),
            ) {
              Icon(
                imageVector = Icons.Default.SwapVert,
                contentDescription = "Sort shelf by date or name",
                tint =
                  if (activeSortOption != ShelfSortOption.DATE_DESC) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            DropdownMenu(
              expanded = showSortMenu,
              onDismissRequest = { showSortMenu = false },
            ) {
              ShelfSortOption.entries.forEach { option ->
                val isSelected = activeSortOption == option
                DropdownMenuItem(
                  text = {
                    Text(
                      text = option.label,
                      fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                      color =
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                  },
                  trailingIcon = {
                    if (isSelected) {
                      Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  },
                  onClick = {
                    activeSortOption = option
                    showSortMenu = false
                  },
                  modifier = Modifier.testTag("shelf_sort_${option.name.lowercase()}"),
                )
              }
            }
          }

          IconButton(
            onClick = { showFilterDialog = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("shelf_filter_btn"),
          ) {
            Box {
              Icon(
                imageVector = Icons.Default.FilterList,
                contentDescription = "Filter shelf by status or genre",
                tint =
                  if (hasActiveFilters) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurfaceVariant,
              )
              if (hasActiveFilters) {
                Box(
                  modifier =
                    Modifier.size(8.dp)
                      .align(Alignment.TopEnd)
                      .clip(CircleShape)
                      .background(MaterialTheme.colorScheme.primary)
                )
              }
            }
          }
        }
      }

      if (isLoading && seriesGroups.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = ComicYellow)
        }
      } else if (seriesGroups.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxSize().padding(32.dp),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(
              imageVector = Icons.Default.CollectionsBookmark,
              contentDescription = null,
              tint = ComicCrimson,
              modifier = Modifier.size(64.dp),
            )
            Text(
              text = "Your Shelf Is Empty",
              style = MaterialTheme.typography.titleLarge,
              color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
              text =
                "Download chapters in the Browser tab, or add an existing folder or individual .cbz, .cbr, or .pdf files from your device ($outputFolderLabel).",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center,
            )
            Row(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.padding(top = 4.dp),
            ) {
              Button(
                onClick = onAddLibraryFolder,
                colors =
                  ButtonDefaults.buttonColors(
                    containerColor = ComicCrimson,
                    contentColor = Color.White,
                  ),
                modifier = Modifier.height(48.dp).testTag("empty_add_folder_btn"),
              ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add Folder")
              }
              OutlinedButton(
                onClick = onImportCbzFiles,
                modifier = Modifier.height(48.dp).testTag("empty_import_cbz_btn"),
              ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Import Files")
              }
            }
          }
        }
      } else if (filteredGroups.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = "No series matches your filter.",
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hasActiveFilters || searchQuery.isNotBlank()) {
              OutlinedButton(
                onClick = {
                  activeStatusFilter = null
                  activeGenreFilter = null
                  searchQuery = ""
                },
                modifier = Modifier.testTag("shelf_empty_clear_filters_btn"),
              ) {
                Text("Clear Filters")
              }
            }
          }
        }
      } else {
        val gridState = rememberLazyGridState()
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
          val columnCount =
            when {
              maxWidth >= 840.dp -> 4
              maxWidth >= 560.dp -> 3
              else -> 2
            }
          LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columnCount),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 92.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
          ) {
            if (visibleRecentlyRead.isNotEmpty()) {
              item(
                key = "recently_read_section",
                span = { GridItemSpan(maxLineSpan) },
                contentType = "recently_read",
              ) {
                RecentlyReadSection(
                  items = visibleRecentlyRead,
                  onSelectSeries = { seriesName -> onSelectSeries(seriesName) },
                  onReadChapter = onReadChapter,
                )
              }
            }

            items(
              items = filteredGroups,
              key = { it.seriesName },
              contentType = { "series_card" },
            ) { group ->
              SeriesCoverCard(
                group = group,
                isFetching = group.seriesName in fetchingSeries,
                onChangeReadingStatus = { newStatus ->
                  onChangeReadingStatus(group.seriesName, newStatus)
                },
                onOpenReview = { pendingReviewSeries = group },
                onResumeDownload = { url -> onResumeSeriesDownload(group.seriesName, url) },
                onDeleteSeries = { pendingDeleteSeries = group },
                onClick = { onSelectSeries(group.seriesName) },
              )
            }
          }
        }
      }
    }
  }

  pendingDeleteSeries?.let { targetGroup ->
    DeleteSeriesConfirmationDialog(
      seriesName = targetGroup.seriesName,
      onConfirm = {
        onDeleteSeries(targetGroup.seriesName)
        pendingDeleteSeries = null
      },
      onDismiss = { pendingDeleteSeries = null },
    )
  }

  pendingReviewSeries?.let { targetGroup ->
    SeriesReviewDialog(
      seriesName = targetGroup.seriesName,
      initialReview = targetGroup.metadata.userReview,
      initialRating = targetGroup.metadata.userRating,
      onSave = { review, rating -> onSaveUserReview(targetGroup.seriesName, review, rating) },
      onDismiss = { pendingReviewSeries = null },
    )
  }

  if (showFilterDialog) {
    ShelfFilterDialog(
      selectedStatus = activeStatusFilter,
      selectedGenre = activeGenreFilter,
      availableGenres = availableGenres,
      onSelectStatus = { activeStatusFilter = it },
      onSelectGenre = { activeGenreFilter = it },
      onClearAll = {
        activeStatusFilter = null
        activeGenreFilter = null
      },
      onDismiss = { showFilterDialog = false },
    )
  }

  if (showSourcesDialog) {
    ManageShelfSourcesDialog(
      outputFolderLabel = outputFolderLabel,
      extraFolderUris = extraLibraryTreeUris,
      lastScanLogs = lastScanLogs,
      resolveFolderLabel = resolveFolderLabel,
      onAddFolder = {
        showSourcesDialog = false
        onAddLibraryFolder()
      },
      onRemoveFolder = onRemoveLibraryFolder,
      onImportCbzFiles = {
        showSourcesDialog = false
        onImportCbzFiles()
      },
      onRescan = onRefresh,
      onDismiss = { showSourcesDialog = false },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShelfFilterDialog(
  selectedStatus: ReadingStatus?,
  selectedGenre: String?,
  availableGenres: List<String>,
  onSelectStatus: (ReadingStatus?) -> Unit,
  onSelectGenre: (String?) -> Unit,
  onClearAll: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Default.FilterList,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(20.dp),
        )
        Text(
          text = "Filter Shelf",
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
        )
      }
    },
    text = {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Reading Status",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            FilterChip(
              selected = selectedStatus == null,
              onClick = { onSelectStatus(null) },
              label = { Text("All") },
              modifier = Modifier.testTag("filter_status_all"),
            )
            ReadingStatus.entries.forEach { status ->
              FilterChip(
                selected = selectedStatus == status,
                onClick = {
                  onSelectStatus(if (selectedStatus == status) null else status)
                },
                label = { Text(status.label) },
                modifier = Modifier.testTag("filter_status_${status.name.lowercase()}"),
              )
            }
          }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Genre",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
          )
          if (availableGenres.isEmpty()) {
            Text(
              text = "No genres yet — fetch series info online or edit a series to add genres.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          } else {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              FilterChip(
                selected = selectedGenre == null,
                onClick = { onSelectGenre(null) },
                label = { Text("All Genres") },
                modifier = Modifier.testTag("filter_genre_all"),
              )
              availableGenres.forEach { genre ->
                val isSelected = selectedGenre.equals(genre, ignoreCase = true)
                FilterChip(
                  selected = isSelected,
                  onClick = {
                    onSelectGenre(if (isSelected) null else genre)
                  },
                  label = { Text(genre) },
                  modifier = Modifier.testTag("filter_genre_${genre.lowercase(Locale.US)}"),
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onDismiss,
        modifier = Modifier.testTag("shelf_filter_done_btn"),
      ) {
        Text("Done")
      }
    },
    dismissButton = {
      if (selectedStatus != null || selectedGenre != null) {
        TextButton(
          onClick = onClearAll,
          modifier = Modifier.testTag("shelf_filter_reset_btn"),
        ) {
          Text("Reset")
        }
      }
    },
  )
}

@Composable
private fun RecentlyReadSection(
  items: List<RecentlyReadSeries>,
  onSelectSeries: (String) -> Unit,
  onReadChapter: (DownloadedChapter) -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "RECENTLY READ",
        style = MaterialTheme.typography.labelLarge,
        color = ComicYellow,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = "${items.size} series",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }

    LazyRow(
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth().testTag("recently_read_row"),
    ) {
      items(items, key = { it.seriesName }, contentType = { "recent_card" }) { entry ->
        RecentlyReadSeriesCard(
          entry = entry,
          onOpenSeries = { onSelectSeries(entry.seriesName) },
          onResume = { onReadChapter(entry.resumeChapter) },
        )
      }
    }
  }
}

@Composable
private fun RecentlyReadSeriesCard(
  entry: RecentlyReadSeries,
  onOpenSeries: () -> Unit,
  onResume: () -> Unit,
) {
  val context = LocalContext.current
  val chapter = entry.lastReadChapter
  val prog = entry.lastChapterProgress
  val coverPath = entry.coverPath?.takeIf { it.isNotBlank() }
  val allSeriesCompleted = entry.totalChapters > 0 && entry.completedChapters >= entry.totalChapters
  val totalPages =
    when {
      chapter.pageCount > 0 -> chapter.pageCount
      prog.totalPages > 0 -> prog.totalPages
      else -> 0
    }
  val seriesFraction =
    when {
      allSeriesCompleted -> 1f
      entry.totalChapters > 0 && entry.completedChapters > 0 ->
        (entry.completedChapters.toFloat() / entry.totalChapters.toFloat()).coerceIn(0.08f, 0.98f)
      totalPages > 0 -> (prog.lastPage.toFloat() / totalPages.toFloat()).coerceIn(0.08f, 0.95f)
      else -> 0.1f
    }

  Card(
    shape = RoundedCornerShape(4.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    modifier =
      Modifier.width(268.dp)
        .border(
          1.dp,
          if (allSeriesCompleted) RecentCompletedBorderGradient else RecentActiveBorderGradient,
          RoundedCornerShape(4.dp),
        )
        .clip(RoundedCornerShape(4.dp))
        .clickable(onClick = onOpenSeries)
        .testTag("recently_read_card_${entry.seriesName}"),
  ) {
    Box(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier =
          Modifier.matchParentSize()
            .background(if (allSeriesCompleted) RecentCompletedBgGradient else RecentActiveBgGradient)
      )

      Column {
        Row(
          modifier = Modifier.fillMaxWidth().padding(10.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier =
              Modifier.width(46.dp)
                .height(64.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(CoverPosterFallbackGradient),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = entry.seriesName.take(2).uppercase(),
              style = MaterialTheme.typography.titleSmall,
              color = Color.White,
            )
            if (coverPath != null) {
              val req =
                remember(coverPath) {
                  ImageRequest.Builder(context)
                    .data(File(coverPath))
                    .size(120, 168)
                    .scale(Scale.FILL)
                    .precision(Precision.INEXACT)
                    .bitmapConfig(Bitmap.Config.RGB_565)
                    .crossfade(false)
                    .build()
                }
              AsyncImage(
                model = req,
                contentDescription = "${entry.seriesName} cover",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
              )
            }
          }

          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Text(
              text = entry.seriesName,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text =
                if (entry.resumeChapter.id != chapter.id) {
                  "Next: ${entry.resumeChapter.chapterName}"
                } else {
                  "Last: ${chapter.chapterName}"
                },
              style = MaterialTheme.typography.labelMedium,
              color = ComicYellow,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              if (allSeriesCompleted) {
                Icon(
                  imageVector = Icons.Default.CheckCircle,
                  contentDescription = null,
                  tint = ComicSuccess,
                  modifier = Modifier.size(13.dp),
                )
                Text(
                  text = "Completed",
                  style = MaterialTheme.typography.labelSmall,
                  color = ComicSuccess,
                  fontFamily = MonoFontFamily,
                  maxLines = 1,
                )
              } else {
                val statusDetail =
                  when {
                    prog.isCompleted -> "Next chapter ready"
                    totalPages > 0 -> "Pg ${prog.lastPage}/$totalPages"
                    else -> "Pg ${prog.lastPage}"
                  }
                Text(
                  text = statusDetail,
                  style = MaterialTheme.typography.labelSmall,
                  color = ComicAmber,
                  fontFamily = MonoFontFamily,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }

          Box(
            modifier =
              Modifier.minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable(onClick = onResume)
                .testTag("recently_read_resume_${entry.seriesName}"),
            contentAlignment = Alignment.Center,
          ) {
            Box(
              modifier =
                Modifier.size(40.dp)
                  .clip(CircleShape)
                  .background(if (allSeriesCompleted) ComicSuccessGradient else ComicPrimaryButtonGradient),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Resume ${entry.seriesName}",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }

        Box(
          modifier =
            Modifier.fillMaxWidth()
              .height(4.dp)
              .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
          Box(
            modifier =
              Modifier.fillMaxWidth(seriesFraction)
                .height(4.dp)
                .background(if (allSeriesCompleted) ComicSuccessGradient else ComicBrandGradient)
          )
        }
      }
    }
  }
}

@Composable
private fun SeriesCoverCard(
  group: SeriesShowcaseGroup,
  isFetching: Boolean,
  onChangeReadingStatus: (ReadingStatus) -> Unit,
  onOpenReview: () -> Unit,
  onResumeDownload: (String) -> Unit,
  onDeleteSeries: () -> Unit,
  onClick: () -> Unit,
) {
  var showCardMenu by remember { mutableStateOf(false) }
  val context = LocalContext.current
  val meta = group.metadata
  val coverPath = meta.coverPath?.takeIf { it.isNotBlank() }
  val mainGenre = meta.mainGenre.ifBlank { meta.genres.firstOrNull() ?: "Webtoon" }
  val dateLabel =
    remember(meta.releaseDate, group.chapters) {
      meta.releaseDate.ifBlank {
        val ts = group.chapters.maxOfOrNull { it.lastModifiedMillis } ?: 0L
        formatShelfMonthYear(ts)
      }
    }

  Card(
    shape = RoundedCornerShape(4.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    modifier =
      Modifier.fillMaxWidth()
        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
        .clip(RoundedCornerShape(4.dp))
        .clickable(onClick = onClick)
        .testTag("series_card_${group.seriesName}"),
  ) {
    Column {
      Box(
        modifier = Modifier.fillMaxWidth().aspectRatio(0.72f).background(CoverFallbackGradient),
      ) {
        Text(
          text = group.seriesName.take(2).uppercase(),
          style = MaterialTheme.typography.headlineLarge,
          color = Color.White.copy(alpha = 0.85f),
          modifier = Modifier.align(Alignment.Center),
        )
        if (coverPath != null) {
          val imgRequest =
            remember(coverPath) {
              ImageRequest.Builder(context)
                .data(File(coverPath))
                .size(320, 448)
                .scale(Scale.FILL)
                .precision(Precision.INEXACT)
                .bitmapConfig(Bitmap.Config.RGB_565)
                .crossfade(false)
                .build()
            }
          AsyncImage(
            model = imgRequest,
            contentDescription = "${group.seriesName} cover",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }

        // Top badges row: Main Genre + optional User Star Rating (NO chapter count!)
        Row(
          modifier = Modifier.fillMaxWidth().padding(6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Surface(
            color = Color.Black.copy(alpha = 0.80f),
            shape = RoundedCornerShape(2.dp),
            modifier = Modifier.weight(1f, fill = false),
          ) {
            Text(
              text = mainGenre,
              style = MaterialTheme.typography.labelSmall,
              color = ComicYellow,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
          if (meta.userRating > 0) {
            Spacer(modifier = Modifier.width(4.dp))
            Surface(
              color = Color.Black.copy(alpha = 0.82f),
              shape = RoundedCornerShape(2.dp),
            ) {
              Text(
                text = "★ ${meta.userRating}",
                style = MaterialTheme.typography.labelSmall,
                color = ComicYellow,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              )
            }
          }
        }

        if (isFetching) {
          Surface(
            color = Color.Black.copy(alpha = 0.78f),
            shape = RoundedCornerShape(3.dp),
            modifier = Modifier.align(Alignment.Center),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
              CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 2.dp,
                color = ComicYellow,
              )
              Text(
                text = "Syncing...",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
              )
            }
          }
        }

        // Bottom gradient scrim with Series Name & Date
        Box(
          modifier =
            Modifier.align(Alignment.BottomCenter)
              .fillMaxWidth()
              .background(CoverBottomScrimGradient)
              .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = group.seriesName,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = Color.White,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = dateLabel,
                style = MaterialTheme.typography.labelSmall,
                color = ComicYellow,
                maxLines = 1,
              )
              val sourceTag =
                when {
                  meta.metadataSource.isNotBlank() -> meta.metadataSource
                  meta.fetchStatus == MetadataFetchStatus.UNAVAILABLE -> "Local"
                  else -> "Cached"
                }
              Text(
                text = sourceTag,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }

      val progressFraction =
        if (group.chapters.isNotEmpty()) {
          (group.completedChapters.toFloat() / group.chapters.size).coerceIn(0f, 1f)
        } else 0f
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
      ) {
        if (progressFraction > 0f) {
          Box(
            modifier =
              Modifier.fillMaxWidth(progressFraction)
                .height(4.dp)
                .background(if (progressFraction >= 1f) ComicSuccessGradient else ComicBrandGradient)
          )
        }
      }

      // Reading Status Dropdown + More menu (Review, Delete)
      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        ReadingStatusDropdown(
          currentStatus = meta.readingStatus,
          onSelect = onChangeReadingStatus,
          compact = true,
          testTag = "card_status_dropdown_${group.seriesName}",
          modifier = Modifier.weight(1f),
        )
        Box {
          IconButton(
            onClick = { showCardMenu = true },
            modifier = Modifier.size(38.dp).testTag("card_more_btn_${group.seriesName}"),
          ) {
            Icon(
              imageVector = Icons.Default.MoreVert,
              contentDescription = "Series options for ${group.seriesName}",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(18.dp),
            )
          }
          if (showCardMenu) {
            DropdownMenu(
              expanded = true,
              onDismissRequest = { showCardMenu = false },
            ) {
              if (meta.sourceUrl.isNotBlank()) {
                DropdownMenuItem(
                  text = { Text("Resume Download") },
                  leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null, tint = ComicSuccess) },
                  onClick = {
                    showCardMenu = false
                    onResumeDownload(meta.sourceUrl)
                  },
                )
              }
              DropdownMenuItem(
                text = { Text("Write / Edit Review") },
                leadingIcon = { Icon(Icons.Default.RateReview, contentDescription = null, tint = ComicYellow) },
                onClick = {
                  showCardMenu = false
                  onOpenReview()
                },
              )
              DropdownMenuItem(
                text = { Text("Delete Series", color = ComicError) },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    tint = ComicError,
                  )
                },
                onClick = {
                  showCardMenu = false
                  onDeleteSeries()
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun ReadingStatusDropdown(
  currentStatus: ReadingStatus,
  onSelect: (ReadingStatus) -> Unit,
  compact: Boolean = false,
  testTag: String,
  modifier: Modifier = Modifier,
) {
  var expanded by remember { mutableStateOf(false) }
  val accent = currentStatus.accentColor()

  Box(modifier = modifier) {
    Surface(
      color = accent.copy(alpha = 0.14f),
      shape = RoundedCornerShape(3.dp),
      modifier =
        Modifier.fillMaxWidth()
          .height(if (compact) 38.dp else 48.dp)
          .border(1.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(3.dp))
          .clip(RoundedCornerShape(3.dp))
          .clickable { expanded = true }
          .testTag(testTag),
    ) {
      Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = currentStatus.label,
          style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge,
          color = accent,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Icon(
          imageVector = Icons.Default.ArrowDropDown,
          contentDescription = "Change reading status",
          tint = accent,
          modifier = Modifier.size(18.dp),
        )
      }
    }

    if (expanded) {
      DropdownMenu(
        expanded = true,
        onDismissRequest = { expanded = false },
      ) {
        ReadingStatus.entries.forEach { option ->
          DropdownMenuItem(
            text = {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Box(
                  modifier =
                    Modifier.size(8.dp)
                      .clip(RoundedCornerShape(4.dp))
                      .background(option.accentColor())
                )
                Text(
                  text = option.label,
                  fontWeight = if (option == currentStatus) FontWeight.Bold else FontWeight.Normal,
                )
              }
            },
            onClick = {
              expanded = false
              onSelect(option)
            },
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesDetailScreen(
  group: SeriesShowcaseGroup,
  chapterSortOrder: ChapterSortOrder,
  progressMap: Map<String, ChapterProgress>,
  isFetching: Boolean,
  allLibraryGenres: List<String>,
  hideStatusBar: Boolean,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
  onChangeChapterSortOrder: (ChapterSortOrder) -> Unit,
  onToggleHideStatusBar: () -> Unit,
  onBack: () -> Unit,
  onFetchOnline: (customQuery: String?, source: MetadataSourceOption) -> Unit,
  onSearchCandidates: suspend (customQuery: String, source: MetadataSourceOption) -> List<MetadataCandidate>,
  onApplyCandidate: (candidate: MetadataCandidate, keepLocalTitle: Boolean) -> Unit,
  onChangeReadingStatus: (ReadingStatus) -> Unit,
  onChangeMainGenre: (String) -> Unit,
  onSaveUserReview: (review: String, rating: Int) -> Unit,
  onPickCoverFromGallery: () -> Unit,
  onSetCoverFromUrl: (String) -> Unit,
  onSetCoverFromChapterPage: (DownloadedChapter, String) -> Unit,
  onListChapterEntriesForCover: suspend (DownloadedChapter) -> List<String>,
  onReadChapter: (DownloadedChapter) -> Unit,
  onDeleteChapter: (DownloadedChapter) -> Unit,
  onDeleteSeries: () -> Unit,
  onUpdateMetadata: (SeriesMetadata) -> Unit,
  onOpenSourceUrl: (String) -> Unit,
  onResumeSeriesDownload: (String) -> Unit = onOpenSourceUrl,
  modifier: Modifier = Modifier,
) {
  BackHandler { onBack() }

  val context = LocalContext.current
  val meta = group.metadata
  val coverPath = meta.coverPath?.takeIf { it.isNotBlank() }
  val detailListState = rememberLazyListState()
  var showDetailMoreMenu by remember { mutableStateOf(false) }
  var showChapterSortMenu by remember { mutableStateOf(false) }
  var expandSynopsis by remember { mutableStateOf(false) }
  var showEditDialog by remember { mutableStateOf(false) }
  var showReviewDialog by remember { mutableStateOf(false) }
  var showOnlineSearchDialog by remember { mutableStateOf(false) }
  var showChangeCoverDialog by remember { mutableStateOf(false) }
  var showMainGenreDropdown by remember { mutableStateOf(false) }
  var pendingDelete by remember { mutableStateOf<DownloadedChapter?>(null) }
  var pendingDeleteSeriesConfirm by remember { mutableStateOf(false) }

  val selectableMainGenres =
    remember(meta.genres, meta.mainGenre, allLibraryGenres) {
      val seriesOwn =
        buildList {
          if (meta.mainGenre.isNotBlank()) add(meta.mainGenre)
          addAll(meta.genres)
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
      if (seriesOwn.isNotEmpty()) seriesOwn else allLibraryGenres
    }

  val displayChapters = group.chapters

  val resumeChapter =
    remember(group.chapters, progressMap) {
      val mostRecentInProgress =
        group.chapters
          .filter { ch ->
            val p = progressMap[ch.id]
            p != null && !p.isCompleted && p.lastReadMillis > 0L
          }
          .maxByOrNull { progressMap[it.id]?.lastReadMillis ?: 0L }
      mostRecentInProgress
        ?: group.chapters.firstOrNull { ch ->
          val prog = progressMap[ch.id]
          prog == null || !prog.isCompleted
        }
        ?: group.chapters.firstOrNull()
    }

  val mainGenreDisplay = meta.mainGenre.ifBlank { meta.genres.firstOrNull() ?: "Pick genre" }
  val dateDisplay = meta.releaseDate.ifBlank { "Unknown" }

  Box(
    modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    contentAlignment = Alignment.TopCenter,
  ) {
    LazyColumn(
      state = detailListState,
      modifier = Modifier.widthIn(max = 860.dp).fillMaxSize(),
      contentPadding = PaddingValues(bottom = 92.dp),
    ) {
      // Hero Showcase Header (solid Material 3)
      item(key = "hero", contentType = "hero") {
        Box(modifier = Modifier.fillMaxWidth()) {
          if (coverPath != null) {
            val backdropReq =
              remember(coverPath) {
                ImageRequest.Builder(context)
                  .data(File(coverPath))
                  .size(320, 440)
                  .scale(Scale.FILL)
                  .precision(Precision.INEXACT)
                  .bitmapConfig(Bitmap.Config.RGB_565)
                  .crossfade(false)
                  .build()
              }
            AsyncImage(
              model = backdropReq,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.matchParentSize().alpha(0.18f),
            )
          }
          Box(
            modifier =
              Modifier.matchParentSize()
                .background(
                  Brush.verticalGradient(
                    listOf(
                      ComicCrimson.copy(alpha = 0.22f),
                      ComicInkBg.copy(alpha = 0.72f),
                      MaterialTheme.colorScheme.background,
                    )
                  )
                )
          )

          Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                  onClick = onBack,
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("detail_back_btn"),
                ) {
                  Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Shelf")
                }
                if (isFetching) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = ComicYellow,
                  )
                }
              }

              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                  onClick = { showChangeCoverDialog = true },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("detail_change_cover_btn"),
                ) {
                  Icon(
                    imageVector = Icons.Default.PhotoCamera,
                    contentDescription = "Change cover image",
                    tint = ComicAmber,
                  )
                }
                IconButton(
                  onClick = { showOnlineSearchDialog = true },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("detail_fetch_online_btn"),
                ) {
                  Icon(
                    imageVector = Icons.Default.TravelExplore,
                    contentDescription = "Search cover & info online",
                    tint = ComicYellow,
                  )
                }
                IconButton(
                  onClick = { showEditDialog = true },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("edit_series_info_btn"),
                ) {
                  Icon(Icons.Default.Edit, contentDescription = "Edit series info")
                }
                Box {
                  IconButton(
                    onClick = { showDetailMoreMenu = true },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("detail_more_menu_btn"),
                  ) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More series actions")
                  }
                  DropdownMenu(
                    expanded = showDetailMoreMenu,
                    onDismissRequest = { showDetailMoreMenu = false },
                  ) {
                    DropdownMenuItem(
                      text = { Text("Write / Edit Review") },
                      leadingIcon = { Icon(Icons.Default.RateReview, contentDescription = null, tint = ComicYellow) },
                      onClick = {
                        showDetailMoreMenu = false
                        showReviewDialog = true
                      },
                    )
                    if (meta.sourceUrl.isNotBlank()) {
                      DropdownMenuItem(
                        text = { Text("Resume Download") },
                        leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null, tint = ComicSuccess) },
                        onClick = {
                          showDetailMoreMenu = false
                          onResumeSeriesDownload(meta.sourceUrl)
                        },
                      )
                      DropdownMenuItem(
                        text = { Text("Open Source") },
                        leadingIcon = { Icon(Icons.Default.Language, contentDescription = null, tint = ComicInfoSky) },
                        onClick = {
                          showDetailMoreMenu = false
                          onOpenSourceUrl(meta.sourceUrl)
                        },
                      )
                    }
                    DropdownMenuItem(
                      text = { Text(if (hideStatusBar) "Show Status Bar" else "Hide Status Bar") },
                      leadingIcon = {
                        Icon(
                          imageVector = if (hideStatusBar) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                          contentDescription = null,
                        )
                      },
                      onClick = {
                        showDetailMoreMenu = false
                        onToggleHideStatusBar()
                      },
                    )
                    DropdownMenuItem(
                      text = { Text("Delete Series", color = ComicError) },
                      leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ComicError) },
                      onClick = {
                        showDetailMoreMenu = false
                        pendingDeleteSeriesConfirm = true
                      },
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(16.dp),
              verticalAlignment = Alignment.Top,
            ) {
              Box(
                modifier =
                  Modifier.width(120.dp)
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(CoverPosterFallbackGradient)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                    .clickable { showChangeCoverDialog = true }
                    .testTag("poster_cover_btn"),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = group.seriesName.take(2).uppercase(),
                  style = MaterialTheme.typography.headlineMedium,
                  color = Color.White,
                )
                if (coverPath != null) {
                  val posterReq =
                    remember(coverPath) {
                      ImageRequest.Builder(context)
                        .data(File(coverPath))
                        .size(420, 588)
                        .scale(Scale.FILL)
                        .precision(Precision.INEXACT)
                        .bitmapConfig(Bitmap.Config.RGB_565)
                        .crossfade(false)
                        .build()
                    }
                  AsyncImage(
                    model = posterReq,
                    contentDescription = "${group.seriesName} poster",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                  )
                }
                Surface(
                  color = Color.Black.copy(alpha = 0.72f),
                  shape = CircleShape,
                  modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                ) {
                  Icon(
                    imageVector = Icons.Default.PhotoCamera,
                    contentDescription = "Change cover",
                    tint = Color.White,
                    modifier = Modifier.padding(6.dp).size(14.dp),
                  )
                }
              }

              Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = group.seriesName,
                  style = MaterialTheme.typography.headlineMedium,
                  color = MaterialTheme.colorScheme.onBackground,
                )
                if (meta.author.isNotBlank()) {
                  Text(
                    text = "By ${meta.author}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ComicYellow,
                  )
                }
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  val chapterCount = group.chapters.size
                  MetaPill(
                    text = if (chapterCount == 1) "1 Chapter" else "$chapterCount Chapters",
                    color = ComicInfoSky,
                  )
                  MetaPill(text = "Date: $dateDisplay", color = ComicYellow)

                  Box {
                    Surface(
                      color = ComicAmber.copy(alpha = 0.16f),
                      shape = RoundedCornerShape(2.dp),
                      modifier =
                        Modifier.border(
                          1.dp,
                          ComicAmber.copy(alpha = 0.50f),
                          RoundedCornerShape(2.dp),
                        )
                          .clip(RoundedCornerShape(2.dp))
                          .clickable(enabled = selectableMainGenres.isNotEmpty()) {
                            showMainGenreDropdown = true
                          }
                          .testTag("main_genre_picker_pill"),
                    ) {
                      Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                      ) {
                        Text(
                          text = "Main: $mainGenreDisplay",
                          style = MaterialTheme.typography.labelSmall,
                          color = ComicAmber,
                          fontFamily = MonoFontFamily,
                        )
                        if (selectableMainGenres.isNotEmpty()) {
                          Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "Pick main genre",
                            tint = ComicAmber,
                            modifier = Modifier.size(16.dp),
                          )
                        }
                      }
                    }

                    DropdownMenu(
                      expanded = showMainGenreDropdown,
                      onDismissRequest = { showMainGenreDropdown = false },
                    ) {
                      selectableMainGenres.forEach { genreOption ->
                        DropdownMenuItem(
                          text = {
                            Row(
                              verticalAlignment = Alignment.CenterVertically,
                              horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                              if (genreOption.equals(meta.mainGenre, ignoreCase = true)) {
                                Icon(
                                  imageVector = Icons.Default.Check,
                                  contentDescription = null,
                                  tint = ComicAmber,
                                  modifier = Modifier.size(16.dp),
                                )
                              }
                              Text(genreOption)
                            }
                          },
                          onClick = {
                            showMainGenreDropdown = false
                            onChangeMainGenre(genreOption)
                          },
                        )
                      }
                    }
                  }

                  if (meta.status.isNotBlank()) {
                    MetaPill(
                      text = meta.status,
                      color =
                        if (meta.status.equals("Completed", true)) ComicSuccess
                        else ComicAmber,
                    )
                  }
                }
                if (meta.metadataSource.isNotBlank()) {
                  Text(
                    text = "Matched via ${meta.metadataSource}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              ReadingStatusDropdown(
                currentStatus = meta.readingStatus,
                onSelect = onChangeReadingStatus,
                compact = false,
                testTag = "detail_status_dropdown",
                modifier = Modifier.weight(0.46f),
              )
              if (resumeChapter != null) {
                Button(
                  onClick = { onReadChapter(resumeChapter) },
                  colors =
                    ButtonDefaults.buttonColors(
                      containerColor = Color.Transparent,
                      contentColor = Color.White,
                    ),
                  contentPadding = PaddingValues(horizontal = 12.dp),
                  modifier =
                    Modifier.weight(0.54f)
                      .height(48.dp)
                      .clip(RoundedCornerShape(4.dp))
                      .background(ComicPrimaryButtonGradient)
                      .testTag("continue_reading_btn"),
                ) {
                  Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text =
                      if (group.completedChapters > 0 || (progressMap[resumeChapter.id]?.lastReadMillis ?: 0L) > 0L) {
                        "Continue • ${resumeChapter.chapterName}"
                      } else {
                        "Read ${resumeChapter.chapterName}"
                      },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Bold,
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              OutlinedButton(
                onClick = { showOnlineSearchDialog = true },
                modifier = Modifier.weight(1f).height(44.dp).testTag("search_online_btn"),
              ) {
                Icon(Icons.Default.TravelExplore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Fetch Web Info", maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              if (meta.sourceUrl.isNotBlank()) {
                FilledTonalButton(
                  onClick = { onResumeSeriesDownload(meta.sourceUrl) },
                  colors =
                    ButtonDefaults.filledTonalButtonColors(
                      containerColor = ComicSuccess.copy(alpha = 0.18f),
                      contentColor = ComicSuccess,
                    ),
                  contentPadding = PaddingValues(horizontal = 12.dp),
                  modifier = Modifier.weight(1f).height(44.dp).testTag("resume_download_btn"),
                ) {
                  Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = "Resume Chapters",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                  )
                }
              }
            }

            if (meta.sourceUrl.isNotBlank()) {
              val sourceHost = remember(meta.sourceUrl) { MangaUtils.extractHost(meta.sourceUrl).ifBlank { meta.sourceUrl } }
              Spacer(modifier = Modifier.height(6.dp))
              Row(
                modifier =
                  Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onOpenSourceUrl(meta.sourceUrl) }
                    .padding(vertical = 3.dp)
                    .testTag("open_source_btn"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.Language,
                  contentDescription = null,
                  tint = ComicInfoSky,
                  modifier = Modifier.size(14.dp),
                )
                Text(
                  text = "Source: $sourceHost • Open in Browser to download remaining chapters",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            if (meta.genres.isNotEmpty()) {
              Spacer(modifier = Modifier.height(12.dp))
              Text(
                text = "GENRES (TAP TO SET MAIN GENRE)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(modifier = Modifier.height(6.dp))
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                meta.genres.forEach { genre ->
                  val isMain = genre.equals(meta.mainGenre, ignoreCase = true)
                  Surface(
                    color =
                      if (isMain) ComicAmber.copy(alpha = 0.16f)
                      else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(3.dp),
                    modifier =
                      Modifier.border(
                        1.dp,
                        if (isMain) ComicAmber.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline,
                        RoundedCornerShape(3.dp),
                      )
                        .clip(RoundedCornerShape(3.dp))
                        .clickable { onChangeMainGenre(genre) },
                  ) {
                    Text(
                      text = if (isMain) "★ $genre" else genre,
                      style = MaterialTheme.typography.labelSmall,
                      color = if (isMain) ComicAmber else MaterialTheme.colorScheme.onSurface,
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                  }
                }
              }
            }

            // Solid Material 3 Synopsis Card
            Spacer(modifier = Modifier.height(14.dp))
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              shape = RoundedCornerShape(4.dp),
              modifier =
                Modifier.fillMaxWidth()
                  .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
            ) {
              Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.fillMaxWidth().height(3.dp).background(ComicBrandGradient))
                Column(modifier = Modifier.padding(14.dp)) {
                  Text(
                    text = "SYNOPSIS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ComicYellow,
                    fontWeight = FontWeight.Bold,
                  )
                  Spacer(modifier = Modifier.height(6.dp))
                  val synopsisText =
                    meta.synopsis.ifBlank {
                      "No synopsis yet. Tap 'Fetch Web Info' above to search online, or tap Edit to fill it in manually."
                    }
                  Text(
                    text = synopsisText,
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                      if (meta.synopsis.isNotBlank()) MaterialTheme.colorScheme.onSurface
                      else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expandSynopsis) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis,
                  )
                  if (meta.synopsis.length > 180) {
                    TextButton(
                      onClick = { expandSynopsis = !expandSynopsis },
                      contentPadding = PaddingValues(0.dp),
                    ) {
                      Text(if (expandSynopsis) "Show less" else "Read more")
                    }
                  }
                }
              }
            }

            // Solid Material 3 My Review Card
            Spacer(modifier = Modifier.height(10.dp))
            Card(
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              shape = RoundedCornerShape(4.dp),
              modifier =
                Modifier.fillMaxWidth()
                  .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                  .clip(RoundedCornerShape(4.dp))
                  .clickable { showReviewDialog = true }
                  .testTag("my_review_card"),
            ) {
              Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.fillMaxWidth().height(3.dp).background(ComicGoldButtonGradient))
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = "MY REVIEW",
                      style = MaterialTheme.typography.labelSmall,
                      color = ComicYellow,
                      fontWeight = FontWeight.Bold,
                    )
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                      for (star in 1..5) {
                        val filled = star <= meta.userRating
                        Icon(
                          imageVector = if (filled) Icons.Default.Star else Icons.Default.StarBorder,
                          contentDescription = null,
                          tint = if (filled) ComicYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                          modifier = Modifier.size(16.dp),
                        )
                      }
                    }
                  }
                  Text(
                    text =
                      meta.userReview.ifBlank {
                        "Tap to write your own review & star rating for this series."
                      },
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                      if (meta.userReview.isNotBlank()) MaterialTheme.colorScheme.onSurface
                      else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }
      }

      // Chapters Header (NO chapter count!)
      item(key = "chapters_header") {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Chapters",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
          )
          Box {
            TextButton(
              onClick = { showChapterSortMenu = true },
              modifier = Modifier.testTag("chapter_sort_order_btn"),
            ) {
              Icon(
                imageVector =
                  if (chapterSortOrder == ChapterSortOrder.ALPHABETICAL ||
                    chapterSortOrder == ChapterSortOrder.ALPHABETICAL_DESC
                  ) Icons.Default.SortByAlpha
                  else Icons.Default.SwapVert,
                contentDescription = "Chapter sort order",
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(chapterSortOrder.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            }
            DropdownMenu(
              expanded = showChapterSortMenu,
              onDismissRequest = { showChapterSortMenu = false },
            ) {
              ChapterSortOrder.entries.forEach { option ->
                DropdownMenuItem(
                  text = {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      if (option == chapterSortOrder) {
                        Icon(
                          imageVector = Icons.Default.Check,
                          contentDescription = null,
                          tint = ComicYellow,
                          modifier = Modifier.size(16.dp),
                        )
                      }
                      Text(
                        text = option.label,
                        fontWeight =
                          if (option == chapterSortOrder) FontWeight.Bold else FontWeight.Normal,
                      )
                    }
                  },
                  onClick = {
                    showChapterSortMenu = false
                    onChangeChapterSortOrder(option)
                  },
                )
              }
            }
          }
        }
      }

      // Chapter Cards (solid Material cards with gradient reading progress fill)
      items(displayChapters, key = { it.id }, contentType = { "chapter_card" }) { chapter ->
        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) {
          ChapterLibraryCard(
            chapter = chapter,
            progress = progressMap[chapter.id],
            onRead = { onReadChapter(chapter) },
            onShare = {
              val uri = Uri.parse(chapter.uriString)
              val shareMime =
                when {
                  chapter.fileName.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
                  chapter.fileName.endsWith(".cbr", ignoreCase = true) ||
                    chapter.fileName.endsWith(".rar", ignoreCase = true) ->
                    "application/vnd.comicbook-rar"
                  else -> "application/vnd.comicbook+zip"
                }
              val shareIntent =
                Intent(Intent.ACTION_SEND).apply {
                  type = shareMime
                  putExtra(Intent.EXTRA_STREAM, uri)
                  addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
              context.startActivity(Intent.createChooser(shareIntent, "Share ${chapter.fileName}"))
            },
            onDelete = { pendingDelete = chapter },
          )
        }
      }
    }
  }

  if (showReviewDialog) {
    SeriesReviewDialog(
      seriesName = group.seriesName,
      initialReview = meta.userReview,
      initialRating = meta.userRating,
      onSave = onSaveUserReview,
      onDismiss = { showReviewDialog = false },
    )
  }

  if (showChangeCoverDialog) {
    ChangeCoverDialog(
      seriesName = group.seriesName,
      chapters = group.chapters,
      storageManager = storageManager,
      cbzReaderCache = cbzReaderCache,
      onListEntries = onListChapterEntriesForCover,
      onPickGallery = {
        showChangeCoverDialog = false
        onPickCoverFromGallery()
      },
      onApplyUrl = { url ->
        showChangeCoverDialog = false
        onSetCoverFromUrl(url)
      },
      onPickChapterPage = { ch, entry ->
        showChangeCoverDialog = false
        onSetCoverFromChapterPage(ch, entry)
      },
      onDismiss = { showChangeCoverDialog = false },
    )
  }

  if (showOnlineSearchDialog) {
    SearchMetadataOnlineDialog(
      seriesName = group.seriesName,
      onDismiss = { showOnlineSearchDialog = false },
      onSearch = { query, source ->
        showOnlineSearchDialog = false
        onFetchOnline(query, source)
      },
      onSearchCandidates = onSearchCandidates,
      onApplyCandidate = { cand, keepLocal ->
        showOnlineSearchDialog = false
        onApplyCandidate(cand, keepLocal)
      },
    )
  }

  if (showEditDialog) {
    EditSeriesInfoDialog(
      metadata = meta,
      allLibraryGenres = allLibraryGenres,
      onChangeCoverClick = {
        showEditDialog = false
        showChangeCoverDialog = true
      },
      onDismiss = { showEditDialog = false },
      onSave = { updated ->
        onUpdateMetadata(updated)
        showEditDialog = false
      },
    )
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Delete chapter?") },
      text = { Text("Remove ${target.fileName} from your device?") },
      confirmButton = {
        TextButton(
          onClick = {
            onDeleteChapter(target)
            pendingDelete = null
          }
        ) {
          Text("Delete", color = ComicError)
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
      },
    )
  }

  if (pendingDeleteSeriesConfirm) {
    DeleteSeriesConfirmationDialog(
      seriesName = group.seriesName,
      onConfirm = {
        pendingDeleteSeriesConfirm = false
        onDeleteSeries()
      },
      onDismiss = { pendingDeleteSeriesConfirm = false },
    )
  }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ChapterLibraryCard(
  chapter: DownloadedChapter,
  progress: ChapterProgress?,
  onRead: () -> Unit,
  onShare: () -> Unit,
  onDelete: () -> Unit,
) {
  var showChapterMenu by remember { mutableStateOf(false) }
  val isCompleted = progress?.isCompleted == true
  val effectiveTotal = if (chapter.pageCount > 0) chapter.pageCount else progress?.totalPages ?: 0
  val fillFraction =
    when {
      isCompleted -> 1f
      progress != null && effectiveTotal > 0 && progress.lastPage > 1 ->
        (progress.lastPage.toFloat() / effectiveTotal.toFloat()).coerceIn(0.08f, 0.96f)
      progress != null && progress.lastReadMillis > 0L -> 0.08f
      else -> 0f
    }

  val borderColor =
    when {
      isCompleted -> ComicSuccess.copy(alpha = 0.55f)
      fillFraction > 0f -> ComicAmber.copy(alpha = 0.52f)
      else -> MaterialTheme.colorScheme.outline
    }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(4.dp),
    modifier =
      Modifier.fillMaxWidth()
        .border(1.dp, borderColor, RoundedCornerShape(4.dp))
        .clip(RoundedCornerShape(4.dp))
        .combinedClickable(
          onClick = onRead,
          onLongClick = { showChapterMenu = true },
        ),
  ) {
    Box(modifier = Modifier.fillMaxWidth()) {
      if (fillFraction > 0f) {
        Box(
          modifier = Modifier.matchParentSize().align(Alignment.CenterStart)
        ) {
          Box(
            modifier =
              Modifier.fillMaxHeight()
                .fillMaxWidth(fillFraction)
                .background(if (isCompleted) ChapterCompletedFillGradient else ChapterInProgressFillGradient)
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            if (isCompleted) {
              Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "Completed",
                tint = ComicSuccess,
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
              text = chapter.chapterName,
              style = MaterialTheme.typography.titleMedium,
              color =
                if (isCompleted) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
          Spacer(modifier = Modifier.height(6.dp))
          val isInProgress =
            !isCompleted && progress != null && (progress.lastPage > 1 || progress.lastReadMillis > 0L)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            if (isInProgress) {
              val currentPg = (progress?.lastPage ?: 1).coerceAtLeast(1)
              MetaPill(
                text =
                  if (effectiveTotal > 0) "$currentPg/$effectiveTotal pages"
                  else "Pg $currentPg",
                color = ComicAmber,
              )
            } else {
              MetaPill(
                text = "${chapter.pageCount} pages",
                color = ComicYellow,
              )
            }
            MetaPill(
              text = MangaUtils.formatBytes(chapter.sizeBytes),
              color = ComicSuccess,
            )
            if (isCompleted) {
              MetaPill(
                text = "Completed",
                color = ComicSuccess,
              )
            }
          }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Button(
          onClick = onRead,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = if (isCompleted) ComicSuccess.copy(alpha = 0.85f) else ComicCrimson,
              contentColor = Color.White,
            ),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          modifier = Modifier.height(42.dp).testTag("read_cbz_btn_${chapter.chapterName}"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.MenuBook,
            contentDescription = stringResource(R.string.cd_read_chapter),
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(if (isCompleted) "Re-read" else "Read", fontWeight = FontWeight.SemiBold)
        }

        Box {
          IconButton(
            onClick = { showChapterMenu = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("chapter_more_btn_${chapter.chapterName}"),
          ) {
            Icon(
              imageVector = Icons.Default.MoreVert,
              contentDescription = "Chapter options",
            )
          }
          if (showChapterMenu) {
            DropdownMenu(
              expanded = true,
              onDismissRequest = { showChapterMenu = false },
            ) {
              DropdownMenuItem(
                text = { Text("Share File") },
                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, tint = ComicYellow) },
                onClick = {
                  showChapterMenu = false
                  onShare()
                },
              )
              DropdownMenuItem(
                text = { Text("Delete Chapter", color = ComicError) },
                leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ComicError) },
                onClick = {
                  showChapterMenu = false
                  onDelete()
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun MetaPill(text: String, color: Color) {
  Surface(
    color = color.copy(alpha = 0.14f),
    shape = RoundedCornerShape(2.dp),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall,
      color = color,
      fontFamily = MonoFontFamily,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}
