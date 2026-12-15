package com.example.ui

import android.content.Intent
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AppDiagnostics
import com.example.model.DownloadProcessMethod
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.PipelineSlotStatus
import com.example.model.PipelineStage
import com.example.model.ScrapeReliabilityMode
import com.example.model.ScraperUiState
import com.example.scraper.MangaUtils
import com.example.service.ScrapeForegroundService
import com.example.service.ScrapeNotificationCoordinator
import com.example.ui.theme.ComicAccentRuleGradient
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicBrandGradient
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicGoldButtonGradient
import com.example.ui.theme.ComicInfoSky
import com.example.ui.theme.ComicInkDeep
import com.example.ui.theme.ComicPrimaryButtonGradient
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.ComicSuccessGradient
import com.example.ui.theme.ComicTerminalBg
import com.example.ui.theme.MonoFontFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScraperScreen(
  uiState: ScraperUiState,
  logs: List<LogEntry>,
  lastCrashReport: String?,
  notificationCheckKey: Int = 0,
  onOpenSettings: () -> Unit,
  onOpenNotificationOrLiveAlertSettings: () -> Unit = {},
  onOpenBatteryOptimizationSettings: () -> Unit = {},
  onDismissCrashReport: () -> Unit,
  onStopAfterChapterChanged: (String) -> Unit,
  onOpenBrowserLogin: () -> Unit,
  onOpenBrowserTab: () -> Unit = onOpenBrowserLogin,
  onStartScraping: () -> Unit,
  onTogglePause: () -> Unit,
  onStopScraping: () -> Unit,
  onRemoveQueuedSeries: (String) -> Unit = {},
  onClearLogs: () -> Unit = {},
  exportLogsText: () -> String = {
    logs.joinToString("\n") { "[${it.timestamp}] [${it.level.name}] ${it.message}" }
  },
  exportFullDebugReport: () -> String,
  onExportLogsToFolder: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val clipboardManager = LocalClipboardManager.current
  val context = LocalContext.current
  var showDiagnosticsDialog by remember { mutableStateOf(false) }
  var logsExpanded by rememberSaveable { mutableStateOf(false) }
  val logListState = rememberLazyListState()

  LaunchedEffect(logsExpanded, logs.size) {
    if (logsExpanded && logs.isNotEmpty()) {
      logListState.scrollToItem(logs.lastIndex)
    }
  }

  Box(
    modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier =
        Modifier.widthIn(max = 760.dp)
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // Header Banner with cleaned Comic Hub Logo and Settings gear
      Column {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Image(
            painter = painterResource(id = R.drawable.ic_comic_hub_logo),
            contentDescription = stringResource(R.string.cd_app_logo),
            contentScale = ContentScale.Crop,
            modifier =
              Modifier.size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)),
          )
          Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = "Comic",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = " Hub",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
              )
            }
            val methodSubtitle =
              "Mangago Headless (${uiState.parallelChapterLimit}x) • Desktop HTML & Strict Complete-Only"
            Text(
              text = methodSubtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("scraper_open_settings_btn"),
          ) {
            Icon(
              imageVector = Icons.Default.Settings,
              contentDescription = stringResource(R.string.cd_open_settings),
              tint = MaterialTheme.colorScheme.onBackground,
            )
          }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .height(2.5.dp)
              .clip(RoundedCornerShape(2.dp))
              .background(ComicAccentRuleGradient)
        )
      }

      if (!lastCrashReport.isNullOrBlank()) {
        Card(
          colors = CardDefaults.cardColors(containerColor = ComicError.copy(alpha = 0.14f)),
          shape = RoundedCornerShape(6.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(1.dp, ComicError.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
              .testTag("crash_report_banner"),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = ComicError,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = "Previous Crash Captured",
                style = MaterialTheme.typography.titleSmall,
                color = ComicError,
                fontWeight = FontWeight.Bold,
              )
            }
            Text(
              text = lastCrashReport.lineSequence().take(4).joinToString("\n"),
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 4,
              overflow = TextOverflow.Ellipsis,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              FilledTonalButton(
                onClick = { showDiagnosticsDialog = true },
                modifier = Modifier.height(42.dp).testTag("view_crash_report_btn"),
              ) {
                Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("View & Copy Report")
              }
              OutlinedButton(
                onClick = onDismissCrashReport,
                modifier = Modifier.height(42.dp).testTag("dismiss_crash_report_btn"),
              ) {
                Text("Dismiss")
              }
            }
          }
        }
      }

      // 1. Download Target & Active Requirements Card
      StudioCard(
        title = "DOWNLOAD TARGET",
        accentColor = MaterialTheme.colorScheme.primary,
        headerActions = {
          TextButton(
            onClick = onOpenSettings,
            modifier = Modifier.testTag("target_card_settings_btn"),
          ) {
            Text(
              text = "Settings",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.SemiBold,
            )
          }
        },
      ) {
        val parsedStopChapter = remember(uiState.stopAfterChapter) {
          MangaUtils.parseTargetStopChapter(uiState.stopAfterChapter)
        }
        val isStopAlreadyScanned =
          remember(
            parsedStopChapter,
            uiState.scannedChapterNumbers,
            uiState.isRunning,
            uiState.pageTitle,
            uiState.browserUrl,
          ) {
            MangaUtils.isStopChapterAlreadyScanned(
              targetChapter = parsedStopChapter,
              scannedChapterNumbers = uiState.scannedChapterNumbers,
              isRunning = uiState.isRunning,
              browserPageTitle = uiState.pageTitle,
              browserUrl = uiState.browserUrl,
            )
          }
        OutlinedTextField(
          value = uiState.stopAfterChapter,
          onValueChange = onStopAfterChapterChanged,
          label = { Text("Target Last Chapter # (optional)") },
          placeholder = { Text("e.g. 50 or 45.5 — leave blank for all") },
          singleLine = true,
          isError = isStopAlreadyScanned,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          trailingIcon = {
            if (uiState.stopAfterChapter.isNotBlank()) {
              IconButton(
                onClick = { onStopAfterChapterChanged("") },
                modifier = Modifier.testTag("clear_stop_chapter_btn"),
              ) {
                Icon(Icons.Default.Close, contentDescription = "Clear stop chapter")
              }
            }
          },
          supportingText = {
            Text(
              text =
                when {
                  isStopAlreadyScanned ->
                    "Chapter ${uiState.stopAfterChapter.trim()} has already been scanned. Enter a later chapter."
                  parsedStopChapter != null ->
                    "Chapter ${uiState.stopAfterChapter.trim()} will be the last chapter downloaded once it appears."
                  else ->
                    "Enter a chapter number; once it appears, it downloads completely and stops."
                },
              color =
                when {
                  isStopAlreadyScanned -> ComicError
                  parsedStopChapter != null -> MaterialTheme.colorScheme.primary
                  else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
              modifier = Modifier.testTag("stop_after_chapter_supporting_text"),
            )
          },
          modifier = Modifier.fillMaxWidth().testTag("stop_after_chapter_input"),
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Quick-glance active requirements chips (tap to customize in Settings)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          RequirementSummaryPill(
            label = "Mangago Headless (${uiState.parallelChapterLimit}x)",
            accent = MaterialTheme.colorScheme.primary,
            onClick = onOpenSettings,
          )
          RequirementSummaryPill(
            label = "Strict Complete-Only",
            accent = ComicSuccess,
            onClick = onOpenSettings,
          )
          RequirementSummaryPill(
            label = if (uiState.compressHighQuality) "Smart WebP" else "Original Bytes",
            accent = MaterialTheme.colorScheme.tertiary,
            onClick = onOpenSettings,
          )
          RequirementSummaryPill(
            label = uiState.duplicateChapterPolicy.label,
            accent = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onOpenSettings,
          )
          RequirementSummaryPill(
            label = uiState.outputFolderLabel,
            accent = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onOpenSettings,
          )
        }
      }

      // 2. Progress & Controls Card
      StudioCard(title = "PROGRESS", accentColor = MaterialTheme.colorScheme.primary) {
        val chapterHeadline =
          if (uiState.currentChapter.isNotBlank()) {
            "${uiState.currentSeries}  -  ${uiState.currentChapter}"
          } else {
            uiState.currentSeries
          }

        Text(
          text = chapterHeadline,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(10.dp))

        val pct =
          if (uiState.progressTotal > 0) {
            ((uiState.progressCurrent * 100f) / uiState.progressTotal).toInt().coerceIn(0, 100)
          } else {
            0
          }
        val fraction =
          if (uiState.progressTotal > 0) {
            (uiState.progressCurrent.toFloat() / uiState.progressTotal).coerceIn(0f, 1f)
          } else {
            0f
          }
        val isDone = uiState.progressTotal > 0 && uiState.progressCurrent >= uiState.progressTotal

        Box(
          modifier =
            Modifier.fillMaxWidth()
              .height(12.dp)
              .clip(RoundedCornerShape(3.dp))
              .background(MaterialTheme.colorScheme.surfaceVariant)
              .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(3.dp))
        ) {
          if (fraction > 0f) {
            Box(
              modifier =
                Modifier.fillMaxWidth(fraction)
                  .height(12.dp)
                  .background(if (isDone) ComicSuccessGradient else ComicBrandGradient)
            )
          }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uiState.statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "Chapters: ${uiState.chaptersDone}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
          )
          Spacer(modifier = Modifier.width(10.dp))
          Text(
            text = "$pct%",
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = MonoFontFamily),
            color = if (isDone) ComicSuccess else MaterialTheme.colorScheme.primary,
          )
        }

        AnimatedVisibility(
          visible = uiState.isRunning && uiState.isCloudflareActive && uiState.isPaused,
          enter = expandVertically() + fadeIn(),
          exit = shrinkVertically() + fadeOut(),
        ) {
          Surface(
            color = ComicAmber.copy(alpha = 0.16f),
            shape = RoundedCornerShape(6.dp),
            modifier =
              Modifier.fillMaxWidth()
                .padding(top = 12.dp)
                .border(1.dp, ComicAmber.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                .testTag("cloudflare_manual_prompt_banner"),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.Warning,
                  contentDescription = null,
                  tint = ComicAmber,
                  modifier = Modifier.size(18.dp),
                )
                Text(
                  text = "Cloudflare Verification Needed",
                  style = MaterialTheme.typography.titleSmall,
                  color = ComicAmber,
                  fontWeight = FontWeight.Bold,
                )
              }
              Text(
                text = "Solve the check in the Browser tab, then tap Resume to refresh cookies and continue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                OutlinedButton(
                  onClick = onOpenBrowserTab,
                  modifier = Modifier.weight(1f).height(44.dp).testTag("cf_open_browser_btn"),
                ) {
                  Text("Open Browser")
                }
                Button(
                  onClick = onTogglePause,
                  colors =
                    ButtonDefaults.buttonColors(
                      containerColor = ComicAmber,
                      contentColor = ComicInkDeep,
                    ),
                  modifier = Modifier.weight(1f).height(44.dp).testTag("cf_resume_btn"),
                ) {
                  Text("Resume", fontWeight = FontWeight.Bold)
                }
              }
            }
          }
        }

        AnimatedVisibility(
          visible = uiState.isRunning && uiState.activePipelineSlots.isNotEmpty(),
          enter = expandVertically() + fadeIn(),
          exit = shrinkVertically() + fadeOut(),
        ) {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .padding(top = 12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                .padding(10.dp)
                .testTag("active_pipeline_strip"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = "ACTIVE PIPELINE • ${uiState.activePipelineSlots.size} ACTIVE",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = "Headless HTTP/2",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            uiState.activePipelineSlots.forEach { slot ->
              PipelineSlotRow(slot = slot)
            }
          }
        }

        AnimatedVisibility(
          visible = uiState.queuedSeries.isNotEmpty(),
          enter = expandVertically() + fadeIn(),
          exit = shrinkVertically() + fadeOut(),
        ) {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("queued_series_strip"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "UP NEXT IN QUEUE (${uiState.queuedSeries.size})",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.tertiary,
              fontWeight = FontWeight.Bold,
            )
            uiState.queuedSeries.forEachIndexed { idx, item ->
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "${idx + 1}. ${item.title}",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                IconButton(
                  onClick = { onRemoveQueuedSeries(item.id) },
                  modifier = Modifier.size(36.dp).testTag("remove_queued_series_${idx}"),
                ) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove ${item.title} from queue",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                  )
                }
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Button(
              onClick = onOpenBrowserLogin,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = Color.Transparent,
                  contentColor = Color.White,
                ),
              contentPadding = PaddingValues(horizontal = 12.dp),
              modifier =
                Modifier.weight(1f)
                  .height(48.dp)
                  .clip(RoundedCornerShape(6.dp))
                  .background(ComicPrimaryButtonGradient)
                  .testTag("open_browser_login_btn"),
            ) {
              Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("1. Open Browser", maxLines = 1, fontWeight = FontWeight.SemiBold)
            }

            Button(
              onClick = onStartScraping,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = Color.Transparent,
                  contentColor = ComicInkDeep,
                ),
              contentPadding = PaddingValues(horizontal = 12.dp),
              modifier =
                Modifier.weight(1f)
                  .height(48.dp)
                  .clip(RoundedCornerShape(6.dp))
                  .background(ComicGoldButtonGradient)
                  .testTag("start_scrape_btn"),
            ) {
              Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (uiState.isRunning) "Switch / Queue" else "2. Start Scraping",
                maxLines = 1,
                fontWeight = FontWeight.Bold,
              )
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            FilledTonalButton(
              onClick = onTogglePause,
              enabled = uiState.isRunning,
              colors =
                ButtonDefaults.filledTonalButtonColors(
                  containerColor = MaterialTheme.colorScheme.primaryContainer,
                  contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
              modifier = Modifier.weight(1f).height(48.dp).testTag("pause_scrape_btn"),
            ) {
              Icon(
                if (uiState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(if (uiState.isPaused) "Resume" else "Pause", maxLines = 1)
            }

            Button(
              onClick = onStopScraping,
              enabled = uiState.isRunning,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = ComicError,
                  contentColor = ComicInkDeep,
                ),
              modifier = Modifier.weight(1f).height(48.dp).testTag("stop_scrape_btn"),
            ) {
              Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Stop", maxLines = 1, fontWeight = FontWeight.Bold)
            }
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val notifAllowed =
          remember(notificationCheckKey, uiState.isRunning) {
            ScrapeNotificationCoordinator.hasNotificationPermission(context)
          }
        val liveAlertsAllowed =
          remember(notificationCheckKey, uiState.isRunning) {
            ScrapeNotificationCoordinator.canPostLiveAlerts(context)
          }
        val isAndroid16Plus = Build.VERSION.SDK_INT >= 36
        val bannerColor =
          when {
            !notifAllowed -> ComicAmber
            isAndroid16Plus && !liveAlertsAllowed -> MaterialTheme.colorScheme.primary
            else -> ComicSuccess
          }
        val bannerLabel =
          when {
            !notifAllowed -> "Notifications off • Tap to allow background progress"
            isAndroid16Plus && !liveAlertsAllowed ->
              "Enable Live Alerts / Live Updates in Settings for status-bar pill"
            uiState.isRunning && isAndroid16Plus ->
              "Background download active • Live Alert & progress notification on"
            uiState.isRunning -> "Background download service & notification active"
            isAndroid16Plus -> "Background service & Live Alerts ready"
            else -> "Background service & progress notification ready"
          }

        Surface(
          onClick = onOpenNotificationOrLiveAlertSettings,
          color = bannerColor.copy(alpha = 0.12f),
          shape = RoundedCornerShape(4.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(1.dp, bannerColor.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
              .testTag("live_alert_status_btn"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Default.NotificationsActive,
              contentDescription = "Background notification and Live Alerts settings",
              tint = bannerColor,
              modifier = Modifier.size(18.dp),
            )
            Text(
              text = bannerLabel,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
              fontWeight = FontWeight.Medium,
              modifier = Modifier.weight(1f),
            )
            if (!notifAllowed || (isAndroid16Plus && !liveAlertsAllowed)) {
              Text(
                text = if (!notifAllowed) "Allow" else "Settings",
                style = MaterialTheme.typography.labelMedium,
                color = bannerColor,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }

        val batteryUnrestricted =
          remember(notificationCheckKey, uiState.isRunning) {
            ScrapeForegroundService.isIgnoringBatteryOptimizations(context)
          }
        if (!batteryUnrestricted) {
          Spacer(modifier = Modifier.height(8.dp))
          Surface(
            onClick = onOpenBatteryOptimizationSettings,
            color = ComicAmber.copy(alpha = 0.14f),
            shape = RoundedCornerShape(4.dp),
            modifier =
              Modifier.fillMaxWidth()
                .border(1.dp, ComicAmber.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .testTag("battery_unrestricted_banner_btn"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Default.BatteryChargingFull,
                contentDescription = "Allow unrestricted background downloads",
                tint = ComicAmber,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = "Battery saver may stop long series after ~15 ch • Set Comic Hub to Unrestricted",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = "Allow",
                style = MaterialTheme.typography.labelMedium,
                color = ComicAmber,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }
      }

      // 3. Inline Collapsible Activity Log (Hidden by default; expands on button click)
      val latestLogMessage = logs.lastOrNull()?.message
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(6.dp),
        modifier =
          Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
            .testTag("scraper_logs_card"),
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clickable { logsExpanded = !logsExpanded }
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("scraper_logs_peek_btn"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Default.Terminal,
              contentDescription = null,
              tint = if (logsExpanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Activity Log • ${logs.size} events",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
              )
              if (!logsExpanded && !latestLogMessage.isNullOrBlank()) {
                Text(
                  text = latestLogMessage,
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
            TextButton(
              onClick = { logsExpanded = !logsExpanded },
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.minimumInteractiveComponentSize().testTag("scraper_logs_toggle_btn"),
            ) {
              Text(
                text = if (logsExpanded) "Hide" else "Show",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
              )
              Spacer(modifier = Modifier.width(2.dp))
              Icon(
                imageVector = if (logsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (logsExpanded) "Hide activity log" else "Show activity log",
                modifier = Modifier.size(18.dp),
              )
            }
          }

          AnimatedVisibility(
            visible = logsExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))

              FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                OutlinedButton(
                  onClick = { clipboardManager.setText(AnnotatedString(exportLogsText())) },
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.height(34.dp).testTag("scraper_logs_copy_btn"),
                ) {
                  Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Copy", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                  onClick = onExportLogsToFolder,
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.height(34.dp).testTag("scraper_logs_save_btn"),
                ) {
                  Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(14.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Save File", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                  onClick = { showDiagnosticsDialog = true },
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.height(34.dp).testTag("scraper_logs_diag_btn"),
                ) {
                  Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(14.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Diagnostics", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                  onClick = onClearLogs,
                  enabled = logs.isNotEmpty(),
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.height(34.dp).testTag("scraper_logs_clear_btn"),
                ) {
                  Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(14.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Clear", style = MaterialTheme.typography.labelSmall)
                }
              }

              Box(
                modifier =
                  Modifier.fillMaxWidth()
                    .height(230.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ComicTerminalBg)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(10.dp)
                    .testTag("scraper_logs_terminal"),
              ) {
                if (logs.isEmpty()) {
                  Text(
                    text = "No download events yet. Start scraping to view live chapter timing, speed, and verification logs.",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = Color(0xFF9EA4BA),
                  )
                } else {
                  LazyColumn(
                    state = logListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    items(logs, key = { it.id }) { entry ->
                      val levelColor =
                        when (entry.level) {
                          LogLevel.SUCCESS -> ComicSuccess
                          LogLevel.CHAPTER -> MaterialTheme.colorScheme.primary
                          LogLevel.WARNING -> ComicAmber
                          LogLevel.ERROR -> ComicError
                          LogLevel.SYSTEM -> ComicInfoSky
                          LogLevel.INFO -> Color(0xFFE0E3F0)
                        }
                      Text(
                        text = "[${entry.timestamp}] ${entry.message}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = levelColor,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (showDiagnosticsDialog) {
    val reportText = remember(showDiagnosticsDialog, logs.size, lastCrashReport) {
      exportFullDebugReport()
    }
    AlertDialog(
      onDismissRequest = { showDiagnosticsDialog = false },
      title = {
        Column {
          Text("Diagnostic & Crash Report")
          Text(
            text = AppDiagnostics.memorySummary(),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
            color = MaterialTheme.colorScheme.primary,
          )
        }
      },
      text = {
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .heightIn(min = 180.dp, max = 360.dp)
              .clip(RoundedCornerShape(4.dp))
              .background(ComicTerminalBg)
              .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
              .verticalScroll(rememberScrollState())
              .padding(10.dp),
        ) {
          Text(
            text = reportText,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = Color(0xFFCFD2E6),
          )
        }
      },
      confirmButton = {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          OutlinedButton(
            onClick = {
              onExportLogsToFolder()
              showDiagnosticsDialog = false
            },
            modifier = Modifier.testTag("dialog_export_logs_btn"),
          ) {
            Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Save")
          }
          OutlinedButton(
            onClick = {
              val shareIntent =
                Intent(Intent.ACTION_SEND).apply {
                  type = "text/plain"
                  putExtra(Intent.EXTRA_SUBJECT, "Comic Hub Diagnostic Report")
                  putExtra(Intent.EXTRA_TEXT, reportText)
                }
              context.startActivity(Intent.createChooser(shareIntent, "Share Diagnostic Report"))
            },
          ) {
            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Share")
          }
          Button(
            onClick = {
              clipboardManager.setText(AnnotatedString(reportText))
              showDiagnosticsDialog = false
            },
          ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Copy All")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { showDiagnosticsDialog = false }) {
          Text("Close")
        }
      },
    )
  }
}

@Composable
private fun PipelineSlotRow(slot: PipelineSlotStatus) {
  val stageColor =
    when (slot.stage) {
      PipelineStage.PRELOADING -> ComicInfoSky
      PipelineStage.SCANNING -> MaterialTheme.colorScheme.primary
      PipelineStage.DOWNLOADING -> MaterialTheme.colorScheme.tertiary
      PipelineStage.RECOVERING -> ComicAmber
      PipelineStage.PACKING -> ComicSuccess
    }
  val stageBadge =
    when (slot.stage) {
      PipelineStage.PRELOADING -> "PRELOAD"
      PipelineStage.SCANNING -> "SCAN"
      PipelineStage.DOWNLOADING -> "DL"
      PipelineStage.RECOVERING -> "RETRY"
      PipelineStage.PACKING -> "CBZ"
    }
  val slotFraction =
    when {
      slot.stage == PipelineStage.PACKING -> 1f
      slot.progressTotal > 0 -> (slot.progressCurrent.toFloat() / slot.progressTotal).coerceIn(0f, 1f)
      else -> 0f
    }
  val counterLabel =
    when {
      slot.stage == PipelineStage.PRELOADING -> "loading"
      slot.stage == PipelineStage.PACKING -> "packing"
      slot.progressTotal > 0 -> "${slot.progressCurrent}/${slot.progressTotal}"
      else -> "..."
    }

  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Box(
        modifier =
          Modifier.clip(RoundedCornerShape(3.dp))
            .background(stageColor.copy(alpha = 0.16f))
            .border(1.dp, stageColor.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
      ) {
        Text(
          text = stageBadge,
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily, fontSize = 10.sp),
          color = stageColor,
          fontWeight = FontWeight.Bold,
        )
      }
      Text(
        text = slot.chapterName.ifBlank { slot.chapterKey },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = counterLabel,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
        color = stageColor,
      )
    }
    Box(
      modifier =
        Modifier.fillMaxWidth()
          .height(4.dp)
          .clip(RoundedCornerShape(2.dp))
          .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)),
    ) {
      if (slotFraction > 0f) {
        Box(
          modifier =
            Modifier.fillMaxWidth(slotFraction)
              .height(4.dp)
              .background(
                if (slot.stage == PipelineStage.PACKING) ComicSuccessGradient
                else Brush.horizontalGradient(listOf(stageColor.copy(alpha = 0.8f), stageColor))
              )
        )
      }
    }
  }
}

@Composable
private fun RequirementSummaryPill(
  label: String,
  accent: Color,
  onClick: () -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
    shape = RoundedCornerShape(4.dp),
    modifier =
      Modifier.clip(RoundedCornerShape(4.dp))
        .clickable(onClick = onClick)
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(4.dp)),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = accent,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}

@Composable
private fun StudioCard(
  title: String,
  accentColor: Color,
  headerActions: @Composable (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(6.dp),
    modifier =
      Modifier.fillMaxWidth()
        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(2.5.dp)
            .background(
              Brush.horizontalGradient(
                listOf(accentColor, accentColor.copy(alpha = 0.55f), accentColor.copy(alpha = 0.15f))
              )
            )
      )
      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "●  $title",
          style = MaterialTheme.typography.labelSmall,
          color = accentColor,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        headerActions?.invoke()
      }
      Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 4.dp)) {
        content()
      }
    }
  }
}
