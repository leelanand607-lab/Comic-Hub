package com.example.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AppDiagnostics
import com.example.model.AppThemeMode
import com.example.model.DownloadRunBenchmark
import com.example.model.DuplicateChapterPolicy
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.ScrapeReliabilityMode
import com.example.model.ScraperUiState
import com.example.scraper.MangaUtils
import com.example.service.ScrapeForegroundService
import com.example.ui.theme.ComicAccentRuleGradient
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicInfoSky
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.ComicTerminalBg
import com.example.ui.theme.ComicYellow
import com.example.ui.theme.LavenderPrimaryLight
import com.example.ui.theme.LightBg
import com.example.ui.theme.LightSurface
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StudioLavender
import com.example.ui.theme.StudioObsidianBg
import com.example.ui.theme.StudioObsidianSurface

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  uiState: ScraperUiState,
  logs: List<LogEntry>,
  lastCrashReport: String?,
  batteryCheckKey: Int = 0,
  onOpenBatteryOptimizationSettings: () -> Unit = {},
  onClose: () -> Unit,
  onSelectThemeMode: (AppThemeMode) -> Unit,
  onSelectParallelChapterLimit: (Int) -> Unit,
  onToggleSyncLatestChapterToBrowser: (Boolean) -> Unit,
  onClearDownloadBenchmarks: () -> Unit,
  exportBenchmarksText: () -> String,
  onSelectReliabilityMode: (ScrapeReliabilityMode) -> Unit,
  onSelectDuplicatePolicy: (DuplicateChapterPolicy) -> Unit,
  onStopAfterChapterChanged: (String) -> Unit,
  onPickFolder: () -> Unit,
  onResetFolder: () -> Unit,
  onToggleCompressHighQuality: (Boolean) -> Unit,
  onToggleAutoFetch: (Boolean) -> Unit,
  onToggleHideStatusBar: () -> Unit,
  onToggleAutoHideBrowserBars: () -> Unit,
  onToggleShowPanelLabels: () -> Unit,
  onToggleDesktopMode: () -> Unit,
  onStartUrlChanged: (String) -> Unit,
  onEmailChanged: (String) -> Unit,
  onPasswordChanged: (String) -> Unit,
  onAutofillInBrowser: () -> Unit,
  onClearAllCaches: () -> Unit,
  onClearCookies: () -> Unit,
  onClearLogs: () -> Unit,
  exportLogsText: () -> String,
  exportFullDebugReport: () -> String,
  onExportLogsToFolder: () -> Unit,
  onExportApkToFolder: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onClose)

  val context = LocalContext.current
  val clipboardManager = LocalClipboardManager.current
  var passwordVisible by remember { mutableStateOf(false) }
  var logsExpanded by remember { mutableStateOf(false) }
  var showDiagnosticsDialog by remember { mutableStateOf(false) }
  val logListState = rememberLazyListState()

  LaunchedEffect(logsExpanded, logs.size) {
    if (logsExpanded && logs.isNotEmpty()) {
      logListState.scrollToItem(logs.lastIndex)
    }
  }

  Surface(
    color = MaterialTheme.colorScheme.background,
    modifier = modifier.fillMaxSize(),
  ) {
    Column(
      modifier =
        Modifier.fillMaxSize()
          .let { if (uiState.hideStatusBar) it else it.statusBarsPadding() }
          .navigationBarsPadding(),
    ) {
      // Dedicated Settings Top Bar
      Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            IconButton(
              onClick = onClose,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("settings_back_btn"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.cd_close_settings),
                tint = MaterialTheme.colorScheme.onSurface,
              )
            }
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
              Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = "Theme, download requirements & maintenance",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(ComicAccentRuleGradient))
        }
      }

      // Scrollable Settings Body
      Box(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
      ) {
        Column(
          modifier =
            Modifier.widthIn(max = 760.dp)
              .fillMaxSize()
              .verticalScroll(rememberScrollState())
              .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          // 1. Appearance & Theme
          SettingsSectionCard(
            title = "APPEARANCE",
            accentColor = MaterialTheme.colorScheme.primary,
          ) {
            Text(
              text = "App Theme",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              AppThemeMode.entries.forEach { mode ->
                val selected = uiState.themeMode == mode
                ThemePreviewOptionCard(
                  mode = mode,
                  selected = selected,
                  onClick = { onSelectThemeMode(mode) },
                  modifier =
                    Modifier.weight(1f)
                      .testTag("theme_mode_${mode.name.lowercase()}"),
                )
              }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = uiState.themeMode.subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(4.dp))

            SettingsSwitchRow(
              title = "Hide system status bar",
              subtitle = "Immersive edge-to-edge browsing and reading",
              checked = uiState.hideStatusBar,
              onCheckedChange = { onToggleHideStatusBar() },
              testTagName = "settings_hide_status_bar_switch",
            )
            SettingsSwitchRow(
              title = "Show page numbers in reader",
              subtitle = "Display subtle panel index labels while reading CBZ/CBR/PDF",
              checked = uiState.showPanelLabels,
              onCheckedChange = { onToggleShowPanelLabels() },
              testTagName = "settings_panel_labels_switch",
            )
          }

          // 2. Download Requirements
          SettingsSectionCard(
            title = "DOWNLOAD REQUIREMENTS",
            accentColor = MaterialTheme.colorScheme.primary,
          ) {
            Text(
              text = "Output Folder",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(4.dp),
                modifier =
                  Modifier.weight(1f)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
              ) {
                Text(
                  text = uiState.outputFolderLabel,
                  style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                  color = MaterialTheme.colorScheme.onBackground,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                )
              }
              FilledTonalButton(
                onClick = onPickFolder,
                modifier = Modifier.height(48.dp).testTag("choose_folder_btn"),
              ) {
                Icon(
                  imageVector = Icons.Default.FolderOpen,
                  contentDescription = stringResource(R.string.cd_choose_folder),
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Browse")
              }
              if (uiState.outputTreeUri != null) {
                IconButton(
                  onClick = onResetFolder,
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("reset_folder_btn"),
                ) {
                  Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = "Reset to default Downloads/PanelRip",
                  )
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
              text = "Mangago Headless Engine",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = "Downloads Mangago chapters completely headlessly in Desktop HTML mode (leaving your Mobile Browser untouched), prefetching 6 chapters ahead over 30 adaptive HTTP/2 workers (AIMD 4–10/host) with RFC-safe alias SNI for underscore CDN hosts and strict complete-only CBZ packing.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
              text = "Parallel Chapter Slots",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              listOf(1, 2, 3).forEach { slotCount ->
                val selected = uiState.parallelChapterLimit == slotCount
                Surface(
                  onClick = { onSelectParallelChapterLimit(slotCount) },
                  color =
                    if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    else MaterialTheme.colorScheme.background,
                  shape = RoundedCornerShape(6.dp),
                  modifier =
                    Modifier.weight(1f)
                      .minimumInteractiveComponentSize()
                      .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color =
                          if (selected) MaterialTheme.colorScheme.primary
                          else MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(6.dp),
                      )
                      .testTag("parallel_chapters_$slotCount"),
                ) {
                  Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                  ) {
                    Text(
                      text = "$slotCount ch",
                      style = MaterialTheme.typography.titleSmall,
                      color =
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                      fontWeight = FontWeight.Bold,
                    )
                    Text(
                      text =
                        when (slotCount) {
                          1 -> "Light RAM"
                          2 -> "Balanced"
                          else -> "Max Speed"
                        },
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(14.dp))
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
              placeholder = { Text("e.g. 50 or 45.5") },
              singleLine = true,
              isError = isStopAlreadyScanned,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              trailingIcon = {
                if (uiState.stopAfterChapter.isNotBlank()) {
                  IconButton(onClick = { onStopAfterChapterChanged("") }) {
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
                        "Chapter ${uiState.stopAfterChapter.trim()} will be the last chapter downloaded once that number appears."
                      else ->
                        "Leave blank to download all remaining chapters in sequence."
                    },
                  color =
                    when {
                      isStopAlreadyScanned -> ComicError
                      parsedStopChapter != null -> MaterialTheme.colorScheme.primary
                      else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                  modifier = Modifier.testTag("settings_stop_chapter_supporting_text"),
                )
              },
              modifier = Modifier.fillMaxWidth().testTag("settings_stop_chapter_input"),
            )

            Spacer(modifier = Modifier.height(12.dp))
            Text(
              text = "Duplicate Chapters",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              DuplicateChapterPolicy.entries.forEach { policy ->
                val selected = uiState.duplicateChapterPolicy == policy
                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .clip(RoundedCornerShape(6.dp))
                      .clickable { onSelectDuplicatePolicy(policy) }
                      .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else Color.Transparent
                      )
                      .padding(horizontal = 8.dp, vertical = 8.dp)
                      .testTag("duplicate_policy_${policy.name.lowercase()}"),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  RadioButton(selected = selected, onClick = null)
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = policy.label,
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.onSurface,
                      fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                      text = policy.description,
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(4.dp))

            SettingsSwitchRow(
              title = "Smart WebP compression",
              subtitle =
                if (uiState.compressHighQuality) {
                  "On — re-encodes large panels to high-quality WebP with dimension verification"
                } else {
                  "Off (recommended) — preserves 100% original untouched image bytes"
                },
              checked = uiState.compressHighQuality,
              onCheckedChange = onToggleCompressHighQuality,
              testTagName = "compress_hq_checkbox",
            )

            SettingsSwitchRow(
              title = "Auto-fetch cover & info on finish",
              subtitle = "Looks up series cover art and genres after downloads complete",
              checked = uiState.autoFetchOnFinish,
              onCheckedChange = onToggleAutoFetch,
              testTagName = "auto_fetch_checkbox",
            )

            Spacer(modifier = Modifier.height(6.dp))
            val batteryUnrestricted =
              remember(batteryCheckKey) {
                ScrapeForegroundService.isIgnoringBatteryOptimizations(context)
              }
            val batteryColor = if (batteryUnrestricted) ComicSuccess else ComicAmber
            Surface(
              onClick = onOpenBatteryOptimizationSettings,
              color = batteryColor.copy(alpha = 0.12f),
              shape = RoundedCornerShape(6.dp),
              modifier =
                Modifier.fillMaxWidth()
                  .border(1.dp, batteryColor.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                  .testTag("settings_battery_unrestricted_btn"),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.BatteryChargingFull,
                  contentDescription = "Unrestricted background downloads",
                  tint = batteryColor,
                  modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text =
                      if (batteryUnrestricted) "Unrestricted background active"
                      else "Allow unrestricted background downloads",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Text(
                    text =
                      if (batteryUnrestricted) "Android won't kill long 50-200+ chapter series downloads."
                      else "Recommended so Android doesn't stop background downloads after ~15 chapters.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Text(
                  text = if (batteryUnrestricted) "OK" else "Set",
                  style = MaterialTheme.typography.labelMedium,
                  color = batteryColor,
                  fontWeight = FontWeight.Bold,
                )
              }
            }
          }

          // 3. Browser, Autofill & Cache Maintenance
          SettingsSectionCard(
            title = "BROWSER & CACHE",
            accentColor = MaterialTheme.colorScheme.tertiary,
          ) {
            OutlinedTextField(
              value = uiState.startUrl,
              onValueChange = onStartUrlChanged,
              label = { Text("Start URL") },
              placeholder = { Text("https://www.mangago.me/") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
              modifier = Modifier.fillMaxWidth().testTag("start_url_input"),
            )

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
              value = uiState.email,
              onValueChange = onEmailChanged,
              label = { Text("Email (optional autofill)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
              modifier = Modifier.fillMaxWidth().testTag("email_input"),
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = uiState.password,
                onValueChange = onPasswordChanged,
                label = { Text("Password (optional autofill)") },
                singleLine = true,
                visualTransformation =
                  if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                  IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                      imageVector =
                        if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                      contentDescription = if (passwordVisible) "Hide password" else "Show password",
                    )
                  }
                },
                modifier = Modifier.weight(1f).testTag("password_input"),
              )
              OutlinedButton(
                onClick = {
                  onAutofillInBrowser()
                  onClose()
                },
                modifier = Modifier.height(52.dp).testTag("autofill_login_btn"),
              ) {
                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Autofill", maxLines = 1)
              }
            }

            Spacer(modifier = Modifier.height(8.dp))

            SettingsSwitchRow(
              title = "Default desktop site mode",
              subtitle = "Off by default (Mobile mode for browsing). Headless downloads automatically fetch Desktop HTML.",
              checked = uiState.desktopMode,
              onCheckedChange = { onToggleDesktopMode() },
              testTagName = "settings_desktop_mode_switch",
            )

            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              FilledTonalButton(
                onClick = onClearAllCaches,
                modifier = Modifier.height(48.dp).testTag("clear_app_caches_btn"),
              ) {
                Icon(
                  imageVector = Icons.Default.CleaningServices,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Clear WebView & Reader Cache")
              }
              OutlinedButton(
                onClick = onClearCookies,
                modifier = Modifier.height(48.dp).testTag("clear_cookies_btn"),
              ) {
                Icon(
                  imageVector = Icons.Default.DeleteSweep,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Clear Cookies")
              }
            }
          }

          // 4. Download Benchmarks & Timing Comparison
          SettingsSectionCard(
            title = "DOWNLOAD BENCHMARKS & TIMING",
            accentColor = MaterialTheme.colorScheme.primary,
          ) {
            if (uiState.downloadBenchmarks.isEmpty()) {
              Text(
                text = "Run any download to record elapsed time, panels/sec, average MB/s, and chapter integrity metrics for Mangago Headless runs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedButton(
                    onClick = { clipboardManager.setText(AnnotatedString(exportBenchmarksText())) },
                    modifier = Modifier.height(40.dp).testTag("copy_benchmarks_btn"),
                  ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Benchmarks")
                  }
                  OutlinedButton(
                    onClick = onClearDownloadBenchmarks,
                    modifier = Modifier.height(40.dp).testTag("clear_benchmarks_btn"),
                  ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear")
                  }
                }
                uiState.downloadBenchmarks.forEach { run ->
                  BenchmarkRunCard(run = run)
                }
              }
            }
          }

          // 5. Hidden Activity Log & Diagnostics (Collapsed by default)
          Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(6.dp),
            modifier =
              Modifier.fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
          ) {
            Column(modifier = Modifier.fillMaxWidth()) {
              Row(
                modifier =
                  Modifier.fillMaxWidth()
                    .clickable { logsExpanded = !logsExpanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("settings_toggle_logs_btn"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.Terminal,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "Activity Log & Diagnostics",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Text(
                    text =
                      if (logsExpanded) "${logs.size} events • Tap to collapse"
                      else "${logs.size} events • Collapsed by default",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Icon(
                  imageVector = if (logsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                  contentDescription = if (logsExpanded) "Collapse logs" else "Expand logs",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              AnimatedVisibility(visible = logsExpanded) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                  verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    OutlinedButton(
                      onClick = { clipboardManager.setText(AnnotatedString(exportLogsText())) },
                      modifier = Modifier.height(40.dp).testTag("copy_logs_btn"),
                    ) {
                      Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Copy")
                    }
                    OutlinedButton(
                      onClick = onClearLogs,
                      modifier = Modifier.height(40.dp).testTag("clear_logs_btn"),
                    ) {
                      Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Clear")
                    }
                    OutlinedButton(
                      onClick = onExportLogsToFolder,
                      modifier = Modifier.height(40.dp).testTag("export_logs_file_btn"),
                    ) {
                      Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Save File")
                    }
                    OutlinedButton(
                      onClick = { showDiagnosticsDialog = true },
                      modifier = Modifier.height(40.dp).testTag("debug_report_btn"),
                    ) {
                      Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(15.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Diagnostics")
                    }
                    OutlinedButton(
                      onClick = onExportApkToFolder,
                      modifier = Modifier.height(40.dp).testTag("export_apk_file_btn"),
                    ) {
                      Icon(Icons.Default.Android, contentDescription = null, modifier = Modifier.size(15.dp))
                      Spacer(modifier = Modifier.width(6.dp))
                      Text("Export APK")
                    }
                  }

                  val exportFolderPath =
                    if (uiState.outputTreeUri != null) "${uiState.outputFolderLabel}/application"
                    else "Downloads/PanelRip/application"
                  Text(
                    text = "Export path: $exportFolderPath",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )

                  Box(
                    modifier =
                      Modifier.fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ComicTerminalBg)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                        .padding(10.dp),
                  ) {
                    if (logs.isEmpty()) {
                      Text(
                        text = "No log events yet.",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                        color = Color(0xFFAEA5BA),
                        modifier = Modifier.align(Alignment.Center),
                      )
                    } else {
                      LazyColumn(
                        state = logListState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                      ) {
                        items(logs, key = { it.id }) { entry ->
                          val color =
                            when (entry.level) {
                              LogLevel.INFO -> Color(0xFFCFD6E6)
                              LogLevel.WARNING -> ComicAmber
                              LogLevel.ERROR -> ComicError
                              LogLevel.SUCCESS -> ComicSuccess
                              LogLevel.CHAPTER -> ComicYellow
                              LogLevel.SYSTEM -> ComicInfoSky
                            }
                          Text(
                            text = "[${entry.timestamp}] [${entry.level.name}] ${entry.message}",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontWeight =
                              if (entry.level == LogLevel.CHAPTER) FontWeight.Bold else FontWeight.Normal,
                            color = color,
                          )
                        }
                      }
                    }
                  }
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(12.dp))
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
private fun ThemePreviewOptionCard(
  mode: AppThemeMode,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val borderColor =
    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
  val bgColor =
    if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    else MaterialTheme.colorScheme.background

  Surface(
    onClick = onClick,
    color = bgColor,
    shape = RoundedCornerShape(8.dp),
    modifier =
      modifier.border(
        width = if (selected) 2.dp else 1.dp,
        color = borderColor,
        shape = RoundedCornerShape(8.dp),
      ),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // Mini swatch preview
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
              when (mode) {
                AppThemeMode.LOGO_DARK -> Brush.horizontalGradient(listOf(StudioObsidianBg, StudioObsidianSurface))
                AppThemeMode.LIGHT -> Brush.horizontalGradient(listOf(LightBg, LightSurface))
                AppThemeMode.SYSTEM -> Brush.horizontalGradient(listOf(StudioObsidianSurface, LightBg))
              }
            )
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(6.dp)),
      ) {
        Box(
          modifier =
            Modifier.align(Alignment.CenterEnd)
              .padding(end = 6.dp)
              .size(14.dp)
              .clip(CircleShape)
              .background(
                when (mode) {
                  AppThemeMode.LOGO_DARK -> StudioLavender
                  AppThemeMode.LIGHT -> LavenderPrimaryLight
                  AppThemeMode.SYSTEM -> StudioLavender
                }
              )
        )
        if (selected) {
          Box(
            modifier =
              Modifier.align(Alignment.CenterStart)
                .padding(start = 6.dp)
                .size(16.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Default.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimary,
              modifier = Modifier.size(11.dp),
            )
          }
        }
      }

      Text(
        text = mode.label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun SettingsSwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTagName: String,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(6.dp))
        .clickable { onCheckedChange(!checked) }
        .padding(vertical = 8.dp)
        .testTag(testTagName),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Medium,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
    )
  }
}

@Composable
private fun BenchmarkRunCard(run: DownloadRunBenchmark) {
  val secPerCh =
    if (run.chaptersSaved > 0) {
      String.format(java.util.Locale.US, "%.1fs/ch", (run.elapsedMs / 1000.0) / run.chaptersSaved)
    } else {
      "—"
    }
  val statusColor = if (run.failedPanels > 0 || run.stoppedEarly) ComicAmber else ComicSuccess
  Surface(
    color = MaterialTheme.colorScheme.background,
    shape = RoundedCornerShape(6.dp),
    modifier =
      Modifier.fillMaxWidth()
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(6.dp)),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = run.methodLabel,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "${run.completedAt} • ${if (run.stoppedEarly) "STOPPED" else "DONE"}",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
          color = statusColor,
        )
      }
      Text(
        text = run.seriesLabel,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "${run.chaptersSaved} ch • ${run.panelsSaved} panels (${run.failedPanels} failed) • ${MangaUtils.formatBytes(run.totalBytes)}",
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = "Time: ${MangaUtils.formatDuration(run.elapsedMs)} • Avg: ${MangaUtils.formatSpeed(run.totalBytes, run.elapsedMs)} • $secPerCh",
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun SettingsSectionCard(
  title: String,
  accentColor: Color,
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
      Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
      ) {
        Text(
          text = "●  $title",
          style = MaterialTheme.typography.labelSmall,
          color = accentColor,
          fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(10.dp))
        content()
      }
    }
  }
}
