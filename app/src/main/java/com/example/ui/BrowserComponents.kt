package com.example.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.BrowserBookmark
import com.example.model.BrowserHistoryEntry
import com.example.model.BrowserTabState
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicGoldButtonGradient
import com.example.ui.theme.ComicInfoSky
import com.example.ui.theme.ComicInkDeep
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BrowserTabsDialog(
  tabs: List<BrowserTabState>,
  activeTabId: String,
  scrapingTabId: String?,
  onSelectTab: (String) -> Unit,
  onNewTab: () -> Unit,
  onCloseTab: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          Icons.Default.Language,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "Browser Tabs (${tabs.size})",
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    },
    text = {
      LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(tabs, key = { it.id }) { tab ->
          val selected = tab.id == activeTabId
          val isScrapingThisTab = tab.id == scrapingTabId
          val borderColor =
            when {
              isScrapingThisTab -> ComicSuccess
              selected -> MaterialTheme.colorScheme.primary
              else -> MaterialTheme.colorScheme.outline
            }
          Card(
            shape = RoundedCornerShape(6.dp),
            colors =
              CardDefaults.cardColors(
                containerColor =
                  if (selected) MaterialTheme.colorScheme.surfaceVariant
                  else MaterialTheme.colorScheme.background
              ),
            modifier =
              Modifier.fillMaxWidth()
                .border(if (selected || isScrapingThisTab) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp))
                .clickable {
                  onSelectTab(tab.id)
                  onDismiss()
                }
                .testTag("browser_tab_row_${tab.id}"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = if (isScrapingThisTab) Icons.Default.Downloading else Icons.Default.Language,
                contentDescription = null,
                tint =
                  when {
                    isScrapingThisTab -> ComicSuccess
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                  },
                modifier = Modifier.size(18.dp),
              )
              Column(modifier = Modifier.weight(1f)) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Text(
                    text = tab.title.ifBlank { "Tab" },
                    style = MaterialTheme.typography.labelLarge,
                    color =
                      if (selected) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                  )
                  if (isScrapingThisTab) {
                    Surface(
                      color = ComicSuccess.copy(alpha = 0.18f),
                      shape = RoundedCornerShape(4.dp),
                    ) {
                      Text(
                        text = "SCRAPING",
                        style = MaterialTheme.typography.labelSmall,
                        color = ComicSuccess,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                      )
                    }
                  }
                }
                Text(
                  text = tab.url,
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              if (tabs.size > 1 && !isScrapingThisTab) {
                IconButton(
                  onClick = { onCloseTab(tab.id) },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("close_tab_btn_${tab.id}"),
                ) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close tab",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                  )
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onNewTab()
          onDismiss()
        },
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = ComicInkDeep),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier =
          Modifier.minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(6.dp))
            .background(ComicGoldButtonGradient)
            .testTag("new_browser_tab_btn"),
      ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text("New Tab", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Close") }
    },
  )
}

@Composable
fun BrowserBookmarksDialog(
  bookmarks: List<BrowserBookmark>,
  currentUrl: String,
  onToggleCurrentBookmark: () -> Unit,
  onOpenBookmark: (String, Boolean) -> Unit,
  onDeleteBookmark: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val isCurrentBookmarked = bookmarks.any { it.url == currentUrl }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          Icons.Default.Bookmark,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "Bookmarks (${bookmarks.size})",
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
        )
        IconButton(
          onClick = onToggleCurrentBookmark,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_current_bookmark_btn"),
        ) {
          Icon(
            imageVector = if (isCurrentBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            contentDescription = if (isCurrentBookmarked) "Remove current bookmark" else "Bookmark current page",
            tint = if (isCurrentBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
          )
        }
      }
    },
    text = {
      if (bookmarks.isEmpty()) {
        Text(
          text = "No bookmarks yet. Tap the bookmark icon above to save the current page.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(bookmarks, key = { it.url }) { bm ->
            Card(
              shape = RoundedCornerShape(4.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
              modifier =
                Modifier.fillMaxWidth()
                  .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                  .clip(RoundedCornerShape(4.dp))
                  .clickable {
                    onOpenBookmark(bm.url, false)
                    onDismiss()
                  },
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = bm.title.ifBlank { Uri.parse(bm.url).host ?: bm.url },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    text = bm.url,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                IconButton(
                  onClick = {
                    onOpenBookmark(bm.url, true)
                    onDismiss()
                  },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(Icons.Default.OpenInNew, contentDescription = "Open in new tab", tint = ComicInfoSky, modifier = Modifier.size(18.dp))
                }
                IconButton(
                  onClick = { onDeleteBookmark(bm.url) },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(Icons.Default.DeleteOutline, contentDescription = "Delete bookmark", tint = ComicError, modifier = Modifier.size(18.dp))
                }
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
fun BrowserHistoryDialog(
  history: List<BrowserHistoryEntry>,
  onOpenUrl: (String, Boolean) -> Unit,
  onDeleteEntry: (Long) -> Unit,
  onClearHistory: () -> Unit,
  onDismiss: () -> Unit,
) {
  val fmt = remember { SimpleDateFormat("MMM d • HH:mm", Locale.US) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Default.History, contentDescription = null, tint = ComicInfoSky, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "History",
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
        )
        if (history.isNotEmpty()) {
          IconButton(
            onClick = onClearHistory,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("clear_browser_history_btn"),
          ) {
            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear history", tint = ComicError)
          }
        }
      }
    },
    text = {
      if (history.isEmpty()) {
        Text(
          text = "Your visited pages will appear here automatically.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(history, key = { it.id }) { entry ->
            Card(
              shape = RoundedCornerShape(4.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
              modifier =
                Modifier.fillMaxWidth()
                  .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                  .clip(RoundedCornerShape(4.dp))
                  .clickable {
                    onOpenUrl(entry.url, false)
                    onDismiss()
                  },
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = entry.title.ifBlank { Uri.parse(entry.url).host ?: entry.url },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Text(
                    text = "${fmt.format(Date(entry.visitedAtMillis))} • ${entry.url}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                IconButton(
                  onClick = {
                    onOpenUrl(entry.url, true)
                    onDismiss()
                  },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(Icons.Default.OpenInNew, contentDescription = "Open in new tab", tint = ComicInfoSky, modifier = Modifier.size(18.dp))
                }
                IconButton(
                  onClick = { onDeleteEntry(entry.id) },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(Icons.Default.Close, contentDescription = "Delete history entry", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                }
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
fun BrowserLinkContextDialog(
  url: String,
  onOpenInNewTab: () -> Unit,
  onOpenInBackgroundTab: () -> Unit,
  onCopyLink: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = Uri.parse(url).host?.removePrefix("www.") ?: "Link Options",
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = url,
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Surface(
          onClick = {
            onOpenInNewTab()
            onDismiss()
          },
          color = MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(6.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
              .minimumInteractiveComponentSize()
              .testTag("link_ctx_open_new_tab_btn"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(Icons.Default.OpenInNew, contentDescription = null, tint = ComicInfoSky, modifier = Modifier.size(20.dp))
            Text(
              text = "Open in new tab",
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }

        Surface(
          onClick = {
            onOpenInBackgroundTab()
            onDismiss()
          },
          color = MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(6.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
              .minimumInteractiveComponentSize()
              .testTag("link_ctx_open_bg_tab_btn"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(Icons.Default.Tab, contentDescription = null, tint = ComicSuccess, modifier = Modifier.size(20.dp))
            Text(
              text = "Open in background tab",
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }

        Surface(
          onClick = {
            onCopyLink()
            onDismiss()
          },
          color = MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(6.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
              .minimumInteractiveComponentSize()
              .testTag("link_ctx_copy_link_btn"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(
              text = "Copy link",
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    },
  )
}

