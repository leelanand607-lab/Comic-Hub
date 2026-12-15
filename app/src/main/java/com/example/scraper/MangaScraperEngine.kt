package com.example.scraper

import android.content.Context
import android.webkit.CookieManager
import com.example.data.AppDiagnostics
import com.example.data.StorageManager
import com.example.model.DownloadedChapter
import com.example.model.DuplicateChapterPolicy
import com.example.model.DuplicateResolutionAction
import com.example.model.DuplicateResolutionDecision
import com.example.model.LogLevel
import com.example.model.MangaConstants
import com.example.model.PipelineSlotStatus
import com.example.model.PipelineStage
import com.example.model.ScrapeReliabilityMode
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class ScrapeProgressUpdate(
  val series: String? = null,
  val chapter: String? = null,
  val status: String? = null,
  val progressCurrent: Int? = null,
  val progressTotal: Int? = null,
  val chaptersDone: Int? = null,
  val cloudflareActive: Boolean? = null,
  val autoPaused: Boolean? = null,
  val reachedStopChapter: Boolean = false,
  val activePipelineSlots: List<PipelineSlotStatus>? = null,
  val scannedChapterNumber: Double? = null,
)

data class ScrapeResult(
  val chaptersDone: Int,
  val touchedSeries: Set<String>,
  val reachedStopChapter: Boolean = false,
  val totalBytes: Long = 0L,
  val totalElapsedMs: Long = 0L,
  val totalPanelsSaved: Int = 0,
  val totalFailedPanels: Int = 0,
)

/**
 * Dedicated Mangago Headless HTTP/2 Download Engine.
 *
 * Key architecture:
 * - **Zero Browser Hijack**: Never navigates, reloads, or scrolls the visible Browser tab.
 *   Browser stays in Mobile mode by default while this engine fetches Desktop `www.mangago.me`
 *   HTML headlessly (automatically falling back to the Browser's exact User-Agent if Cloudflare
 *   strictly binds `cf_clearance` to it).
 * - **Stage 1 (Ordered Queue + 6x Prefetch)**: Extracts Mangago's chapter list from series
 *   overview pages or `<ul class="dropdown-menu chapter">`, prefetches up to 6 chapter HTMLs
 *   ahead on `Dispatchers.IO`, decrypts `imgsrcs` natively in Kotlin (<1ms) with a zero-network
 *   `about:blank` JS sandbox fallback (~15ms) if `chapter.js` rotates.
 * - **Stage 2 (Parallel HTTP/2 Panel Pool, target 10+ panels/sec)**: Runs 1–3 chapters in
 *   parallel over 30 global HTTP/2 workers with per-host AIMD (`4..10/host`) and RFC-safe host
 *   aliasing for underscore CDN hosts (`iweb_7.*`, `iweb_12.*`) to eliminate Android Conscrypt
 *   `Android internal error`.
 * - **Stage 3 (Strict Complete-Only CBZ)**: Streams every panel single-pass into isolated spools
 *   with CRC32 + magic/EOI/dimension validation. Packs `ZipEntry.STORED` `.cbz` ONLY when 100%
 *   of expected panels succeed; aborts cleanly and deletes temp spools on any unrecoverable panel.
 */
class MangaScraperEngine(
  private val appContext: Context,
  private val webViewBridge: WebViewBridge,
  private val storageManager: StorageManager,
  private val onLog: (LogLevel, String) -> Unit,
  private val onUpdate: (ScrapeProgressUpdate) -> Unit,
  private val onSeriesDetected: (series: String, sourceUrl: String) -> Unit = { _, _ -> },
  private val onChapterSaved: (DownloadedChapter) -> Unit = {},
  private val findExistingChapterInLibrary: (series: String, chapterName: String) -> DownloadedChapter? = { _, _ -> null },
  private val onResolveDuplicateChapter: suspend (
    series: String,
    chapterName: String,
    existingFileName: String,
    existingPages: Int,
    expectedPages: Int?,
  ) -> DuplicateResolutionDecision = { _, _, _, existingPages, expectedPages ->
    val autoSkip = expectedPages != null && existingPages >= expectedPages
    DuplicateResolutionDecision(
      action = if (autoSkip) DuplicateResolutionAction.SKIP else DuplicateResolutionAction.DOWNLOAD,
      applyToAll = false,
    )
  },
) {

  private data class MangagoChapterTask(
    val chapterKey: String,
    val seriesName: String,
    val seriesUrl: String,
    val chapterName: String,
    val chapterNumber: Double?,
    val chapterUrl: String,
    val panelUrls: List<String>,
    val descrambleSpec: TileDescrambleSpec?,
    val spoolDir: File,
    val scanElapsedMs: Long,
    val usedJsSandbox: Boolean,
  )

  private data class HtmlFetchResult(
    val resolvedUrl: String,
    val html: String,
    val httpCode: Int,
    val cloudflareChallenge: Boolean = false,
    val error: String? = null,
  )

  private data class PanelDownloadOutcome(
    val panelIndex: Int,
    val spooled: StorageManager.SpooledArchiveFile? = null,
    val bytesRead: Long = 0L,
    val error: String? = null,
    val url: String = "",
  )

  private val transportPool = MangagoTransportPool()
  private val isPausedFlag = AtomicBoolean(false)
  private val stopRequestedFlag = AtomicBoolean(false)
  private val cloudflarePausedFlag = AtomicBoolean(false)

  // Session-scoped cached `chapter.js` source by URL so we fetch it at most once per run
  private val chapterJsCache = ConcurrentHashMap<String, String>()
  private val chapterJsFetchMutex = Mutex()
  private val cloudflareGateMutex = Mutex()
  private val duplicatePromptMutex = Mutex()

  // Remember whether Cloudflare requires the Browser's exact harvested UA vs Desktop UA
  @Volatile private var preferBrowserUaForHtml = false
  @Volatile private var harvestedBrowserUa: String = MangaConstants.DESKTOP_USER_AGENT
  @Volatile private var cachedMangagoCookies: String = ""

  fun setPaused(paused: Boolean) {
    isPausedFlag.set(paused)
    if (!paused) {
      try {
        CookieManager.getInstance().flush()
      } catch (_: Throwable) {
      }
      refreshCachedMangagoCookies(MangaConstants.BASE_URL)
      if (cloudflarePausedFlag.compareAndSet(true, false)) {
        onUpdate(ScrapeProgressUpdate(cloudflareActive = false, autoPaused = false, status = "Resuming after verification..."))
      }
    }
  }

  fun requestStop() {
    stopRequestedFlag.set(true)
    isPausedFlag.set(false)
    cloudflarePausedFlag.set(false)
  }

  fun wasStopRequested(): Boolean = stopRequestedFlag.get()

  fun trimNetworkCaches() {
    transportPool.trimCaches()
    chapterJsCache.clear()
  }

  /**
   * Downloads raw image bytes (used for Shelf series covers) via [MangagoTransportPool],
   * automatically supporting underscore CDN hosts and safe redirects.
   */
  suspend fun downloadImageBytes(url: String, referer: String): ByteArray? =
    withContext(Dispatchers.IO) {
      val cleanUrl = url.trim()
      if (!MangaUtils.isSafeHttpUrl(cleanUrl)) return@withContext null
      try {
        val cookies = readCookies(cleanUrl)
        val ua = MangaConstants.DESKTOP_USER_AGENT
        val (_, response) =
          transportPool.executeGetFollowingRedirects(
            url = cleanUrl,
            referer = referer.ifBlank { MangaConstants.BASE_URL },
            userAgent = ua,
            cookies = cookies,
            accept = MangagoTransportPool.ACCEPT_IMAGE,
          )
        response.use { resp ->
          if (!resp.isSuccessful) return@withContext null
          val body = resp.body ?: return@withContext null
          val out = ByteArrayOutputStream()
          val buf = ByteArray(16 * 1024)
          var total = 0L
          body.byteStream().use { input ->
            while (true) {
              val read = input.read(buf)
              if (read <= 0) break
              total += read
              if (total > MAX_COVER_DOWNLOAD_BYTES) return@withContext null
              out.write(buf, 0, read)
            }
          }
          val bytes = out.toByteArray()
          if (MangaUtils.isValidImage(bytes)) bytes else null
        }
      } catch (_: Throwable) {
        null
      }
    }

  suspend fun runScrapeLoop(
    outputTreeUri: String?,
    stopAfterChapter: String = "",
    stopAfterChapterProvider: () -> String = { stopAfterChapter },
    compressHighQuality: Boolean = false,
    @Suppress("UNUSED_PARAMETER") reliabilityMode: ScrapeReliabilityMode = ScrapeReliabilityMode.COMPLETE_FIRST,
    duplicatePolicy: DuplicateChapterPolicy = DuplicateChapterPolicy.ASK,
    parallelChapterLimit: Int = MangaConstants.MAX_PARALLEL_CHAPTERS,
    @Suppress("UNUSED_PARAMETER") syncLatestChapterToBrowser: Boolean = false,
    startUrlOverride: String? = null,
  ): ScrapeResult {
    stopRequestedFlag.set(false)
    isPausedFlag.set(false)
    cloudflarePausedFlag.set(false)
    preferBrowserUaForHtml = false

    val runStartedAtMs = System.currentTimeMillis()
    val rawStart =
      startUrlOverride?.trim()?.takeIf { MangaUtils.isSafeHttpUrl(it) }
        ?: webViewBridge.getLiveUrl().trim()

    if (!MangaUtils.isSafeHttpUrl(rawStart)) {
      onLog(LogLevel.WARNING, "Open a Mangago series or chapter in the Browser tab first.")
      return ScrapeResult(0, emptySet(), totalElapsedMs = 1L)
    }

    if (!MangagoParser.isMangagoUrl(rawStart)) {
      onLog(
        LogLevel.WARNING,
        "Dedicated headless engine is optimized for Mangago. Open a Mangago series or chapter URL.",
      )
      return ScrapeResult(0, emptySet(), totalElapsedMs = 1L)
    }

    val desktopStartUrl = MangagoParser.toDesktopMangagoUrl(rawStart)
    harvestedBrowserUa =
      webViewBridge.getUserAgent().trim().ifBlank { MangaConstants.DESKTOP_USER_AGENT }
    refreshCachedMangagoCookies(desktopStartUrl)

    val clampedParallelChapters = parallelChapterLimit.coerceIn(1, MangaConstants.MAX_PARALLEL_CHAPTERS)
    val compressionTag = if (compressHighQuality) "Smart WebP" else "Original Bytes"
    onLog(
      LogLevel.SYSTEM,
      "Mangago Headless Engine (${clampedParallelChapters}x ch • ${MangaConstants.MAX_WORKERS} workers • AIMD ${MangaConstants.HOST_AIMD_MIN}-${MangaConstants.HOST_AIMD_MAX}/host • ${MangaConstants.HEADLESS_PREFETCH_DEPTH}x prefetch • Desktop HTML) • Strict Complete-Only • $compressionTag",
    )

    val touchedSeries = ConcurrentHashMap.newKeySet<String>()
    val notifiedSeries = ConcurrentHashMap.newKeySet<String>()
    val chaptersDoneCounter = AtomicInteger(0)
    val totalBytesCounter = AtomicLong(0L)
    val totalPanelsSavedCounter = AtomicInteger(0)
    val totalFailedPanelsCounter = AtomicInteger(0)
    val reachedStopFlag = AtomicBoolean(false)
    val activeDuplicatePolicy = AtomicReferencePolicy(duplicatePolicy)

    val slotTracker =
      PipelineSlotTracker(throttleMs = 120L) { slots ->
        onUpdate(ScrapeProgressUpdate(activePipelineSlots = slots))
      }

    val jsSandbox = MangagoJsSandbox(appContext, MangaConstants.DESKTOP_USER_AGENT)
    val globalImageSemaphore = Semaphore(MangaConstants.MAX_WORKERS)
    val activeSpoolDirs = ConcurrentHashMap.newKeySet<File>()

    try {
      // Stage 0 + Initial Entry Resolution (Desktop HTML — visible Browser remains untouched)
      onUpdate(
        ScrapeProgressUpdate(
          status = "Loading desktop chapter index headlessly...",
          activePipelineSlots = emptyList(),
        )
      )

      val entryFetch = fetchMangagoHtmlWithCfGate(desktopStartUrl, referer = MangaConstants.BASE_URL)
      if (entryFetch == null || stopRequestedFlag.get()) {
        return buildResult(
          chaptersDoneCounter,
          touchedSeries,
          reachedStopFlag,
          totalBytesCounter,
          runStartedAtMs,
          totalPanelsSavedCounter,
          totalFailedPanelsCounter,
        )
      }

      var initialParsedChapter: MangagoParsedChapter? = null
      var overviewSeriesName: String? = null
      var overviewSeriesUrl: String? = null
      val chapterQueue = ArrayList<MangagoChapterRef>()
      val seenQueueKeys = HashSet<String>()

      val looksLikeOverview =
        MangaUtils.isLikelySeriesOverviewUrl(entryFetch.resolvedUrl) &&
          !entryFetch.html.contains("imgsrcs", ignoreCase = true)

      if (looksLikeOverview) {
        val overviewTitle =
          MangagoParser.extractSeriesTitleFromOverview(entryFetch.html, entryFetch.resolvedUrl)
        overviewSeriesName = overviewTitle
        overviewSeriesUrl = entryFetch.resolvedUrl
        if (notifiedSeries.add(overviewTitle)) {
          onSeriesDetected(overviewTitle, entryFetch.resolvedUrl)
        }
        val overviewChapters =
          MangagoParser.parseSeriesOverviewChapters(entryFetch.html, entryFetch.resolvedUrl)
        if (overviewChapters.isEmpty()) {
          onLog(
            LogLevel.ERROR,
            "No chapters found on Mangago overview page. Open Chapter 1 and try again.",
          )
          return buildResult(
            chaptersDoneCounter,
            touchedSeries,
            reachedStopFlag,
            totalBytesCounter,
            runStartedAtMs,
            totalPanelsSavedCounter,
            totalFailedPanelsCounter,
          )
        }
        val initialStop = MangaUtils.parseTargetStopChapter(stopAfterChapterProvider())
        val sliced =
          MangagoParser.buildOrderedChapterQueue(
            dropdown = overviewChapters,
            startChapterUrl = overviewChapters.first().chapterUrl,
            stopAfterChapter = initialStop,
          )
        sliced.forEach { ref ->
          if (seenQueueKeys.add(ref.chapterKey.lowercase(Locale.US))) {
            chapterQueue.add(ref)
          }
        }
        onLog(
          LogLevel.INFO,
          "Detected series \"$overviewTitle\" (${overviewChapters.size} total ch, ${chapterQueue.size} queued) — downloading headlessly in Desktop mode.",
        )
        onUpdate(
          ScrapeProgressUpdate(
            series = overviewTitle,
            status = "Queued ${chapterQueue.size} chapter(s) headlessly...",
          )
        )
      } else {
        val parsed =
          parseAndDecryptChapter(
            pageUrl = entryFetch.resolvedUrl,
            html = entryFetch.html,
            jsSandbox = jsSandbox,
            scanStartedAtMs = runStartedAtMs,
          )
        initialParsedChapter = parsed
        if (parsed.seriesName.isNotBlank() && parsed.seriesName != "Unknown_Series") {
          overviewSeriesName = parsed.seriesName
          overviewSeriesUrl = parsed.seriesUrl.ifBlank { entryFetch.resolvedUrl }
          if (notifiedSeries.add(parsed.seriesName)) {
            onSeriesDetected(parsed.seriesName, parsed.seriesUrl.ifBlank { entryFetch.resolvedUrl })
          }
        }
        val initialStop = MangaUtils.parseTargetStopChapter(stopAfterChapterProvider())
        if (parsed.chapterDropdown.isNotEmpty()) {
          val ordered =
            MangagoParser.buildOrderedChapterQueue(
              dropdown = parsed.chapterDropdown,
              startChapterUrl = parsed.chapterUrl,
              stopAfterChapter = initialStop,
            )
          ordered.forEach { ref ->
            if (seenQueueKeys.add(ref.chapterKey.lowercase(Locale.US))) {
              chapterQueue.add(ref)
            }
          }
          onLog(
            LogLevel.INFO,
            "Loaded chapter list for \"${parsed.seriesName}\" (${chapterQueue.size} chapter(s) from ${parsed.chapterName}).",
          )
        } else {
          // Fallback: seed with current chapter and follow next_c_url dynamically
          seenQueueKeys.add(parsed.chapterKey.lowercase(Locale.US))
          chapterQueue.add(
            MangagoChapterRef(
              chapterKey = parsed.chapterKey,
              chapterUrl = parsed.chapterUrl,
              label = parsed.chapterName,
              chapterNumber = parsed.chapterNumber,
            )
          )
        }
      }

      if (chapterQueue.isEmpty()) {
        onLog(LogLevel.WARNING, "Chapter queue is empty (check Target Last Chapter #).")
        return buildResult(
          chaptersDoneCounter,
          touchedSeries,
          reachedStopFlag,
          totalBytesCounter,
          runStartedAtMs,
          totalPanelsSavedCounter,
          totalFailedPanelsCounter,
        )
      }

      // Stage 1 -> Stage 2 -> Stage 3 Overlapping Pipeline
      val manifestChannel = Channel<MangagoChapterTask>(capacity = 4)

      coroutineScope {
        // Stage 2 + 3 Consumers: 1..3 parallel chapter downloaders + CBZ packers
        val consumerJobs =
          (0 until clampedParallelChapters).map {
            launch(Dispatchers.IO) {
              for (task in manifestChannel) {
                if (stopRequestedFlag.get()) {
                  cleanupSpool(task.spoolDir, activeSpoolDirs)
                  slotTracker.remove(task.chapterKey)
                  continue
                }
                awaitIfPaused()
                if (stopRequestedFlag.get()) {
                  cleanupSpool(task.spoolDir, activeSpoolDirs)
                  slotTracker.remove(task.chapterKey)
                  continue
                }

                downloadAndPackStrictChapter(
                  task = task,
                  outputTreeUri = outputTreeUri,
                  compressHighQuality = compressHighQuality,
                  globalSemaphore = globalImageSemaphore,
                  slotTracker = slotTracker,
                  activeSpoolDirs = activeSpoolDirs,
                  chaptersDoneCounter = chaptersDoneCounter,
                  totalBytesCounter = totalBytesCounter,
                  totalPanelsSavedCounter = totalPanelsSavedCounter,
                  totalFailedPanelsCounter = totalFailedPanelsCounter,
                  touchedSeries = touchedSeries,
                )
              }
            }
          }

        // Stage 1 Producer: Sliding 6-chapter look-ahead manifest prefetcher
        val producerJob =
          launch(Dispatchers.IO) {
            try {
              val prefetchWindow = ArrayDeque<Pair<MangagoChapterRef, Deferred<Pair<MangagoParsedChapter?, Long>>>>()
              var nextIndex = 0
              var seenLowerThanStop = false

              fun enqueuePrefetches() {
                while (
                  prefetchWindow.size < MangaConstants.HEADLESS_PREFETCH_DEPTH &&
                    nextIndex < chapterQueue.size &&
                    !stopRequestedFlag.get()
                ) {
                  val ref = chapterQueue[nextIndex++]
                  val preloadedInitial =
                    if (
                      initialParsedChapter != null &&
                        ref.chapterKey.equals(initialParsedChapter!!.chapterKey, ignoreCase = true)
                    ) {
                      val captured = initialParsedChapter!!
                      initialParsedChapter = null
                      captured
                    } else {
                      null
                    }

                  val deferred =
                    async(Dispatchers.IO) {
                      val started = System.currentTimeMillis()
                      if (preloadedInitial != null) {
                        return@async preloadedInitial to (started - runStartedAtMs).coerceAtLeast(1L)
                      }
                      awaitIfPaused()
                      if (stopRequestedFlag.get()) return@async null to 0L
                      val fetched =
                        fetchMangagoHtmlWithCfGate(
                          url = ref.chapterUrl,
                          referer = overviewSeriesUrl ?: MangaConstants.BASE_URL,
                        )
                      if (fetched == null || stopRequestedFlag.get()) return@async null to 0L
                      val parsed =
                        parseAndDecryptChapter(
                          pageUrl = fetched.resolvedUrl,
                          html = fetched.html,
                          jsSandbox = jsSandbox,
                          scanStartedAtMs = started,
                        )
                      val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                      parsed to elapsed
                    }
                  prefetchWindow.addLast(ref to deferred)
                }
              }

              enqueuePrefetches()

              while (prefetchWindow.isNotEmpty() && !stopRequestedFlag.get()) {
                awaitIfPaused()
                if (stopRequestedFlag.get()) break

                val (ref, deferred) = prefetchWindow.removeFirst()
                val (parsed, scanMs) =
                  try {
                    deferred.await()
                  } catch (ce: CancellationException) {
                    throw ce
                  } catch (t: Throwable) {
                    onLog(LogLevel.ERROR, "Manifest fetch error for ${ref.label}: ${t.message}")
                    null to 0L
                  }

                if (stopRequestedFlag.get()) break

                // Dynamic live Target Last Chapter # check
                val liveStopTarget = MangaUtils.parseTargetStopChapter(stopAfterChapterProvider())
                val chNum = parsed?.chapterNumber ?: ref.chapterNumber
                if (liveStopTarget != null && chNum != null && chNum < liveStopTarget - 1e-6) {
                  seenLowerThanStop = true
                }
                val isTargetChapterMatch =
                  liveStopTarget != null &&
                    MangaUtils.doesChapterMatchTargetNumber(
                      chapterTitle = parsed?.chapterName ?: ref.label,
                      url = parsed?.chapterUrl ?: ref.chapterUrl,
                      target = liveStopTarget,
                      hasSeenPriorLowerChapter = seenLowerThanStop,
                    )

                if (
                  liveStopTarget != null &&
                    isTargetChapterMatch &&
                    seenLowerThanStop &&
                    chNum != null &&
                    abs(chNum - liveStopTarget) > 1e-6
                ) {
                  reachedStopFlag.set(true)
                  onLog(
                    LogLevel.SYSTEM,
                    "Passed target Chapter $liveStopTarget before ${ref.label} — stopping queue.",
                  )
                  break
                }

                if (parsed == null) {
                  if (isTargetChapterMatch) {
                    reachedStopFlag.set(true)
                    break
                  }
                  enqueuePrefetches()
                  continue
                }

                val effectiveSeries =
                  parsed.seriesName.takeIf { it.isNotBlank() && it != "Unknown_Series" }
                    ?: overviewSeriesName
                    ?: "Unknown_Series"
                val effectiveSeriesUrl = parsed.seriesUrl.ifBlank { overviewSeriesUrl.orEmpty() }
                if (effectiveSeries != "Unknown_Series" && notifiedSeries.add(effectiveSeries)) {
                  onSeriesDetected(effectiveSeries, effectiveSeriesUrl)
                }

                // Append next chapter dynamically if dropdown was absent
                if (
                  nextIndex >= chapterQueue.size &&
                    !parsed.nextChapterUrl.isNullOrBlank() &&
                    !isTargetChapterMatch
                ) {
                  val nextDesktopUrl = MangagoParser.toDesktopMangagoUrl(parsed.nextChapterUrl)
                  val nextKey = MangaUtils.chapterKey(nextDesktopUrl)
                  if (seenQueueKeys.add(nextKey.lowercase(Locale.US))) {
                    chapterQueue.add(
                      MangagoChapterRef(
                        chapterKey = nextKey,
                        chapterUrl = nextDesktopUrl,
                        label = nextKey,
                        chapterNumber = MangaUtils.extractChapterNumber(null, nextDesktopUrl),
                      )
                    )
                  }
                }

                if (chNum != null) {
                  onUpdate(ScrapeProgressUpdate(scannedChapterNumber = chNum))
                }

                // Duplicate chapter check before downloading
                val shouldSkip =
                  checkDuplicateShouldSkip(
                    seriesName = effectiveSeries,
                    chapterName = parsed.chapterName,
                    expectedPages = parsed.decryptedPanelUrls.size.takeIf { it > 0 } ?: parsed.expectedPages,
                    outputTreeUri = outputTreeUri,
                    policyHolder = activeDuplicatePolicy,
                  )
                if (shouldSkip) {
                  onLog(LogLevel.INFO, "Skipped existing ${parsed.chapterName} ($effectiveSeries).")
                  if (isTargetChapterMatch) {
                    reachedStopFlag.set(true)
                    break
                  }
                  enqueuePrefetches()
                  continue
                }

                if (parsed.decryptedPanelUrls.isEmpty()) {
                  onLog(
                    LogLevel.ERROR,
                    "Skipped ${parsed.chapterName}: ${parsed.failureReason ?: "0 panels extracted"} (strict complete-only).",
                  )
                  totalFailedPanelsCounter.incrementAndGet()
                  if (isTargetChapterMatch) {
                    reachedStopFlag.set(true)
                    break
                  }
                  enqueuePrefetches()
                  continue
                }

                val spoolDir =
                  File(storageManager.scrapeSpoolDir(), UUID.randomUUID().toString()).apply { mkdirs() }
                activeSpoolDirs.add(spoolDir)

                val task =
                  MangagoChapterTask(
                    chapterKey = parsed.chapterKey,
                    seriesName = effectiveSeries,
                    seriesUrl = effectiveSeriesUrl,
                    chapterName = parsed.chapterName,
                    chapterNumber = chNum,
                    chapterUrl = parsed.chapterUrl,
                    panelUrls = parsed.decryptedPanelUrls,
                    descrambleSpec = parsed.descrambleSpec,
                    spoolDir = spoolDir,
                    scanElapsedMs = scanMs,
                    usedJsSandbox = parsed.needsJsSandbox,
                  )

                slotTracker.upsert(
                  chapterKey = task.chapterKey,
                  seriesName = task.seriesName,
                  chapterName = task.chapterName,
                  stage = PipelineStage.PRELOADING,
                  progressCurrent = 0,
                  progressTotal = task.panelUrls.size,
                  forceEmit = true,
                )

                val modeTag = if (task.usedJsSandbox) "JS-Sandbox" else "Native-AES"
                onLog(
                  LogLevel.CHAPTER,
                  "${task.chapterName}: [$modeTag] ${task.panelUrls.size} panel(s) manifest ready in ${task.scanElapsedMs}ms.",
                )

                manifestChannel.send(task)

                if (isTargetChapterMatch) {
                  reachedStopFlag.set(true)
                  onLog(
                    LogLevel.SYSTEM,
                    "Queued final target ${task.chapterName} — finishing active chapters then stopping.",
                  )
                  break
                }

                enqueuePrefetches()
              }

              // Cancel any unneeded prefetched chapters beyond the stop point
              while (prefetchWindow.isNotEmpty()) {
                prefetchWindow.removeFirst().second.cancel()
              }
            } finally {
              manifestChannel.close()
            }
          }

        producerJob.join()
        consumerJobs.joinAll()
      }
    } finally {
      slotTracker.clear()
      try {
        jsSandbox.close()
      } catch (_: Throwable) {
      }
      activeSpoolDirs.toList().forEach { dir ->
        cleanupSpool(dir, activeSpoolDirs)
      }
    }

    return buildResult(
      chaptersDoneCounter,
      touchedSeries,
      reachedStopFlag,
      totalBytesCounter,
      runStartedAtMs,
      totalPanelsSavedCounter,
      totalFailedPanelsCounter,
    )
  }

  private suspend fun parseAndDecryptChapter(
    pageUrl: String,
    html: String,
    jsSandbox: MangagoJsSandbox,
    @Suppress("UNUSED_PARAMETER") scanStartedAtMs: Long,
  ): MangagoParsedChapter {
    val firstPass =
      MangagoParser.parseChapterHtml(
        pageUrl = pageUrl,
        html = html,
        chapterJsSource = chapterJsCache.values.firstOrNull(),
      )
    if (firstPass.decryptedPanelUrls.isNotEmpty()) {
      return firstPass
    }

    val chapterJsUrl = firstPass.chapterJsUrl
    val rawImgsrcs = firstPass.rawImgsrcs
    if (chapterJsUrl.isNullOrBlank() || rawImgsrcs.isNullOrBlank()) {
      return firstPass
    }

    // Fetch and cache chapter.js once per run, then re-try native Kotlin decryption first
    val jsSource = fetchChapterJsCached(chapterJsUrl, pageUrl)
    if (!jsSource.isNullOrBlank()) {
      val secondPass =
        MangagoParser.parseChapterHtml(
          pageUrl = pageUrl,
          html = html,
          chapterJsSource = jsSource,
        )
      if (secondPass.decryptedPanelUrls.isNotEmpty()) {
        return secondPass
      }

      // Zero-network blank JS sandbox fallback (~15ms, zero images/ads/page loads)
      val sandboxResult =
        jsSandbox.decryptImgsrcs(
          rawImgsrcs = rawImgsrcs,
          chapterJsSource = jsSource,
          pageUrl = pageUrl,
          totalPages = firstPass.expectedPages,
        )
      if (sandboxResult.urls.isNotEmpty()) {
        return firstPass.copy(
          decryptedPanelUrls = sandboxResult.urls,
          expectedPages = firstPass.expectedPages ?: sandboxResult.urls.size,
          needsJsSandbox = true,
          failureReason = null,
        )
      }
      return firstPass.copy(
        needsJsSandbox = true,
        failureReason = sandboxResult.error ?: firstPass.failureReason,
      )
    }

    return firstPass
  }

  private suspend fun fetchChapterJsCached(chapterJsUrl: String, referer: String): String? {
    chapterJsCache[chapterJsUrl]?.let { return it }
    return chapterJsFetchMutex.withLock {
      chapterJsCache[chapterJsUrl]?.let { return@withLock it }
      withContext(Dispatchers.IO) {
        try {
          val (_, response) =
            transportPool.executeGetFollowingRedirects(
              url = chapterJsUrl,
              referer = referer,
              userAgent = activeHtmlUserAgent(),
              cookies = readCookies(chapterJsUrl),
              accept = MangagoTransportPool.ACCEPT_JS,
            )
          response.use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@withContext null
            chapterJsCache[chapterJsUrl] = body
            body
          }
        } catch (t: Throwable) {
          AppDiagnostics.record("WARNING", "Failed to fetch chapter.js: $chapterJsUrl", t)
          null
        }
      }
    }
  }

  private suspend fun fetchMangagoHtmlWithCfGate(
    url: String,
    referer: String,
  ): HtmlFetchResult? {
    while (!stopRequestedFlag.get()) {
      awaitIfPaused()
      if (stopRequestedFlag.get()) return null

      var attempt = fetchMangagoHtmlOnce(url, referer, useDesktopUa = !preferBrowserUaForHtml)

      // If Desktop UA hit a Cloudflare challenge while Browser had a different (Mobile) UA,
      // transparently retry ONCE with the Browser's exact harvested UA against desktop www.mangago.me
      // so cf_clearance bound to the Browser UA works without forcing a second CAPTCHA.
      if (
        attempt.cloudflareChallenge &&
          !preferBrowserUaForHtml &&
          !harvestedBrowserUa.equals(MangaConstants.DESKTOP_USER_AGENT, ignoreCase = true)
      ) {
        val fallbackAttempt = fetchMangagoHtmlOnce(url, referer, useDesktopUa = false)
        if (!fallbackAttempt.cloudflareChallenge && fallbackAttempt.html.isNotBlank()) {
          preferBrowserUaForHtml = true
          onLog(
            LogLevel.INFO,
            "Cloudflare session matched Browser UA — continuing headless on desktop www.mangago.me.",
          )
          return fallbackAttempt
        }
        attempt = fallbackAttempt
      }

      if (attempt.cloudflareChallenge) {
        triggerManualCloudflarePause(url)
        continue
      }

      if (attempt.html.isNotBlank()) {
        return attempt
      }

      // Transient network error: retry up to 2 times with short backoff before failing
      var retried: HtmlFetchResult? = null
      for (retryIdx in 1..2) {
        if (stopRequestedFlag.get()) return null
        delay(retryIdx * 400L)
        val next = fetchMangagoHtmlOnce(url, referer, useDesktopUa = !preferBrowserUaForHtml)
        if (next.cloudflareChallenge) {
          triggerManualCloudflarePause(url)
          retried = null
          break
        }
        if (next.html.isNotBlank()) {
          return next
        }
        retried = next
      }
      if (cloudflarePausedFlag.get()) continue
      onLog(
        LogLevel.ERROR,
        "Failed to fetch Mangago HTML (${retried?.httpCode ?: 0}): ${retried?.error ?: attempt.error ?: "empty response"}",
      )
      return null
    }
    return null
  }

  private suspend fun fetchMangagoHtmlOnce(
    url: String,
    referer: String,
    useDesktopUa: Boolean,
  ): HtmlFetchResult =
    withContext(Dispatchers.IO) {
      val desktopUrl = MangagoParser.toDesktopMangagoUrl(url)
      val ua = if (useDesktopUa) MangaConstants.DESKTOP_USER_AGENT else harvestedBrowserUa
      val cookies = readCookies(desktopUrl)
      try {
        val (resolvedUrl, response) =
          transportPool.executeGetFollowingRedirects(
            url = desktopUrl,
            referer = referer,
            userAgent = ua,
            cookies = cookies,
            accept = MangagoTransportPool.ACCEPT_HTML,
            desktopClientHints = useDesktopUa,
          )
        response.use { resp ->
          val code = resp.code
          val cfHeader = resp.header("cf-mitigated")
          val body = resp.body?.string().orEmpty()
          val isCf = MangagoParser.isCloudflareChallenge(code, body, cfHeader)
          if (isCf) {
            return@withContext HtmlFetchResult(
              resolvedUrl = resolvedUrl,
              html = "",
              httpCode = code,
              cloudflareChallenge = true,
              error = "HTTP $code Cloudflare challenge",
            )
          }
          if (!resp.isSuccessful) {
            return@withContext HtmlFetchResult(
              resolvedUrl = resolvedUrl,
              html = "",
              httpCode = code,
              error = "HTTP $code",
            )
          }
          HtmlFetchResult(
            resolvedUrl = MangagoParser.toDesktopMangagoUrl(resolvedUrl),
            html = body,
            httpCode = code,
          )
        }
      } catch (t: Throwable) {
        HtmlFetchResult(
          resolvedUrl = desktopUrl,
          html = "",
          httpCode = 0,
          error = "${t.javaClass.simpleName}: ${t.message ?: "network error"}",
        )
      }
    }

  private suspend fun triggerManualCloudflarePause(blockedUrl: String) {
    cloudflareGateMutex.withLock {
      if (stopRequestedFlag.get()) return
      if (!cloudflarePausedFlag.getAndSet(true)) {
        isPausedFlag.set(true)
        onLog(
          LogLevel.WARNING,
          "Cloudflare check detected on ${MangagoTransportPool.extractHost(blockedUrl) ?: "Mangago"} — solve verification in the Browser tab, then tap Resume.",
        )
        onUpdate(
          ScrapeProgressUpdate(
            cloudflareActive = true,
            autoPaused = true,
            status = "Cloudflare check needed — verify in Browser tab, then tap Resume",
          )
        )
      }
    }
    awaitIfPaused()
  }

  private suspend fun downloadAndPackStrictChapter(
    task: MangagoChapterTask,
    outputTreeUri: String?,
    compressHighQuality: Boolean,
    globalSemaphore: Semaphore,
    slotTracker: PipelineSlotTracker,
    activeSpoolDirs: MutableSet<File>,
    chaptersDoneCounter: AtomicInteger,
    totalBytesCounter: AtomicLong,
    totalPanelsSavedCounter: AtomicInteger,
    totalFailedPanelsCounter: AtomicInteger,
    touchedSeries: MutableSet<String>,
  ) {
    val totalPanels = task.panelUrls.size
    val dlStartedAtMs = System.currentTimeMillis()
    val completedCount = AtomicInteger(0)
    val lastUiProgressEmitMs = AtomicLong(0L)

    slotTracker.upsert(
      chapterKey = task.chapterKey,
      seriesName = task.seriesName,
      chapterName = task.chapterName,
      stage = PipelineStage.DOWNLOADING,
      progressCurrent = 0,
      progressTotal = totalPanels,
      forceEmit = true,
    )
    onUpdate(
      ScrapeProgressUpdate(
        series = task.seriesName,
        chapter = task.chapterName,
        progressCurrent = 0,
        progressTotal = totalPanels,
        status = "Downloading ${task.chapterName} (0/$totalPanels)...",
      )
    )

    try {
      val outcomes: List<PanelDownloadOutcome> =
        coroutineScope {
          task.panelUrls.mapIndexed { idx, panelUrl ->
            async(Dispatchers.IO) {
              if (stopRequestedFlag.get()) {
                return@async PanelDownloadOutcome(panelIndex = idx, error = "Stopped", url = panelUrl)
              }
              awaitIfPaused()
              if (stopRequestedFlag.get()) {
                return@async PanelDownloadOutcome(panelIndex = idx, error = "Stopped", url = panelUrl)
              }

              val outcome =
                downloadSinglePanelWithRetries(
                  panelIndex = idx,
                  panelUrl = panelUrl,
                  referer = task.chapterUrl,
                  spoolDir = task.spoolDir,
                  descrambleSpec = task.descrambleSpec,
                  compressHighQuality = compressHighQuality,
                  globalSemaphore = globalSemaphore,
                )

              if (outcome.spooled != null) {
                val doneNow = completedCount.incrementAndGet()
                slotTracker.upsert(
                  chapterKey = task.chapterKey,
                  seriesName = task.seriesName,
                  chapterName = task.chapterName,
                  stage = PipelineStage.DOWNLOADING,
                  progressCurrent = doneNow,
                  progressTotal = totalPanels,
                )
                val nowMs = System.currentTimeMillis()
                val prevEmit = lastUiProgressEmitMs.get()
                if (
                  doneNow == totalPanels ||
                    doneNow == 1 ||
                    (nowMs - prevEmit >= 180L && lastUiProgressEmitMs.compareAndSet(prevEmit, nowMs))
                ) {
                  onUpdate(
                    ScrapeProgressUpdate(
                      series = task.seriesName,
                      chapter = task.chapterName,
                      progressCurrent = doneNow,
                      progressTotal = totalPanels,
                      status = "Downloading ${task.chapterName} ($doneNow/$totalPanels)...",
                    )
                  )
                }
              }
              outcome
            }
          }.awaitAll()
        }

      if (stopRequestedFlag.get()) {
        return
      }

      val dlElapsedMs = (System.currentTimeMillis() - dlStartedAtMs).coerceAtLeast(1L)
      val failed = outcomes.filter { it.spooled == null }
      val succeeded = outcomes.mapNotNull { it.spooled }
      val chapterBytes = outcomes.sumOf { it.bytesRead }

      // Strict complete-only gate: NEVER save partial CBZ archives
      if (failed.isNotEmpty() || succeeded.size != totalPanels) {
        totalFailedPanelsCounter.addAndGet(failed.size.coerceAtLeast(1))
        val firstFail = failed.firstOrNull()
        onLog(
          LogLevel.ERROR,
          "${task.chapterName} aborted (strict complete-only): ${succeeded.size}/$totalPanels panels succeeded — panel #${(firstFail?.panelIndex ?: 0) + 1} failed (${firstFail?.error ?: "unknown"}): ${firstFail?.url.orEmpty()}",
        )
        return
      }

      // Stage 3: Single-Pass ZipEntry.STORED CBZ Pack with precomputed CRC32
      slotTracker.upsert(
        chapterKey = task.chapterKey,
        seriesName = task.seriesName,
        chapterName = task.chapterName,
        stage = PipelineStage.PACKING,
        progressCurrent = totalPanels,
        progressTotal = totalPanels,
        forceEmit = true,
      )

      val packStartedAtMs = System.currentTimeMillis()
      val orderedSpooled = outcomes.sortedBy { it.panelIndex }.mapNotNull { it.spooled }
      val saveResult =
        storageManager.saveChapterCbzFromSpooled(
          seriesName = task.seriesName,
          chapterName = task.chapterName,
          orderedEntries = orderedSpooled,
          treeUriString = outputTreeUri,
        )
      val packElapsedMs = (System.currentTimeMillis() - packStartedAtMs).coerceAtLeast(1L)

      if (!saveResult.success) {
        totalFailedPanelsCounter.addAndGet(totalPanels)
        onLog(
          LogLevel.ERROR,
          "Failed to write ${task.chapterName}.cbz: ${saveResult.error ?: "storage error"}",
        )
        return
      }

      val doneChapters = chaptersDoneCounter.incrementAndGet()
      totalBytesCounter.addAndGet(chapterBytes)
      totalPanelsSavedCounter.addAndGet(orderedSpooled.size)
      touchedSeries.add(task.seriesName)

      val safeSeries = MangaUtils.sanitizeFilename(task.seriesName)
      val safeChapter = MangaUtils.sanitizeFilename(task.chapterName)
      val savedUri = saveResult.uriString.orEmpty()
      val savedFileName = "$safeChapter.cbz"
      val savedChapter =
        DownloadedChapter(
          id = savedUri.ifBlank { "$safeSeries/$savedFileName" },
          seriesName = safeSeries,
          chapterName = safeChapter,
          fileName = savedFileName,
          uriString = savedUri,
          sizeBytes = orderedSpooled.sumOf { it.sizeBytes },
          pageCount = orderedSpooled.size,
          lastModifiedMillis = System.currentTimeMillis(),
        )
      onChapterSaved(savedChapter)

      val totalChapterMs = (task.scanElapsedMs + dlElapsedMs + packElapsedMs).coerceAtLeast(1L)
      val panelsPerSec = String.format(Locale.US, "%.1f", (orderedSpooled.size * 1000.0) / dlElapsedMs)
      onLog(
        LogLevel.SUCCESS,
        "Saved ${task.chapterName}.cbz — ${orderedSpooled.size}/$totalPanels panels • ${MangaUtils.formatBytes(chapterBytes)} • ${panelsPerSec} panels/s • ${MangaUtils.formatSpeed(chapterBytes, dlElapsedMs)} (scan ${task.scanElapsedMs}ms, dl ${dlElapsedMs}ms, pack ${packElapsedMs}ms, total ${totalChapterMs}ms)",
      )
      onUpdate(
        ScrapeProgressUpdate(
          series = task.seriesName,
          chapter = task.chapterName,
          chaptersDone = doneChapters,
          progressCurrent = orderedSpooled.size,
          progressTotal = totalPanels,
          status = "Saved ${task.chapterName} ($panelsPerSec panels/s)",
        )
      )
    } finally {
      slotTracker.remove(task.chapterKey)
      cleanupSpool(task.spoolDir, activeSpoolDirs)
    }
  }

  private suspend fun downloadSinglePanelWithRetries(
    panelIndex: Int,
    panelUrl: String,
    referer: String,
    spoolDir: File,
    descrambleSpec: TileDescrambleSpec?,
    compressHighQuality: Boolean,
    globalSemaphore: Semaphore,
  ): PanelDownloadOutcome {
    val host = MangagoTransportPool.extractHost(panelUrl)?.lowercase(Locale.US).orEmpty()
    var lastError = "download failed"
    val maxAttempts = 3

    for (attempt in 1..maxAttempts) {
      if (stopRequestedFlag.get()) {
        return PanelDownloadOutcome(panelIndex = panelIndex, error = "Stopped", url = panelUrl)
      }
      awaitIfPaused()
      if (stopRequestedFlag.get()) {
        return PanelDownloadOutcome(panelIndex = panelIndex, error = "Stopped", url = panelUrl)
      }

      // Acquire per-host AIMD permit FIRST so waiting on one CDN host never starves global permits for other hosts
      val result =
        transportPool.aimd.withHostPermit(host) {
          globalSemaphore.withPermit {
            fetchAndSpoolSinglePanel(
              panelIndex = panelIndex,
              panelUrl = panelUrl,
              referer = referer,
              spoolDir = spoolDir,
              descrambleSpec = descrambleSpec,
              compressHighQuality = compressHighQuality,
              host = host,
            )
          }
        }

      if (result.spooled != null) {
        return result
      }

      lastError = result.error ?: lastError
      if (attempt < maxAttempts && !stopRequestedFlag.get()) {
        val backoffMs =
          when (attempt) {
            1 -> 150L
            2 -> 350L
            else -> 750L
          }
        delay(backoffMs)
      }
    }

    return PanelDownloadOutcome(panelIndex = panelIndex, error = lastError, url = panelUrl)
  }

  private suspend fun fetchAndSpoolSinglePanel(
    panelIndex: Int,
    panelUrl: String,
    referer: String,
    spoolDir: File,
    descrambleSpec: TileDescrambleSpec?,
    compressHighQuality: Boolean,
    host: String,
  ): PanelDownloadOutcome {
    return try {
      // Static CDN panel images use parallel HTTP/1.1 Keep-Alive sockets and skip Chromium JNI
      // CookieManager locks (only Referer + User-Agent are needed for mangapicgallery.com).
      val panelCookies = if (MangagoParser.isMangagoUrl(panelUrl)) readCookies(panelUrl) else ""
      val (_, response) =
        transportPool.executeGetFollowingRedirects(
          url = panelUrl,
          referer = referer,
          userAgent = MangaConstants.DESKTOP_USER_AGENT,
          cookies = panelCookies,
          accept = MangagoTransportPool.ACCEPT_IMAGE,
          useParallelImagePool = true,
        )

      response.use { resp ->
        val code = resp.code
        if (code == 429 || code in 500..599) {
          transportPool.aimd.recordCongestion(host)
          return PanelDownloadOutcome(panelIndex = panelIndex, error = "HTTP $code", url = panelUrl)
        }
        if (!resp.isSuccessful) {
          return PanelDownloadOutcome(panelIndex = panelIndex, error = "HTTP $code", url = panelUrl)
        }

        val body =
          resp.body
            ?: return PanelDownloadOutcome(panelIndex = panelIndex, error = "Empty body", url = panelUrl)
        val contentLength = body.contentLength()

        // Fast zero-copy path: Original bytes & no tile descrambling -> single-pass StreamingSpoolWriter
        if (!compressHighQuality && descrambleSpec == null) {
          val streamResult =
            StreamingSpoolWriter.streamToSpoolFile(
              input = body.byteStream(),
              spoolDir = spoolDir,
              panelIndex = panelIndex,
              urlHint = panelUrl,
              contentLengthHint = contentLength,
            )
          if (streamResult.spooled != null) {
            transportPool.aimd.recordSuccess(host)
            return PanelDownloadOutcome(
              panelIndex = panelIndex,
              spooled = streamResult.spooled,
              bytesRead = streamResult.bytesRead,
              url = panelUrl,
            )
          }
          return PanelDownloadOutcome(
            panelIndex = panelIndex,
            error = streamResult.errorReason ?: "Invalid image payload",
            url = panelUrl,
          )
        }

        // Transform path: read bytes, optionally descramble or optimize on Dispatchers.Default, spool with CRC32
        val rawBytes = readBoundedBytes(body.byteStream(), contentLength)
          ?: return PanelDownloadOutcome(panelIndex = panelIndex, error = "Image exceeded max size", url = panelUrl)

        val verified = MangaUtils.verifyImagePayload(rawBytes)
          ?: return PanelDownloadOutcome(
            panelIndex = panelIndex,
            error = "Corrupt or truncated image (${rawBytes.size} B)",
            url = panelUrl,
          )

        val spooled =
          withContext(Dispatchers.Default) {
            if (descrambleSpec != null && descrambleSpec.isValid()) {
              NativeTileDescrambler.descrambleToSpoolFile(
                rawBytes = rawBytes,
                spoolDir = spoolDir,
                panelIndex = panelIndex,
                spec = descrambleSpec,
                compressHighQuality = compressHighQuality,
              )
            } else {
              val (optExt, optBytes) =
                ImageOptimizer.optimizeForArchive(
                  bytes = rawBytes,
                  originalExt = verified.ext,
                  enabled = compressHighQuality,
                )
              writeBytesToSpoolFile(spoolDir, panelIndex, optExt, optBytes)
            }
          }

        if (spooled != null) {
          transportPool.aimd.recordSuccess(host)
          PanelDownloadOutcome(
            panelIndex = panelIndex,
            spooled = spooled,
            bytesRead = rawBytes.size.toLong(),
            url = panelUrl,
          )
        } else {
          PanelDownloadOutcome(panelIndex = panelIndex, error = "Failed to process panel image", url = panelUrl)
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (io: IOException) {
      transportPool.aimd.recordCongestion(host)
      PanelDownloadOutcome(
        panelIndex = panelIndex,
        error = "${io.javaClass.simpleName}: ${io.message ?: "I/O error"}",
        url = panelUrl,
      )
    } catch (t: Throwable) {
      PanelDownloadOutcome(
        panelIndex = panelIndex,
        error = "${t.javaClass.simpleName}: ${t.message ?: "error"}",
        url = panelUrl,
      )
    }
  }

  private fun readBoundedBytes(
    input: java.io.InputStream,
    contentLengthHint: Long,
    maxBytes: Long = MAX_PANEL_IMAGE_BYTES,
  ): ByteArray? {
    if (contentLengthHint > maxBytes) return null
    val initialCap =
      if (contentLengthHint in 1024..8_388_608) contentLengthHint.toInt() else 64 * 1024
    val out = ByteArrayOutputStream(initialCap)
    val buf = ByteArray(32 * 1024)
    var total = 0L
    input.use { stream ->
      while (true) {
        val read = stream.read(buf)
        if (read <= 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buf, 0, read)
      }
    }
    return out.toByteArray()
  }

  private fun writeBytesToSpoolFile(
    spoolDir: File,
    panelIndex: Int,
    ext: String,
    bytes: ByteArray,
  ): StorageManager.SpooledArchiveFile? {
    if (!spoolDir.exists()) spoolDir.mkdirs()
    val cleanExt = ext.lowercase(Locale.US).ifBlank { "jpg" }
    val outFile = File(spoolDir, "%04d.%s".format(panelIndex + 1, cleanExt))
    val crc = CRC32()
    return try {
      CheckedOutputStream(BufferedOutputStream(FileOutputStream(outFile), 64 * 1024), crc).use { cos ->
        cos.write(bytes)
        cos.flush()
      }
      StorageManager.SpooledArchiveFile(
        ext = cleanExt,
        file = outFile,
        sizeBytes = bytes.size.toLong(),
        crc32 = crc.value,
      )
    } catch (_: Throwable) {
      outFile.delete()
      null
    }
  }

  private suspend fun checkDuplicateShouldSkip(
    seriesName: String,
    chapterName: String,
    expectedPages: Int?,
    outputTreeUri: String?,
    policyHolder: AtomicReferencePolicy,
  ): Boolean {
    if (policyHolder.value == DuplicateChapterPolicy.OVERWRITE) return false

    val libMatch = findExistingChapterInLibrary(seriesName, chapterName)
    val storageMatch =
      if (libMatch == null) {
        storageManager.findExistingChapterConflict(seriesName, chapterName, outputTreeUri)
      } else {
        null
      }

    if (libMatch == null && storageMatch == null) return false

    val existingFileName = libMatch?.fileName ?: storageMatch?.fileName ?: "$chapterName.cbz"
    val existingPages = libMatch?.pageCount ?: storageMatch?.pageCount ?: 0

    return when (policyHolder.value) {
      DuplicateChapterPolicy.SKIP_EXISTING -> true
      DuplicateChapterPolicy.OVERWRITE -> false
      DuplicateChapterPolicy.ASK -> {
        duplicatePromptMutex.withLock {
          when (policyHolder.value) {
            DuplicateChapterPolicy.SKIP_EXISTING -> return@withLock true
            DuplicateChapterPolicy.OVERWRITE -> return@withLock false
            DuplicateChapterPolicy.ASK -> {
              val decision =
                onResolveDuplicateChapter(
                  seriesName,
                  chapterName,
                  existingFileName,
                  existingPages,
                  expectedPages,
                )
              if (decision.applyToAll) {
                policyHolder.value =
                  if (decision.action == DuplicateResolutionAction.SKIP) {
                    DuplicateChapterPolicy.SKIP_EXISTING
                  } else {
                    DuplicateChapterPolicy.OVERWRITE
                  }
              }
              decision.action == DuplicateResolutionAction.SKIP
            }
          }
        }
      }
    }
  }

  private suspend fun awaitIfPaused() {
    while (isPausedFlag.get() && !stopRequestedFlag.get()) {
      delay(150L)
    }
  }

  private fun activeHtmlUserAgent(): String =
    if (preferBrowserUaForHtml) harvestedBrowserUa else MangaConstants.DESKTOP_USER_AGENT

  private fun refreshCachedMangagoCookies(url: String): String {
    val fresh =
      try {
        CookieManager.getInstance().getCookie(url)
          ?: CookieManager.getInstance().getCookie(MangaConstants.BASE_URL)
          ?: ""
      } catch (_: Throwable) {
        ""
      }
    if (fresh.isNotBlank()) {
      cachedMangagoCookies = fresh
    }
    return cachedMangagoCookies
  }

  private fun readCookies(url: String): String {
    if (MangagoParser.isMangagoUrl(url)) {
      val cached = cachedMangagoCookies
      if (cached.isNotBlank()) return cached
      return refreshCachedMangagoCookies(url)
    }
    return try {
      CookieManager.getInstance().getCookie(url).orEmpty()
    } catch (_: Throwable) {
      ""
    }
  }

  private fun cleanupSpool(dir: File, activeSpoolDirs: MutableSet<File>) {
    activeSpoolDirs.remove(dir)
    try {
      if (dir.exists()) dir.deleteRecursively()
    } catch (_: Throwable) {
    }
  }

  private fun buildResult(
    chaptersDone: AtomicInteger,
    touchedSeries: Set<String>,
    reachedStop: AtomicBoolean,
    totalBytes: AtomicLong,
    runStartedAtMs: Long,
    totalPanelsSaved: AtomicInteger,
    totalFailedPanels: AtomicInteger,
  ): ScrapeResult {
    val elapsed = (System.currentTimeMillis() - runStartedAtMs).coerceAtLeast(1L)
    return ScrapeResult(
      chaptersDone = chaptersDone.get(),
      touchedSeries = touchedSeries.toSet(),
      reachedStopChapter = reachedStop.get(),
      totalBytes = totalBytes.get(),
      totalElapsedMs = elapsed,
      totalPanelsSaved = totalPanelsSaved.get(),
      totalFailedPanels = totalFailedPanels.get(),
    )
  }

  private class AtomicReferencePolicy(@Volatile var value: DuplicateChapterPolicy)

  companion object {
    private const val MAX_PANEL_IMAGE_BYTES = 40L * 1024L * 1024L
    private const val MAX_COVER_DOWNLOAD_BYTES = 16L * 1024L * 1024L

    fun shouldUseIpSniFallback(host: String, isTlsOrSniFailure: Boolean): Boolean {
      return '_' in host || isTlsOrSniFailure
    }
  }
}
