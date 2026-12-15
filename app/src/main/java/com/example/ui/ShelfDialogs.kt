package com.example.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.CbzReaderCache
import com.example.data.StorageManager
import com.example.model.DownloadedChapter
import com.example.model.MetadataCandidate
import com.example.model.MetadataSourceOption
import com.example.model.ReadingStatus
import com.example.model.SeriesMetadata
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicCrimson
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicInkBg
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.ComicYellow
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.launch

@Composable
internal fun ManageShelfSourcesDialog(
  outputFolderLabel: String,
  extraFolderUris: Set<String>,
  lastScanLogs: List<String>,
  resolveFolderLabel: (String) -> String,
  onAddFolder: () -> Unit,
  onRemoveFolder: (String) -> Unit,
  onImportCbzFiles: () -> Unit,
  onRescan: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add Titles to Shelf") },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).heightIn(max = 480.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text =
            "Select any folder containing .cbz, .cbr, or .pdf files (or subfolders of series) via 'Internal Storage'. All nested folders are scanned automatically.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Button(
          onClick = onAddFolder,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = ComicCrimson,
              contentColor = Color.White,
            ),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dialog_add_folder_btn"),
        ) {
          Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("Add Folder (e.g. Downloads / Manga)", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = onImportCbzFiles,
            modifier = Modifier.weight(1f).height(46.dp).testTag("dialog_import_cbz_btn"),
          ) {
            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Import Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          OutlinedButton(
            onClick = onRescan,
            modifier = Modifier.weight(1f).height(46.dp).testTag("dialog_rescan_btn"),
          ) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Rescan Now", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }

        Text(
          text = "Active Folders",
          style = MaterialTheme.typography.labelLarge,
          color = ComicYellow,
          modifier = Modifier.padding(top = 4.dp),
        )

        Surface(
          color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
          shape = RoundedCornerShape(3.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Default.FolderOpen,
              contentDescription = null,
              tint = ComicYellow,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = outputFolderLabel,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = "Primary scraper folder",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        extraFolderUris.forEach { uriStr ->
          val label = remember(uriStr) { resolveFolderLabel(uriStr) }
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(3.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier =
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Default.FolderOpen,
                contentDescription = null,
                tint = ComicAmber,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              IconButton(
                onClick = { onRemoveFolder(uriStr) },
                modifier = Modifier.minimumInteractiveComponentSize(),
              ) {
                Icon(
                  imageVector = Icons.Default.DeleteOutline,
                  contentDescription = "Remove folder",
                  tint = ComicError,
                )
              }
            }
          }
        }

        if (lastScanLogs.isNotEmpty()) {
          Text(
            text = "Folder Scan Log",
            style = MaterialTheme.typography.labelLarge,
            color = ComicSuccess,
            modifier = Modifier.padding(top = 4.dp),
          )
          Surface(
            color = ComicInkBg,
            shape = RoundedCornerShape(3.dp),
            modifier =
              Modifier.fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp)),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              lastScanLogs.forEach { line ->
                Text(
                  text = "• $line",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                  color =
                    if ("ERR:" in line || "found 0 " in line || "NO_PERSISTED_PERM" in line)
                      ComicAmber
                    else MaterialTheme.colorScheme.onSurface,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Done") }
    },
  )
}

@Composable
internal fun DeleteSeriesConfirmationDialog(
  seriesName: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Delete series?") },
    text = {
      Text(
        "Delete \"$seriesName\" and all its local chapter files from your device? This will also remove its cover and reading progress."
      )
    },
    confirmButton = {
      TextButton(
        onClick = onConfirm,
        modifier = Modifier.testTag("confirm_delete_series_btn"),
      ) {
        Text("Delete Series", color = ComicError, fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
internal fun QuickReadingStatusDialog(
  seriesName: String,
  currentStatus: ReadingStatus,
  onSelect: (ReadingStatus) -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Reading Status",
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = seriesName,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        ReadingStatus.entries.forEach { option ->
          val accent = option.accentColor()
          val selected = option == currentStatus
          Surface(
            color = if (selected) accent.copy(alpha = 0.22f) else ComicInkBg.copy(alpha = 0.55f),
            shape = RoundedCornerShape(3.dp),
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(3.dp))
                .border(
                  1.dp,
                  if (selected) accent else Color.White.copy(alpha = 0.12f),
                  RoundedCornerShape(3.dp),
                )
                .clickable {
                  onSelect(option)
                  onDismiss()
                },
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Box(
                modifier =
                  Modifier.size(10.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
              )
              Text(
                text = option.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close") }
    },
  )
}

@Composable
internal fun SeriesReviewDialog(
  seriesName: String,
  initialReview: String,
  initialRating: Int,
  onSave: (review: String, rating: Int) -> Unit,
  onDismiss: () -> Unit,
) {
  var rating by remember(initialRating) { mutableIntStateOf(initialRating.coerceIn(0, 5)) }
  var reviewText by remember(initialReview) { mutableStateOf(initialReview) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "My Review",
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = seriesName,
          style = MaterialTheme.typography.bodyMedium,
          color = ComicYellow,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "Tap a star to rate (${if (rating > 0) "$rating / 5" else "Unrated"})",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          for (star in 1..5) {
            val filled = star <= rating
            IconButton(
              onClick = { rating = if (rating == star) 0 else star },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("review_star_$star"),
            ) {
              Icon(
                imageVector = if (filled) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = "Rate $star stars",
                tint = if (filled) ComicYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp),
              )
            }
          }
        }
        OutlinedTextField(
          value = reviewText,
          onValueChange = { reviewText = it },
          label = { Text("Your thoughts, favorite moments, notes...") },
          minLines = 3,
          maxLines = 7,
          modifier = Modifier.fillMaxWidth().testTag("review_text_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onSave(reviewText.trim(), rating)
          onDismiss()
        },
        modifier = Modifier.testTag("save_review_btn"),
      ) {
        Text("Save Review")
      }
    },
    dismissButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (initialReview.isNotBlank() || initialRating > 0) {
          TextButton(
            onClick = {
              onSave("", 0)
              onDismiss()
            },
          ) {
            Text("Clear", color = ComicError)
          }
        }
        TextButton(onClick = onDismiss) { Text("Cancel") }
      }
    },
  )
}

@Composable
internal fun ChangeCoverDialog(
  seriesName: String,
  chapters: List<DownloadedChapter>,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
  onListEntries: suspend (DownloadedChapter) -> List<String>,
  onPickGallery: () -> Unit,
  onApplyUrl: (String) -> Unit,
  onPickChapterPage: (DownloadedChapter, String) -> Unit,
  onDismiss: () -> Unit,
) {
  var coverUrlText by remember { mutableStateOf("") }
  var showPagePicker by remember { mutableStateOf(false) }
  val firstChapter = remember(chapters) { chapters.firstOrNull() }
  var pageEntries by remember { mutableStateOf<List<String>>(emptyList()) }
  var loadingPages by remember { mutableStateOf(false) }

  LaunchedEffect(showPagePicker, firstChapter?.id) {
    if (showPagePicker && firstChapter != null && pageEntries.isEmpty()) {
      loadingPages = true
      pageEntries = onListEntries(firstChapter).take(12)
      loadingPages = false
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Change Cover • $seriesName",
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Button(
          onClick = onPickGallery,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = ComicCrimson,
              contentColor = Color.White,
            ),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("cover_pick_gallery_btn"),
        ) {
          Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text("Choose from Gallery / Photos", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (firstChapter != null) {
          OutlinedButton(
            onClick = { showPagePicker = !showPagePicker },
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("cover_pick_chapter_page_btn"),
          ) {
            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              if (showPagePicker) "Hide ${firstChapter.chapterName} Pages"
              else "Use Page from ${firstChapter.chapterName}",
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        if (showPagePicker && firstChapter != null) {
          if (loadingPages) {
            Box(
              modifier = Modifier.fillMaxWidth().height(90.dp),
              contentAlignment = Alignment.Center,
            ) {
              CircularProgressIndicator(color = ComicYellow, modifier = Modifier.size(24.dp))
            }
          } else if (pageEntries.isNotEmpty()) {
            LazyRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth().height(130.dp),
            ) {
              items(pageEntries, key = { it }) { entry ->
                val bmpState =
                  produceState<Bitmap?>(initialValue = null, key1 = firstChapter.id, key2 = entry) {
                    value =
                      cbzReaderCache.loadBitmap(
                        chapterId = firstChapter.id,
                        uriString = firstChapter.uriString,
                        entryName = entry,
                        targetWidthPx = 420,
                        storageManager = storageManager,
                      )
                  }
                Box(
                  modifier =
                    Modifier.width(88.dp)
                      .height(126.dp)
                      .clip(RoundedCornerShape(3.dp))
                      .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp))
                      .background(ComicInkBg)
                      .clickable { onPickChapterPage(firstChapter, entry) },
                  contentAlignment = Alignment.Center,
                ) {
                  val bmp = bmpState.value?.takeUnless { it.isRecycled }
                  if (bmp != null) {
                    Image(
                      bitmap = bmp.asImageBitmap(),
                      contentDescription = "Page $entry",
                      contentScale = ContentScale.Crop,
                      modifier = Modifier.fillMaxSize(),
                    )
                  } else {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                  }
                }
              }
            }
          }
        }

        OutlinedTextField(
          value = coverUrlText,
          onValueChange = { coverUrlText = it },
          label = { Text("Or paste cover image URL") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("cover_url_input"),
        )
        if (coverUrlText.isNotBlank()) {
          Button(
            onClick = { onApplyUrl(coverUrlText) },
            modifier = Modifier.fillMaxWidth().height(44.dp),
          ) {
            Text("Download & Apply Cover URL", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Close") }
    },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchMetadataOnlineDialog(
  seriesName: String,
  onDismiss: () -> Unit,
  onSearch: (query: String, source: MetadataSourceOption) -> Unit,
  onSearchCandidates: suspend (query: String, source: MetadataSourceOption) -> List<MetadataCandidate>,
  onApplyCandidate: (candidate: MetadataCandidate, keepLocalTitle: Boolean) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var query by remember { mutableStateOf(seriesName) }
  var selectedSource by remember { mutableStateOf(MetadataSourceOption.AUTO) }
  var keepLocalTitle by remember { mutableStateOf(true) }
  var isSearchingMatches by remember { mutableStateOf(false) }
  var hasSearchedMatches by remember { mutableStateOf(false) }
  var candidates by remember { mutableStateOf<List<MetadataCandidate>>(emptyList()) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Fetch Manhwa Info Online") },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).heightIn(max = 500.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text =
            "Search MangaGo, MangaUpdates, Anime-Planet, AniList, MyAnimeList, or MangaDex. Use 'Find Matches' when a manhwa has multiple titles.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          label = { Text("Manhwa title or alias to search") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("online_search_query_input"),
        )
        Text(
          text = "Source",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          MetadataSourceOption.entries.forEach { opt ->
            FilterChip(
              selected = selectedSource == opt,
              onClick = { selectedSource = opt },
              label = { Text(opt.label) },
            )
          }
        }

        Row(
          modifier =
            Modifier.fillMaxWidth().clickable { keepLocalTitle = !keepLocalTitle }.padding(vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(
            checked = keepLocalTitle,
            onCheckedChange = { keepLocalTitle = it },
            modifier = Modifier.testTag("keep_local_title_checkbox"),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = "Keep my title (\"$seriesName\") & apply matched data only",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }

        OutlinedButton(
          onClick = {
            val cleanQ = query.trim()
            if (cleanQ.isBlank()) return@OutlinedButton
            scope.launch {
              isSearchingMatches = true
              hasSearchedMatches = true
              candidates = onSearchCandidates(cleanQ, selectedSource)
              isSearchingMatches = false
            }
          },
          enabled = query.isNotBlank() && !isSearchingMatches,
          modifier = Modifier.fillMaxWidth().height(44.dp).testTag("find_matches_btn"),
        ) {
          if (isSearchingMatches) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Searching ${selectedSource.label}...", maxLines = 1, overflow = TextOverflow.Ellipsis)
          } else {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Find Matches to Pick", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }

        if (hasSearchedMatches && !isSearchingMatches) {
          if (candidates.isEmpty()) {
            Text(
              text = "No matches found for \"$query\". Try an alternative name or switch Source to MangaGo.",
              style = MaterialTheme.typography.bodySmall,
              color = ComicAmber,
            )
          } else {
            Text(
              text = "Matches (${candidates.size}) — tap one to apply",
              style = MaterialTheme.typography.labelLarge,
              color = ComicYellow,
            )
            candidates.forEach { cand ->
              val m = cand.metadata
              Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(4.dp),
                modifier =
                  Modifier.fillMaxWidth()
                    .clickable { onApplyCandidate(cand, keepLocalTitle) }
                    .testTag("candidate_match_card"),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(10.dp),
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Box(
                    modifier =
                      Modifier.width(48.dp)
                        .height(68.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                  ) {
                    if (!m.coverUrl.isNullOrBlank()) {
                      AsyncImage(
                        model = ImageRequest.Builder(context).data(m.coverUrl).crossfade(true).build(),
                        contentDescription = cand.canonicalTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                      )
                    } else {
                      Icon(
                        imageVector = Icons.Default.CollectionsBookmark,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                  Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                  ) {
                    Text(
                      text = cand.canonicalTitle,
                      style = MaterialTheme.typography.titleSmall,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                    if (cand.alternativeTitles.isNotEmpty()) {
                      Text(
                        text = "Aliases: ${cand.alternativeTitles.take(3).joinToString(" / ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                    val infoLine =
                      listOfNotNull(
                        m.metadataSource.ifBlank { null },
                        m.releaseDate.takeIf { it.isNotBlank() },
                        m.mainGenre.takeIf { it.isNotBlank() },
                      ).joinToString(" • ")
                    Text(
                      text = infoLine,
                      style = MaterialTheme.typography.labelSmall,
                      color = ComicYellow,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSearch(query.trim(), selectedSource) },
        enabled = query.isNotBlank(),
        modifier = Modifier.testTag("online_search_confirm_btn"),
      ) {
        Text("Auto Apply")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

@Composable
internal fun EditSeriesInfoDialog(
  metadata: SeriesMetadata,
  allLibraryGenres: List<String>,
  onChangeCoverClick: () -> Unit,
  onDismiss: () -> Unit,
  onSave: (SeriesMetadata) -> Unit,
) {
  var editedSeriesName by remember(metadata.seriesName) { mutableStateOf(metadata.seriesName) }
  var releaseDate by remember { mutableStateOf(metadata.releaseDate) }
  var genresText by remember { mutableStateOf(metadata.genres.joinToString(", ")) }
  var mainGenre by remember {
    mutableStateOf(metadata.mainGenre.ifBlank { metadata.genres.firstOrNull() ?: "" })
  }
  var mainGenreMenuExpanded by remember { mutableStateOf(false) }
  var author by remember { mutableStateOf(metadata.author) }
  var pubStatus by remember { mutableStateOf(metadata.status) }
  var sourceUrl by remember { mutableStateOf(metadata.sourceUrl) }
  var readingStatus by remember { mutableStateOf(metadata.readingStatus) }
  var synopsis by remember { mutableStateOf(metadata.synopsis) }

  val availableGenresForPicker =
    remember(genresText, metadata.genres, allLibraryGenres) {
      val parsed = genresText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
      val own = (parsed + metadata.genres).distinct()
      if (own.isNotEmpty()) own else allLibraryGenres
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Edit ${metadata.seriesName}",
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).heightIn(max = 480.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = editedSeriesName,
          onValueChange = { editedSeriesName = it },
          label = { Text("Series Name / Title") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("edit_dialog_series_name_input"),
        )

        OutlinedButton(
          onClick = onChangeCoverClick,
          modifier = Modifier.fillMaxWidth().height(44.dp),
        ) {
          Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Change Cover Image", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Text(
          text = "Reading Status",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ReadingStatusDropdown(
          currentStatus = readingStatus,
          onSelect = { readingStatus = it },
          compact = true,
          testTag = "edit_dialog_reading_status",
          modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
          value = releaseDate,
          onValueChange = { releaseDate = it },
          label = { Text("Date / Year (e.g. 2022)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = genresText,
          onValueChange = { newText ->
            genresText = newText
            val first = newText.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }
            if (mainGenre.isBlank() && !first.isNullOrBlank()) {
              mainGenre = first
            }
          },
          label = { Text("Genres (comma separated)") },
          modifier = Modifier.fillMaxWidth(),
        )

        Text(
          text = "Main Genre (pick from taken genres)",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(modifier = Modifier.fillMaxWidth()) {
          Surface(
            color = ComicAmber.copy(alpha = 0.14f),
            shape = RoundedCornerShape(3.dp),
            modifier =
              Modifier.fillMaxWidth()
                .height(44.dp)
                .border(1.dp, ComicAmber.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                .clip(RoundedCornerShape(3.dp))
                .clickable(enabled = availableGenresForPicker.isNotEmpty()) {
                  mainGenreMenuExpanded = true
                }
                .testTag("edit_dialog_main_genre_dropdown"),
          ) {
            Row(
              modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text =
                  mainGenre.ifBlank {
                    if (availableGenresForPicker.isEmpty()) "Add genres above first"
                    else "Select main genre"
                  },
                style = MaterialTheme.typography.bodyMedium,
                color = if (mainGenre.isNotBlank()) ComicAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = "Pick main genre",
                tint = ComicAmber,
              )
            }
          }

          DropdownMenu(
            expanded = mainGenreMenuExpanded,
            onDismissRequest = { mainGenreMenuExpanded = false },
          ) {
            availableGenresForPicker.forEach { option ->
              DropdownMenuItem(
                text = { Text(option) },
                onClick = {
                  mainGenre = option
                  mainGenreMenuExpanded = false
                },
              )
            }
          }
        }

        OutlinedTextField(
          value = author,
          onValueChange = { author = it },
          label = { Text("Author / Artist") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = pubStatus,
          onValueChange = { pubStatus = it },
          label = { Text("Release Status (Ongoing / Completed)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = sourceUrl,
          onValueChange = { sourceUrl = it },
          label = { Text("Source URL (for resuming downloads)") },
          placeholder = { Text("https://...") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("edit_dialog_source_url_input"),
        )
        OutlinedTextField(
          value = synopsis,
          onValueChange = { synopsis = it },
          label = { Text("Synopsis") },
          minLines = 3,
          maxLines = 6,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val parsedGenres =
            genresText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
          val chosenMain = mainGenre.trim().ifBlank { parsedGenres.firstOrNull() ?: "" }
          if (chosenMain.isNotEmpty() && parsedGenres.none { it.equals(chosenMain, ignoreCase = true) }) {
            parsedGenres.add(0, chosenMain)
          }
          onSave(
            metadata.copy(
              seriesName = editedSeriesName.trim().ifBlank { metadata.seriesName },
              releaseDate = releaseDate.trim(),
              mainGenre = chosenMain,
              genres = parsedGenres,
              author = author.trim(),
              status = pubStatus.trim(),
              sourceUrl = sourceUrl.trim(),
              readingStatus = readingStatus,
              synopsis = synopsis.trim(),
            )
          )
        }
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}
