package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ScrapeNotificationSnapshot(
  val isRunning: Boolean = false,
  val isPaused: Boolean = false,
  val cloudflareActive: Boolean = false,
  val series: String = "Comic Hub",
  val chapter: String = "",
  val statusText: String = "Preparing download...",
  val progressCurrent: Int = 0,
  val progressTotal: Int = 0,
  val chaptersDone: Int = 0,
  val startedAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Coordinates background scraping state between [com.example.ui.MainViewModel] and
 * [ScrapeForegroundService], and builds both Android 16 Promoted Live Updates
 * (supported by OnePlus OxygenOS 16 Live Alerts) and standard progress notifications.
 */
object ScrapeNotificationCoordinator {
  const val CHANNEL_LIVE_ID = "comic_download_live"
  const val CHANNEL_DONE_ID = "comic_download_done"
  const val NOTIF_LIVE_ID = 2001
  const val NOTIF_DONE_ID = 2002

  const val EXTRA_OPEN_TAB = "extra_open_tab"
  const val TAB_SCRAPER = "SCRAPER"
  const val TAB_BROWSER = "BROWSER"
  const val TAB_LIBRARY = "LIBRARY"

  private const val ACCENT_CRIMSON = 0xFFEF4444.toInt()
  private const val ACCENT_AMBER = 0xFFF59E0B.toInt()
  private const val ACCENT_GREEN = 0xFF22C55E.toInt()

  private val _state = MutableStateFlow(ScrapeNotificationSnapshot())
  val state: StateFlow<ScrapeNotificationSnapshot> = _state.asStateFlow()

  @Volatile private var onPauseToggle: (() -> Unit)? = null
  @Volatile private var onStopRequested: (() -> Unit)? = null

  fun registerHandlers(onPauseToggle: () -> Unit, onStopRequested: () -> Unit) {
    this.onPauseToggle = onPauseToggle
    this.onStopRequested = onStopRequested
  }

  fun clearHandlers() {
    onPauseToggle = null
    onStopRequested = null
  }

  fun dispatchTogglePause() {
    onPauseToggle?.invoke()
  }

  fun dispatchStop() {
    onStopRequested?.invoke()
  }

  fun update(snapshot: ScrapeNotificationSnapshot) {
    _state.value = snapshot
  }

  fun ensureChannels(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = context.getSystemService(NotificationManager::class.java) ?: return

    val liveChannel =
      NotificationChannel(
        CHANNEL_LIVE_ID,
        context.getString(R.string.notif_channel_live_name),
        // IMPORTANCE_DEFAULT is required for Android 16 Live Updates / OxygenOS 16 Live Alerts
        // promotion; sound and vibration are disabled so progress ticks stay silent.
        NotificationManager.IMPORTANCE_DEFAULT,
      ).apply {
        description = context.getString(R.string.notif_channel_live_desc)
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      }

    val doneChannel =
      NotificationChannel(
        CHANNEL_DONE_ID,
        context.getString(R.string.notif_channel_done_name),
        NotificationManager.IMPORTANCE_DEFAULT,
      ).apply {
        description = context.getString(R.string.notif_channel_done_desc)
        setShowBadge(true)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
      }

    nm.createNotificationChannel(liveChannel)
    nm.createNotificationChannel(doneChannel)
  }

  fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 33) {
      val granted =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      if (!granted) return false
    }
    return NotificationManagerCompat.from(context).areNotificationsEnabled()
  }

  fun canPostLiveAlerts(context: Context): Boolean {
    if (!hasNotificationPermission(context)) return false
    if (Build.VERSION.SDK_INT >= 36) {
      val nm = context.getSystemService(NotificationManager::class.java) ?: return false
      return try {
        nm.canPostPromotedNotifications()
      } catch (_: Throwable) {
        false
      }
    }
    return true
  }

  fun buildProgressNotification(
    context: Context,
    snapshot: ScrapeNotificationSnapshot,
  ): Notification {
    ensureChannels(context)

    val seriesDisplay =
      snapshot.series.takeIf { it.isNotBlank() && !it.equals("Idle", ignoreCase = true) }
        ?: "Comic Hub"
    val chapterDisplay = snapshot.chapter.trim()

    val pct =
      if (snapshot.progressTotal > 0) {
        ((snapshot.progressCurrent * 100) / snapshot.progressTotal).coerceIn(0, 100)
      } else {
        -1
      }

    val title = formatLiveAlertTitle(seriesDisplay, chapterDisplay, snapshot)
    val rightProgress = formatLiveAlertRightProgress(snapshot)

    val chaptersNote =
      if (snapshot.chaptersDone > 0) " • ${snapshot.chaptersDone} ch saved" else ""
    val bodyText =
      when {
        snapshot.cloudflareActive ->
          "Solve Cloudflare check in Browser ($seriesDisplay)$chaptersNote"
        snapshot.isPaused ->
          "$seriesDisplay • Download paused$chaptersNote"
        else ->
          "$seriesDisplay$chaptersNote"
      }

    val chipText = formatLiveAlertChapterChip(snapshot)
    val criticalPercentText = formatLiveAlertCriticalPercent(snapshot)
    val chapterSmallIconBitmap = getOrBuildChapterSmallIconBitmap(chipText)

    val openTab = if (snapshot.cloudflareActive) TAB_BROWSER else TAB_SCRAPER
    val openIntent =
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_OPEN_TAB, openTab)
      }
    val contentPi =
      PendingIntent.getActivity(
        context,
        101,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val pauseIntent =
      Intent(context, ScrapeForegroundService::class.java).apply {
        action = ScrapeForegroundService.ACTION_TOGGLE_PAUSE
      }
    val pausePi =
      PendingIntent.getService(
        context,
        102,
        pauseIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent =
      Intent(context, ScrapeForegroundService::class.java).apply {
        action = ScrapeForegroundService.ACTION_STOP
      }
    val stopPi =
      PendingIntent.getService(
        context,
        103,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val pauseLabel =
      if (snapshot.isPaused) context.getString(R.string.notif_action_resume)
      else context.getString(R.string.notif_action_pause)
    val stopLabel = context.getString(R.string.notif_action_stop)
    val accentColor =
      if (snapshot.isPaused || snapshot.cloudflareActive) ACCENT_AMBER else ACCENT_CRIMSON
    val progressBitmap =
      buildProgressCircleBitmap(
        pct = pct,
        accentColor = accentColor,
        paused = snapshot.isPaused,
        cloudflare = snapshot.cloudflareActive,
      )

    if (Build.VERSION.SDK_INT >= 36) {
      val progressValue = if (pct >= 0) pct else 0
      val progressStyle =
        Notification.ProgressStyle()
          .setStyledByProgress(true)
          .setProgressIndeterminate(pct < 0)
          .apply {
            if (pct >= 0) {
              setProgressSegments(
                listOf(
                  Notification.ProgressStyle.Segment(100).setColor(accentColor),
                )
              )
              setProgress(progressValue)
            } else {
              setProgressSegments(
                listOf(
                  Notification.ProgressStyle.Segment(100).setColor(accentColor),
                )
              )
            }
          }

      val pauseAction =
        Notification.Action.Builder(null, pauseLabel, pausePi).build()
      val stopAction =
        Notification.Action.Builder(null, stopLabel, stopPi).build()

      val extras =
        Bundle().apply {
          putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        }

      return Notification.Builder(context, CHANNEL_LIVE_ID)
        .setSmallIcon(Icon.createWithBitmap(chapterSmallIconBitmap))
        .setLargeIcon(Icon.createWithBitmap(progressBitmap))
        .setContentTitle(title)
        .setContentText(bodyText)
        .setSubText(rightProgress)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setColor(accentColor)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setWhen(snapshot.startedAtMillis)
        .setShowWhen(true)
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        .setRequestPromotedOngoing(true)
        .setShortCriticalText(criticalPercentText)
        .addExtras(extras)
        .setStyle(progressStyle)
        .setContentIntent(contentPi)
        .addAction(pauseAction)
        .addAction(stopAction)
        .build()
    }

    return NotificationCompat.Builder(context, CHANNEL_LIVE_ID)
      .setSmallIcon(IconCompat.createWithBitmap(chapterSmallIconBitmap))
      .setLargeIcon(progressBitmap)
      .setContentTitle(title)
      .setContentText(bodyText)
      .setSubText(rightProgress)
      .setCategory(NotificationCompat.CATEGORY_PROGRESS)
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setColor(accentColor)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setWhen(snapshot.startedAtMillis)
      .setShowWhen(true)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setProgress(100, pct.coerceAtLeast(0), pct < 0)
      .setContentIntent(contentPi)
      .addAction(0, pauseLabel, pausePi)
      .addAction(0, stopLabel, stopPi)
      .build()
  }

  @Volatile private var cachedSmallIconLabel: String? = null
  @Volatile private var cachedSmallIconBitmap: Bitmap? = null

  private fun getOrBuildChapterSmallIconBitmap(chapterLabel: String): Bitmap {
    val cached = cachedSmallIconBitmap
    if (cached != null && cachedSmallIconLabel == chapterLabel && !cached.isRecycled) {
      return cached
    }
    val built = buildChapterSmallIconBitmap(chapterLabel)
    cachedSmallIconLabel = chapterLabel
    cachedSmallIconBitmap = built
    return built
  }

  /**
   * Renders the compact chapter label (e.g. "Ch.3", "Ch.12", "Ch.104") as an opaque white
   * monochrome stencil on a transparent background so OnePlus OxygenOS Live Alerts displays the
   * chapter name on the left side of the camera punch-hole pill.
   */
  internal fun buildChapterSmallIconBitmap(chapterLabel: String): Bitmap {
    val size = 96
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val label = chapterLabel.trim().ifEmpty { "Ch" }
    val condensedBold =
      Typeface.create("sans-serif-condensed", Typeface.BOLD)
        ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    val paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = condensedBold
        textAlign = Paint.Align.CENTER
        textScaleX = 0.88f
      }

    val maxW = size - 4f
    val cx = size / 2f

    var singleSize = 46f
    var singleFits = false
    while (singleSize >= 32f) {
      paint.textSize = singleSize
      if (paint.measureText(label) <= maxW) {
        singleFits = true
        break
      }
      singleSize -= 2f
    }

    if (singleFits) {
      val baseline = size / 2f - (paint.descent() + paint.ascent()) / 2f
      canvas.drawText(label, cx, baseline, paint)
      return bmp
    }

    val (line1, line2) = splitChapterChipIntoTwoLines(label)
    var topSize = 34f
    while (topSize >= 24f) {
      paint.textSize = topSize
      if (paint.measureText(line1) <= maxW) break
      topSize -= 2f
    }
    var botSize = 44f
    while (botSize >= 26f) {
      paint.textSize = botSize
      if (paint.measureText(line2) <= maxW) break
      botSize -= 2f
    }

    paint.textSize = topSize
    val topBaseline = size * 0.30f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(line1, cx, topBaseline, paint)

    paint.textSize = botSize
    val botBaseline = size * 0.72f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(line2, cx, botBaseline, paint)
    return bmp
  }

  private fun splitChapterChipIntoTwoLines(label: String): Pair<String, String> {
    if (
      (label.startsWith("Ch.", ignoreCase = true) ||
        label.startsWith("Ep.", ignoreCase = true)) && label.length > 3
    ) {
      return label.substring(0, 3) to label.substring(3).trim()
    }
    val spaceIdx = label.indexOf(' ')
    if (spaceIdx in 1 until label.length - 1) {
      return label.substring(0, spaceIdx) to label.substring(spaceIdx + 1).trim()
    }
    val mid = (label.length + 1) / 2
    return label.substring(0, mid) to label.substring(mid)
  }

  private fun buildProgressCircleBitmap(
    pct: Int,
    accentColor: Int,
    paused: Boolean,
    cloudflare: Boolean,
  ): Bitmap {
    val size = 96
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = size / 2f
    val cy = size / 2f

    val bgPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111827.toInt()
        style = Paint.Style.FILL
      }
    canvas.drawCircle(cx, cy, cx - 2f, bgPaint)

    val strokeW = 9f
    val pad = strokeW / 2f + 8f
    val arcBounds = RectF(pad, pad, size - pad, size - pad)

    val trackPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x38FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = strokeW
        strokeCap = Paint.Cap.ROUND
      }
    canvas.drawArc(arcBounds, 0f, 360f, false, trackPaint)

    val arcPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (pct >= 100) ACCENT_GREEN else accentColor
        style = Paint.Style.STROKE
        strokeWidth = strokeW
        strokeCap = Paint.Cap.ROUND
      }
    val sweep = if (pct >= 0) (pct.coerceIn(0, 100) * 360f) / 100f else 110f
    canvas.drawArc(arcBounds, -90f, sweep, false, arcPaint)

    val label =
      when {
        cloudflare -> "!"
        paused -> "II"
        pct >= 0 -> "$pct"
        else -> "..."
      }
    val textPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = if (label.length >= 3) 24f else 28f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
      }
    val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
    canvas.drawText(label, cx, baseline, textPaint)

    return bmp
  }

  private val CHAPTER_NUM_REGEX =
    Regex("""(?:chapter|ch\.?)\s*([0-9]+(?:\.[0-9]+)?)\b""", RegexOption.IGNORE_CASE)
  private val EPISODE_NUM_REGEX =
    Regex("""(?:episode|ep\.?)\s*([0-9]+(?:\.[0-9]+)?)\b""", RegexOption.IGNORE_CASE)

  internal fun formatLiveAlertTitle(
    seriesDisplay: String,
    chapterDisplay: String,
    snapshot: ScrapeNotificationSnapshot,
  ): String {
    return when {
      snapshot.cloudflareActive ->
        chapterDisplay.ifEmpty { "Verify in Browser" }
      snapshot.isPaused ->
        if (chapterDisplay.isNotEmpty()) "$chapterDisplay (Paused)" else "$seriesDisplay (Paused)"
      chapterDisplay.isNotEmpty() -> chapterDisplay
      else -> seriesDisplay
    }
  }

  internal fun formatLiveAlertCriticalPercent(snapshot: ScrapeNotificationSnapshot): String {
    val pct =
      if (snapshot.progressTotal > 0) {
        ((snapshot.progressCurrent * 100) / snapshot.progressTotal).coerceIn(0, 100)
      } else {
        -1
      }
    return when {
      snapshot.cloudflareActive -> "Verify"
      snapshot.isPaused && pct >= 0 -> "II $pct%"
      snapshot.isPaused -> "Paused"
      pct >= 0 -> "$pct%"
      else -> "..."
    }
  }

  internal fun formatLiveAlertRightProgress(snapshot: ScrapeNotificationSnapshot): String {
    val pct =
      if (snapshot.progressTotal > 0) {
        ((snapshot.progressCurrent * 100) / snapshot.progressTotal).coerceIn(0, 100)
      } else {
        -1
      }
    return when {
      snapshot.cloudflareActive -> "Verify"
      snapshot.isPaused && pct >= 0 -> "Paused • $pct%"
      snapshot.isPaused -> "Paused"
      pct >= 0 -> "$pct% (${snapshot.progressCurrent}/${snapshot.progressTotal})"
      snapshot.chaptersDone > 0 -> "${snapshot.chaptersDone} ch"
      else -> "Preparing..."
    }
  }

  internal fun formatLiveAlertChapterChip(snapshot: ScrapeNotificationSnapshot): String {
    if (snapshot.cloudflareActive) return "Check"
    if (snapshot.isPaused) return "Paused"

    val chapterDisplay = snapshot.chapter.trim()
    val chMatch = CHAPTER_NUM_REGEX.find(chapterDisplay)
    val epMatch = EPISODE_NUM_REGEX.find(chapterDisplay)
    val compactChapter =
      when {
        chapterDisplay.isEmpty() -> ""
        chMatch != null -> "Ch.${chMatch.groupValues[1]}"
        epMatch != null -> "Ep.${epMatch.groupValues[1]}"
        else -> chapterDisplay
      }

    if (compactChapter.isNotEmpty()) {
      return if (compactChapter.length <= 10) {
        compactChapter
      } else {
        compactChapter.replace(".", "").take(10).trimEnd()
      }
    }

    val seriesFallback =
      snapshot.series.trim()
        .takeIf { it.isNotEmpty() && !it.equals("Idle", ignoreCase = true) && !it.equals("Comic Hub", ignoreCase = true) }
    if (!seriesFallback.isNullOrEmpty()) {
      return seriesFallback.take(10).trimEnd()
    }

    return "Loading"
  }

  @SuppressLint("MissingPermission")
  fun postCompletionNotification(
    context: Context,
    chaptersDone: Int,
    wasStopped: Boolean,
    seriesHint: String?,
    elapsedSummary: String? = null,
  ) {
    if (!hasNotificationPermission(context)) return
    ensureChannels(context)

    val seriesPrefix =
      seriesHint?.takeIf { it.isNotBlank() && !it.equals("Idle", ignoreCase = true) }
        ?.let { "$it • " }
        ?: ""
    val timingPart =
      elapsedSummary?.takeIf { it.isNotBlank() }?.let { " in $it" } ?: ""
    val title =
      if (wasStopped) "Download Stopped"
      else "Series Download Complete"
    val body =
      if (chaptersDone > 0) {
        "${seriesPrefix}Saved $chaptersDone chapter(s)$timingPart"
      } else if (wasStopped) {
        "Download stopped before any chapter finished"
      } else {
        "No new chapters saved"
      }

    val openIntent =
      Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_OPEN_TAB, TAB_LIBRARY)
      }
    val openPi =
      PendingIntent.getActivity(
        context,
        104,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val notif =
      NotificationCompat.Builder(context, CHANNEL_DONE_ID)
        .setSmallIcon(R.drawable.ic_stat_comic_done)
        .setContentTitle(title)
        .setContentText(body)
        .setSubText(context.getString(R.string.app_name))
        .setColor(if (chaptersDone > 0) ACCENT_GREEN else Color.GRAY)
        .setAutoCancel(true)
        .setOngoing(false)
        .setContentIntent(openPi)
        .build()

    NotificationManagerCompat.from(context).notify(NOTIF_DONE_ID, notif)
  }

  fun cancelCompletionNotification(context: Context) {
    NotificationManagerCompat.from(context).cancel(NOTIF_DONE_ID)
  }
}
