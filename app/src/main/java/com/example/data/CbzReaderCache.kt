package com.example.data

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import com.example.data.StorageManager.Companion.ArchiveFormat
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import org.json.JSONObject

@Stable
@OptIn(ExperimentalCoroutinesApi::class)
class CbzReaderCache(private val context: Context) {

  @Immutable
  data class PageSlice(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap,
    val painter: BitmapPainter,
    val aspectRatio: Float,
  )

  @Immutable
  data class CachedPage(
    val slices: List<PageSlice>,
    val aspectRatio: Float,
  ) {
    val primaryBitmap: Bitmap? get() = slices.firstOrNull()?.bitmap
    val isRecycled: Boolean get() = slices.isEmpty() || slices.any { it.bitmap.isRecycled }
    val allocationByteCount: Int
      get() = slices.sumOf { if (it.bitmap.isRecycled) 0 else it.bitmap.allocationByteCount }
  }

  private val cacheRoot = File(context.cacheDir, "cbz_reader").apply { mkdirs() }

  // L1 Memory Cache capped at 24% of VM heap (measured via allocationByteCount) for effortless long-strip scrolling
  private val memoryCache: LruCache<String, CachedPage> = run {
    val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).coerceAtLeast(48 * 1024L)
    val cacheKb = ((maxKb * 24L) / 100L).toInt().coerceIn(48 * 1024, 192 * 1024)
    object : LruCache<String, CachedPage>(cacheKb) {
      override fun sizeOf(key: String, value: CachedPage): Int {
        return (value.allocationByteCount / 1024).coerceAtLeast(1)
      }

      override fun entryRemoved(
        evicted: Boolean,
        key: String,
        oldValue: CachedPage,
        newValue: CachedPage?,
      ) {
        // Never mutate evicted bitmaps via inBitmap pooling; let GC reclaim them safely once RenderThread finishes.
      }
    }
  }

  // Tracks active UI pin counts so inBitmap pooling never mutates a bitmap currently held by Compose
  private val activePinCounts = ConcurrentHashMap<String, Int>()
  private val bitmapPool = ArrayDeque<Bitmap>(MAX_POOL_COUNT)
  private val bitmapPoolLock = Any()
  private var bitmapPoolBytes = 0L

  private val tempDecodeStorage = ThreadLocal.withInitial { ByteArray(32 * 1024) }

  private val aspectRatios = ConcurrentHashMap<String, Float>()
  private val _ratioVersion = MutableStateFlow(0)
  val ratioVersion: StateFlow<Int> = _ratioVersion.asStateFlow()

  private val dirtyRatioChapters = ConcurrentHashMap.newKeySet<String>()
  private val activeExtractions = ConcurrentHashMap<String, ExtractionSession>()
  private val inFlightLoads = ConcurrentHashMap<String, CompletableDeferred<CachedPage?>>()
  private val preindexedChapters = ConcurrentHashMap.newKeySet<String>()
  private val lastPrefetchCenterByChapter = ConcurrentHashMap<String, Int>()
  private val prefetchTasksByChapter = ConcurrentHashMap<String, ConcurrentHashMap<Int, Job>>()

  // Pooled random-access archive sessions for O(1) ZipFile reads and thread-confined PdfRenderer
  private val zipSessions = LinkedHashMap<String, ZipSession>(4, 0.75f, true)
  private val zipLock = Any()

  private val pdfSessions = LinkedHashMap<String, PdfSession>(4, 0.75f, true)
  private val pdfExecutor =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "PdfRender").apply { isDaemon = true }
    }
  private val pdfDispatcher = pdfExecutor.asCoroutineDispatcher()
  private val pdfMutex = Mutex()

  // Background-priority decode pool so heavy JPEG/WebP decoding NEVER preempts Android's UI/RenderThread during scroll
  private val decodeSemaphore = Semaphore(3)
  private val decodeExecutor =
    Executors.newFixedThreadPool(3) { runnable ->
      Thread(
        {
          try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
          } catch (_: Throwable) {
          }
          runnable.run()
        },
        "CbzDecode",
      ).apply { isDaemon = true }
    }
  private val decodeDispatcher = decodeExecutor.asCoroutineDispatcher()
  private val prefetchDispatcher = Dispatchers.IO.limitedParallelism(2)
  private val prefetchScope = CoroutineScope(SupervisorJob() + prefetchDispatcher)
  private val diskLock = Any()

  private val trimListener: (Int) -> Unit = { level ->
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
        memoryCache.evictAll()
        clearBitmapPool()
        closeAllZipSessions()
        pruneAspectRatiosIfOversized(maxEntries = 800)
        prefetchScope.launch { closeAllPdfSessions() }
      }
      level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
        memoryCache.trimToSize(memoryCache.maxSize() / 2)
        clearBitmapPool()
        pruneAspectRatiosIfOversized(maxEntries = 2000)
      }
    }
  }

  init {
    AppDiagnostics.registerMemoryTrimListener(trimListener)
  }

  private class ZipSession(
    val file: File,
    val zipFile: ZipFile,
    val entryMap: Map<String, ZipEntry>,
    val sortedImageEntries: List<String>,
  ) {
    fun closeQuietly() {
      try {
        zipFile.close()
      } catch (_: Throwable) {
      }
    }
  }

  private class PdfSession(
    val pfd: ParcelFileDescriptor,
    val renderer: PdfRenderer,
  ) {
    fun closeQuietly() {
      try {
        renderer.close()
      } catch (_: Throwable) {
      }
      try {
        pfd.close()
      } catch (_: Throwable) {
      }
    }
  }

  private class ExtractionSession(
    val dir: File,
    val entryFiles: ConcurrentHashMap<String, File> = ConcurrentHashMap(),
    val entrySignals: ConcurrentHashMap<String, CompletableDeferred<File?>> = ConcurrentHashMap(),
    val sortedEntries: CompletableDeferred<List<String>> = CompletableDeferred(),
    val completed: CompletableDeferred<Unit> = CompletableDeferred(),
  )

  fun memoryKey(chapterId: String, entryName: String): String = "$chapterId::$entryName"

  fun markPageAttached(chapterId: String, entryName: String) {
    val key = memoryKey(chapterId, entryName)
    activePinCounts.compute(key) { _, prev -> (prev ?: 0) + 1 }
  }

  fun markPageDetached(chapterId: String, entryName: String) {
    val key = memoryKey(chapterId, entryName)
    activePinCounts.compute(key) { _, prev ->
      val next = (prev ?: 0) - 1
      if (next <= 0) null else next
    }
  }

  fun getCachedPage(chapterId: String, entryName: String): CachedPage? {
    val key = memoryKey(chapterId, entryName)
    val page = memoryCache.get(key) ?: return null
    return if (!page.isRecycled) {
      page
    } else {
      memoryCache.remove(key)
      null
    }
  }

  fun getCachedBitmap(chapterId: String, entryName: String): Bitmap? =
    getCachedPage(chapterId, entryName)?.primaryBitmap

  fun getCachedAspectRatio(chapterId: String, entryName: String): Float? =
    aspectRatios[memoryKey(chapterId, entryName)]

  // ---------------- Bitmap Reuse Pool (API 26+) ----------------

  private fun offerToBitmapPool(page: CachedPage) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    synchronized(bitmapPoolLock) {
      for (slice in page.slices) {
        val bmp = slice.bitmap
        if (bmp.isRecycled || !bmp.isMutable) continue
        val bytes = bmp.allocationByteCount.toLong()
        if (bytes <= 0L || bytes > MAX_SINGLE_POOL_BITMAP_BYTES) continue
        while (bitmapPool.size >= MAX_POOL_COUNT || bitmapPoolBytes + bytes > MAX_POOL_BYTES) {
          val evicted = bitmapPool.removeFirstOrNull() ?: break
          if (!evicted.isRecycled) {
            bitmapPoolBytes = (bitmapPoolBytes - evicted.allocationByteCount).coerceAtLeast(0L)
          }
        }
        bitmapPool.addLast(bmp)
        bitmapPoolBytes += bytes
      }
    }
  }

  private fun borrowFromBitmapPool(
    reqWidth: Int,
    reqHeight: Int,
    config: Bitmap.Config,
  ): Bitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    if (reqWidth <= 0 || reqHeight <= 0) return null
    val bytesPerPx = if (config == Bitmap.Config.RGB_565) 2L else 4L
    val neededBytes = reqWidth.toLong() * reqHeight.toLong() * bytesPerPx
    if (neededBytes <= 0L) return null

    synchronized(bitmapPoolLock) {
      var bestIdx = -1
      var bestBytes = Long.MAX_VALUE
      val it = bitmapPool.iterator()
      var idx = 0
      while (it.hasNext()) {
        val candidate = it.next()
        if (candidate.isRecycled || !candidate.isMutable) {
          it.remove()
          continue
        }
        val capBytes = candidate.allocationByteCount.toLong()
        if (capBytes >= neededBytes && capBytes < bestBytes && candidate.config == config) {
          bestIdx = idx
          bestBytes = capBytes
        }
        idx++
      }
      if (bestIdx >= 0) {
        val chosen = bitmapPool.removeAt(bestIdx)
        bitmapPoolBytes = (bitmapPoolBytes - chosen.allocationByteCount).coerceAtLeast(0L)
        return chosen
      }
    }
    return null
  }

  private fun returnBitmapToPool(bitmap: Bitmap) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (bitmap.isRecycled || !bitmap.isMutable) return
    val bytes = bitmap.allocationByteCount.toLong()
    if (bytes <= 0L || bytes > MAX_SINGLE_POOL_BITMAP_BYTES) return
    synchronized(bitmapPoolLock) {
      if (bitmapPool.size < MAX_POOL_COUNT && bitmapPoolBytes + bytes <= MAX_POOL_BYTES) {
        bitmapPool.addLast(bitmap)
        bitmapPoolBytes += bytes
      }
    }
  }

  private fun clearBitmapPool() {
    synchronized(bitmapPoolLock) {
      bitmapPool.clear()
      bitmapPoolBytes = 0L
    }
  }

  // ---------------- ZipFile O(1) Session Management ----------------

  private fun closeAllZipSessions() {
    synchronized(zipLock) {
      zipSessions.values.forEach { it.closeQuietly() }
      zipSessions.clear()
    }
  }

  private fun closeZipSession(chapterId: String) {
    synchronized(zipLock) {
      zipSessions.remove(chapterId)?.closeQuietly()
    }
  }

  private fun getOrOpenZipSession(chapterId: String, file: File): ZipSession? {
    synchronized(zipLock) {
      zipSessions[chapterId]?.let { existing ->
        if (existing.file.absolutePath == file.absolutePath && file.exists()) {
          return existing
        }
        zipSessions.remove(chapterId)?.closeQuietly()
      }
    }
    if (!file.exists() || !file.isFile || file.length() <= 0L) return null

    return try {
      val zf = ZipFile(file)
      val entryMap = HashMap<String, ZipEntry>()
      val imageNames = mutableListOf<String>()
      val enum = zf.entries()
      while (enum.hasMoreElements()) {
        val entry = enum.nextElement()
        if (!entry.isDirectory && isImageEntry(entry.name)) {
          entryMap[entry.name] = entry
          imageNames.add(entry.name)
        }
      }
      val sorted = imageNames.sortedWith(::naturalCompare)
      val session = ZipSession(file, zf, entryMap, sorted)
      synchronized(zipLock) {
        zipSessions[chapterId]?.let { raced ->
          session.closeQuietly()
          return raced
        }
        while (zipSessions.size >= MAX_OPEN_ARCHIVES) {
          val oldestKey = zipSessions.entries.firstOrNull()?.key ?: break
          zipSessions.remove(oldestKey)?.closeQuietly()
        }
        zipSessions[chapterId] = session
      }
      session
    } catch (_: Throwable) {
      null
    }
  }

  private fun resolveLocalArchiveFile(chapterId: String, uri: Uri): File? {
    if (uri.scheme == "file" && uri.path != null) {
      val f = File(uri.path!!)
      if (f.exists() && f.length() > 0L) return f
    }
    val dir = chapterCacheDir(chapterId)
    val spooledZip = File(dir, ZIP_CACHE_FILE_NAME)
    if (spooledZip.exists() && spooledZip.length() > 0L && File(dir, ".zip_complete").exists()) {
      return spooledZip
    }
    return null
  }

  private fun spoolContentZipToCacheIfNeeded(chapterId: String, uri: Uri): File? {
    val dir = chapterCacheDir(chapterId)
    val cachedZip = File(dir, ZIP_CACHE_FILE_NAME)
    val marker = File(dir, ".zip_complete")
    if (cachedZip.exists() && cachedZip.length() > 0L && marker.exists()) {
      dir.setLastModified(System.currentTimeMillis())
      return cachedZip
    }
    return try {
      dir.mkdirs()
      evictOldChapterDirsLocked(keepDirName = dir.name)
      val tmp = File(dir, "$ZIP_CACHE_FILE_NAME.part")
      context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(tmp).use { output -> input.copyTo(output, 64 * 1024) }
      }
      if (tmp.exists() && tmp.length() > 0L) {
        if (cachedZip.exists()) cachedZip.delete()
        tmp.renameTo(cachedZip)
        marker.createNewFile()
        dir.setLastModified(System.currentTimeMillis())
        cachedZip
      } else {
        tmp.delete()
        null
      }
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "CBZ spool failed for $chapterId", t)
      null
    }
  }

  /**
   * Prepares a chapter in a single pass across CBZ (ZIP), CBR (RAR4/RAR5), and PDF:
   * - For PDF: opens via thread-confined PdfRenderer & records all page ratios immediately.
   * - For CBZ (`file://` or cached/spooled `content://`): opens persistent ZipFile once, lists entries in O(1).
   * - For CBR: reuses L2 disk cache if extracted, or stream-extracts sequentially in background while returning sorted list immediately.
   */
  suspend fun prepareChapterAndListEntries(
    chapterId: String,
    uriString: String,
    storageManager: StorageManager,
    fileNameHint: String = "",
  ): List<String> =
    withContext(Dispatchers.IO) {
      val dir = chapterCacheDir(chapterId)
      loadPersistedAspectRatios(chapterId, dir)

      val uri = Uri.parse(uriString)
      val format = storageManager.resolveArchiveFormat(uri, fileNameHint)

      if (format == ArchiveFormat.PDF) {
        return@withContext preparePdfEntries(chapterId, uri, dir)
      }

      if (format == ArchiveFormat.CBZ) {
        val localFile =
          resolveLocalArchiveFile(chapterId, uri)
            ?: if (uri.scheme == "content") spoolContentZipToCacheIfNeeded(chapterId, uri) else null
        if (localFile != null) {
          getOrOpenZipSession(chapterId, localFile)?.sortedImageEntries?.takeIf { it.isNotEmpty() }?.let {
            return@withContext it
          }
        }
      }

      readCachedEntriesIfComplete(dir)?.let { cached ->
        dir.setLastModified(System.currentTimeMillis())
        return@withContext cached
      }

      val session =
        if (format == ArchiveFormat.CBR) {
          startSinglePassCbrExtraction(chapterId, uri)
        } else {
          startSinglePassExtraction(chapterId, uri)
        }
      val entries =
        try {
          session.sortedEntries.await()
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Throwable) {
          emptyList()
        }

      if (entries.isNotEmpty()) {
        return@withContext entries
      }
      val fallback = storageManager.listCbzEntries(uriString).filter(::isImageEntry).sortedWith(::naturalCompare)
      if (fallback.isNotEmpty() || format == ArchiveFormat.CBR) {
        return@withContext fallback
      }
      startSinglePassCbrExtraction(chapterId, uri).let { cbrSession ->
        try {
          cbrSession.sortedEntries.await()
        } catch (_: Throwable) {
          emptyList()
        }
      }
    }

  /**
   * Synchronously indexes bounds around [anchorIndex] so the opening viewport and immediate
   * neighbor panels render at their exact aspect ratios on frame 1 (zero layout shift).
   */
  suspend fun preindexWindowAspectRatiosSync(
    chapterId: String,
    uriString: String,
    entries: List<String>,
    anchorIndex: Int,
    radius: Int = 10,
  ) {
    if (entries.isEmpty()) return
    if (StorageManager.isPdfPageEntry(entries.first())) return
    withContext(Dispatchers.IO) {
      val uri = Uri.parse(uriString)
      val from = (anchorIndex - 4).coerceAtLeast(0)
      val to = (anchorIndex + radius).coerceAtMost(entries.lastIndex)
      val localZip = resolveLocalArchiveFile(chapterId, uri)
      val zipSession =
        if (localZip != null && !uriString.endsWith(".cbr", true) && !uriString.endsWith(".rar", true)) {
          getOrOpenZipSession(chapterId, localZip)
        } else {
          null
        }
      val dir = chapterCacheDir(chapterId)
      var updated = 0
      for (idx in from..to) {
        val entryName = entries[idx]
        val key = memoryKey(chapterId, entryName)
        if (aspectRatios.containsKey(key)) continue
        val resolved =
          if (zipSession != null) {
            indexBoundsFromZipSession(chapterId, zipSession, entryName)
          } else {
            val f = resolveConfinedEntryFile(dir, entryName)
            if (f != null && f.exists() && f.length() > 0L) indexBoundsFromFile(chapterId, entryName, f) else false
          }
        if (resolved) updated++
      }
      if (updated > 0) {
        _ratioVersion.value++
      }
    }
  }

  /**
   * Pre-indexes remaining image aspect ratios (inJustDecodeBounds = true, no pixel allocation) for all pages
   * of a chapter outward from [anchorIndex] so LazyColumn placeholders have exact heights BEFORE scrolling reaches them.
   */
  fun preindexChapterAspectRatios(
    chapterId: String,
    uriString: String,
    entries: List<String>,
    anchorIndex: Int = 0,
  ) {
    if (entries.isEmpty() || !preindexedChapters.add(chapterId)) return
    prefetchScope.launch {
      try {
        val uri = Uri.parse(uriString)
        if (StorageManager.isPdfPageEntry(entries.first())) return@launch

        val clampedAnchor = anchorIndex.coerceIn(0, entries.lastIndex)
        val orderedEntries =
          entries.indices
            .sortedBy { idx -> abs(idx - clampedAnchor) }
            .map { idx -> entries[idx] }

        var updated = 0
        val localZip =
          if (!uriString.endsWith(".cbr", true) && !uriString.endsWith(".rar", true)) {
            resolveLocalArchiveFile(chapterId, uri)
          } else {
            null
          }
        val zipSession = if (localZip != null) getOrOpenZipSession(chapterId, localZip) else null

        if (zipSession != null) {
          for (entryName in orderedEntries) {
            val key = memoryKey(chapterId, entryName)
            if (aspectRatios.containsKey(key)) continue
            if (indexBoundsFromZipSession(chapterId, zipSession, entryName)) {
              updated++
              if (updated % 4 == 0) _ratioVersion.value++
            }
          }
        } else {
          val dir = chapterCacheDir(chapterId)
          fun scanDiskBounds() {
            for (entryName in orderedEntries) {
              val key = memoryKey(chapterId, entryName)
              if (aspectRatios.containsKey(key)) continue
              val f = resolveConfinedEntryFile(dir, entryName) ?: continue
              if (!f.exists() || f.length() <= 0L) continue
              if (indexBoundsFromFile(chapterId, entryName, f)) {
                updated++
                if (updated % 4 == 0) _ratioVersion.value++
              }
            }
          }
          scanDiskBounds()
          val active = activeExtractions[chapterId]
          if (active != null && !active.completed.isCompleted) {
            active.completed.await()
            scanDiskBounds()
          }
        }
        if (updated > 0) {
          _ratioVersion.value++
          persistAspectRatios(chapterId, chapterCacheDir(chapterId))
        }
      } catch (ce: CancellationException) {
        preindexedChapters.remove(chapterId)
        throw ce
      } catch (_: Throwable) {
        preindexedChapters.remove(chapterId)
      }
    }
  }

  /**
   * Synchronously pre-decodes the opening page window around [anchorIndex] so entering a chapter
   * renders crisply on frame 1 without pop-in or layout shifts.
   */
  suspend fun prewarmInitialWindow(
    chapterId: String,
    uriString: String,
    entries: List<String>,
    anchorIndex: Int,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
  ) {
    if (entries.isEmpty()) return
    val clamped = anchorIndex.coerceIn(0, entries.lastIndex)
    val initialIndices =
      listOf(clamped, clamped + 1, clamped - 1)
        .filter { it in entries.indices }
        .distinct()
    for (idx in initialIndices.take(2)) {
      val entryName = entries[idx]
      if (getCachedPage(chapterId, entryName) == null) {
        loadPage(chapterId, uriString, entryName, targetWidthPx, storageManager)
      }
    }
  }

  /**
   * Pre-warms the next chapter in background so Next Chapter switches instantaneously.
   */
  fun prewarmChapter(
    chapterId: String,
    uriString: String,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
    fileNameHint: String = "",
  ) {
    prefetchScope.launch {
      try {
        val entries = prepareChapterAndListEntries(chapterId, uriString, storageManager, fileNameHint)
        preindexWindowAspectRatiosSync(chapterId, uriString, entries, anchorIndex = 0, radius = 8)
        preindexChapterAspectRatios(chapterId, uriString, entries)
        for (idx in 0 until minOf(2, entries.size)) {
          val entryName = entries[idx]
          if (getCachedPage(chapterId, entryName) == null) {
            loadPage(chapterId, uriString, entryName, targetWidthPx, storageManager)
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Prewarm failed for chapter $chapterId", t)
      }
    }
  }

  suspend fun loadPage(
    chapterId: String,
    uriString: String,
    entryName: String,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
  ): CachedPage? {
    val key = memoryKey(chapterId, entryName)
    getCachedPage(chapterId, entryName)?.let { return it }

    val mine = CompletableDeferred<CachedPage?>()
    val existing = inFlightLoads.putIfAbsent(key, mine)
    if (existing != null) {
      return existing.await()
    }

    return try {
      val loaded =
        withContext(decodeDispatcher) {
          getCachedPage(chapterId, entryName)?.let { return@withContext it }

          val uri = Uri.parse(uriString)
          if (StorageManager.isPdfPageEntry(entryName)) {
            val pageIndex = StorageManager.parsePdfPageIndex(entryName)
            val diskCachedPdfWebp = resolvePdfDiskCacheFile(chapterId, pageIndex, targetWidthPx)
            val decoded =
              if (diskCachedPdfWebp.exists() && diskCachedPdfWebp.length() > 0L) {
                decodeSemaphore.withPermit {
                  decodeFromFile(diskCachedPdfWebp, targetWidthPx, chapterId, key)
                }
              } else {
                renderPdfPageSlices(chapterId, uri, pageIndex, targetWidthPx, key, diskCachedPdfWebp)
              }
            if (!decoded.isNullOrEmpty() && decoded.none { it.bitmap.isRecycled }) {
              cacheAndReturn(chapterId, key, decoded)
            } else {
              null
            }
          } else {
            val format = storageManager.resolveArchiveFormat(uri)
            val isCbr = format == ArchiveFormat.CBR
            val localZip = if (!isCbr) resolveLocalArchiveFile(chapterId, uri) else null
            val extractedFile =
              if (localZip == null) {
                awaitExtractedFile(chapterId, uri, entryName, forceCbr = isCbr)
              } else {
                null
              }

            decodeSemaphore.withPermit {
              val decodedSlices =
                try {
                  when {
                    localZip != null -> {
                      decodeFromZipSession(chapterId, localZip, entryName, targetWidthPx, key)
                        ?: awaitExtractedFile(chapterId, uri, entryName, forceCbr = false)?.let {
                          decodeFromFile(it, targetWidthPx, chapterId, key)
                        }
                    }
                    extractedFile != null && extractedFile.exists() -> {
                      decodeFromFile(extractedFile, targetWidthPx, chapterId, key)
                    }
                    else -> {
                      val bytes = storageManager.readCbzEntryBytes(uriString, entryName)
                      if (bytes != null) decodeFromBytes(bytes, targetWidthPx, chapterId, key) else null
                    }
                  }
                } catch (_: OutOfMemoryError) {
                  AppDiagnostics.record("MEMORY", "OOM decoding $entryName; trimming reader memory cache")
                  memoryCache.trimToSize(memoryCache.maxSize() / 3)
                  clearBitmapPool()
                  null
                } catch (ce: CancellationException) {
                  throw ce
                } catch (t: Throwable) {
                  AppDiagnostics.record("WARNING", "Decode failed for $entryName", t)
                  null
                }

              if (!decodedSlices.isNullOrEmpty() && decodedSlices.none { it.bitmap.isRecycled }) {
                cacheAndReturn(chapterId, key, decodedSlices)
              } else {
                null
              }
            }
          }
        }
      mine.complete(loaded)
      loaded
    } catch (ce: CancellationException) {
      mine.cancel(ce)
      throw ce
    } catch (_: Throwable) {
      mine.complete(null)
      null
    } finally {
      inFlightLoads.remove(key, mine)
    }
  }

  private fun cacheAndReturn(
    chapterId: String,
    key: String,
    decodedSlices: List<PageSlice>,
  ): CachedPage {
    val totalW = decodedSlices.first().bitmap.width.coerceAtLeast(1)
    val totalH = decodedSlices.sumOf { it.bitmap.height }.coerceAtLeast(1)
    val ratio = (totalW.toFloat() / totalH.toFloat()).coerceIn(0.04f, 10f)
    val page = CachedPage(slices = decodedSlices, aspectRatio = ratio)
    memoryCache.put(key, page)
    flushDirtyAspectRatiosIfNeeded(chapterId)
    return page
  }

  suspend fun loadBitmap(
    chapterId: String,
    uriString: String,
    entryName: String,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
  ): Bitmap? = loadPage(chapterId, uriString, entryName, targetWidthPx, storageManager)?.primaryBitmap

  /**
   * Decodes only the visible tile region at crisp resolution when pinch-zoomed past 1.5x,
   * using BitmapRegionDecoder (CBZ/CBR) or matrix-clipped PdfRenderer (PDF).
   */
  suspend fun decodeZoomTile(
    chapterId: String,
    uriString: String,
    entryName: String,
    normalizedRect: RectF,
    targetTileWidthPx: Int,
    targetTileHeightPx: Int,
    storageManager: StorageManager,
  ): ImageBitmap? {
    val normLeft = normalizedRect.left.coerceIn(0f, 0.98f)
    val normTop = normalizedRect.top.coerceIn(0f, 0.98f)
    val normRight = normalizedRect.right.coerceIn(normLeft + 0.02f, 1f)
    val normBottom = normalizedRect.bottom.coerceIn(normTop + 0.02f, 1f)
    val outW = targetTileWidthPx.coerceIn(256, 2048)
    val outH = targetTileHeightPx.coerceIn(256, 2048)

    return withContext(decodeDispatcher) {
      val uri = Uri.parse(uriString)
      if (StorageManager.isPdfPageEntry(entryName)) {
        val pageIndex = StorageManager.parsePdfPageIndex(entryName)
        return@withContext renderPdfClippedTile(
          chapterId = chapterId,
          uri = uri,
          pageIndex = pageIndex,
          normLeft = normLeft,
          normTop = normTop,
          normRight = normRight,
          normBottom = normBottom,
          outW = outW,
          outH = outH,
        )
      }

      decodeSemaphore.withPermit {
        try {
          val format = storageManager.resolveArchiveFormat(uri)
          val isCbr = format == ArchiveFormat.CBR
          val localZip = if (!isCbr) resolveLocalArchiveFile(chapterId, uri) else null
          var bytesForBoundsAndRegion: ByteArray? = null
          var filePath: String? = null

          if (localZip != null) {
            val session = getOrOpenZipSession(chapterId, localZip)
            val entry = session?.entryMap?.get(entryName)
            if (session != null && entry != null && entry.size <= MAX_ARCHIVE_ENTRY_BYTES) {
              bytesForBoundsAndRegion =
                synchronized(session.zipFile) {
                  session.zipFile.getInputStream(entry).use { readBoundedEntryStream(it, MAX_ARCHIVE_ENTRY_BYTES) }
                }
            }
          }
          if (bytesForBoundsAndRegion == null) {
            val file = awaitExtractedFile(chapterId, uri, entryName, forceCbr = isCbr)
            if (file != null && file.exists()) {
              filePath = file.absolutePath
            }
          }

          val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
          when {
            filePath != null -> BitmapFactory.decodeFile(filePath, boundsOpts)
            bytesForBoundsAndRegion != null ->
              BitmapFactory.decodeByteArray(bytesForBoundsAndRegion, 0, bytesForBoundsAndRegion.size, boundsOpts)
            else -> return@withPermit null
          }
          val srcW = boundsOpts.outWidth
          val srcH = boundsOpts.outHeight
          if (srcW <= 0 || srcH <= 0) return@withPermit null

          val rect =
            Rect(
              (normLeft * srcW).toInt().coerceIn(0, srcW - 2),
              (normTop * srcH).toInt().coerceIn(0, srcH - 2),
              (normRight * srcW).roundToInt().coerceIn(2, srcW),
              (normBottom * srcH).roundToInt().coerceIn(2, srcH),
            )
          if (rect.width() <= 1 || rect.height() <= 1) return@withPermit null

          val decoder =
            when {
              filePath != null -> newRegionDecoder(filePath)
              bytesForBoundsAndRegion != null -> newRegionDecoder(bytesForBoundsAndRegion)
              else -> null
            } ?: return@withPermit null

          try {
            val sample = computeSampleSize(rect.width(), rect.height(), outW, MAX_DECODE_PIXELS)
            val regionOpts =
              BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
                inTempStorage = tempDecodeStorage.get()
              }
            val bmp = decoder.decodeRegion(rect, regionOpts) ?: return@withPermit null
            bmp.prepareToDraw()
            bmp.asImageBitmap()
          } finally {
            try {
              decoder.recycle()
            } catch (_: Throwable) {
            }
          }
        } catch (_: Throwable) {
          null
        }
      }
    }
  }

  suspend fun readEntryBytes(
    chapterId: String,
    uriString: String,
    entryName: String,
    storageManager: StorageManager,
  ): ByteArray? =
    withContext(Dispatchers.IO) {
      val uri = Uri.parse(uriString)
      if (StorageManager.isPdfPageEntry(entryName)) {
        return@withContext storageManager.readCbzEntryBytes(uriString, entryName)
      }
      val localZip =
        if (!uriString.endsWith(".cbr", true) && !uriString.endsWith(".rar", true)) {
          resolveLocalArchiveFile(chapterId, uri)
        } else {
          null
        }
      if (localZip != null) {
        val session = getOrOpenZipSession(chapterId, localZip)
        val entry = session?.entryMap?.get(entryName)
        if (session != null && entry != null && entry.size <= MAX_ARCHIVE_ENTRY_BYTES) {
          val zipBytes =
            try {
              synchronized(session.zipFile) {
                session.zipFile.getInputStream(entry).use { readBoundedEntryStream(it, MAX_ARCHIVE_ENTRY_BYTES) }
              }
            } catch (_: Exception) {
              null
            }
          if (zipBytes != null) return@withContext zipBytes
        }
      }
      val extracted =
        awaitExtractedFile(
          chapterId,
          uri,
          entryName,
          forceCbr = storageManager.resolveArchiveFormat(uri) == ArchiveFormat.CBR,
        )
      if (extracted != null && extracted.exists() && extracted.length() <= MAX_ARCHIVE_ENTRY_BYTES) {
        return@withContext extracted.readBytes()
      }
      storageManager.readCbzEntryBytes(uriString, entryName)
    }

  /**
   * Sliding-window prefetcher:
   * - Prefetches [firstVisible - 2 .. lastVisible + 4] biased in the scroll direction.
   * - Cancels any in-flight prefetch job outside [firstVisible - 3 .. lastVisible + 5].
   * - Caps concurrent decodes via [decodeSemaphore] so RenderThread never starves.
   */
  fun updateViewportAndPrefetch(
    chapterId: String,
    uriString: String,
    entries: List<String>,
    firstVisibleIndex: Int,
    lastVisibleIndex: Int,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
    preferUp: Boolean? = null,
  ) {
    if (entries.isEmpty()) return
    // Run all map filtering, priority sorting, and task bookkeeping off the main thread so scroll frames stay 0ms
    prefetchScope.launch {
      val clampedFirst = firstVisibleIndex.coerceIn(0, entries.lastIndex)
      val clampedLast = lastVisibleIndex.coerceIn(clampedFirst, entries.lastIndex)
      val prev = lastPrefetchCenterByChapter.put(chapterId, clampedFirst)
      val scrollingUp = preferUp ?: (prev != null && clampedFirst < prev)

      val keepMin = (clampedFirst - CANCEL_BACK_MARGIN).coerceAtLeast(0)
      val keepMax = (clampedLast + CANCEL_FORWARD_MARGIN).coerceAtMost(entries.lastIndex)

      val chapterTasks = prefetchTasksByChapter.computeIfAbsent(chapterId) { ConcurrentHashMap() }
      val staleIndices = chapterTasks.keys.filter { it < keepMin || it > keepMax }
      for (staleIdx in staleIndices) {
        chapterTasks.remove(staleIdx)?.cancel()
      }

      val prefetchMin =
        (clampedFirst - if (scrollingUp) PREFETCH_AHEAD else PREFETCH_BEHIND).coerceAtLeast(0)
      val prefetchMax =
        (clampedLast + if (scrollingUp) PREFETCH_BEHIND else PREFETCH_AHEAD).coerceAtMost(entries.lastIndex)

      val orderedIndices =
        (prefetchMin..prefetchMax).sortedWith(
          compareBy<Int>(
            { idx ->
              when {
                idx in clampedFirst..clampedLast -> 0
                scrollingUp && idx < clampedFirst -> 1
                !scrollingUp && idx > clampedLast -> 1
                else -> 2
              }
            },
            { idx ->
              when {
                idx < clampedFirst -> clampedFirst - idx
                idx > clampedLast -> idx - clampedLast
                else -> 0
              }
            },
          )
        )

      for (idx in orderedIndices) {
        val entryName = entries[idx]
        val key = memoryKey(chapterId, entryName)
        if (getCachedPage(chapterId, entryName) != null || inFlightLoads.containsKey(key)) continue
        val existingJob = chapterTasks[idx]
        if (existingJob != null && existingJob.isActive) continue

        val job =
          prefetchScope.launch {
            try {
              loadPage(chapterId, uriString, entryName, targetWidthPx, storageManager)
            } finally {
              chapterTasks.remove(idx)
            }
          }
        chapterTasks[idx] = job
      }
    }
  }

  fun prefetchAround(
    chapterId: String,
    uriString: String,
    entries: List<String>,
    centerIndex: Int,
    targetWidthPx: Int = 1080,
    storageManager: StorageManager,
    preferUp: Boolean? = null,
  ) {
    updateViewportAndPrefetch(
      chapterId = chapterId,
      uriString = uriString,
      entries = entries,
      firstVisibleIndex = centerIndex,
      lastVisibleIndex = centerIndex,
      targetWidthPx = targetWidthPx,
      storageManager = storageManager,
      preferUp = preferUp,
    )
  }

  fun evictChapterCache(chapterId: String) {
    prefetchTasksByChapter.remove(chapterId)?.values?.forEach { it.cancel() }
    preindexedChapters.remove(chapterId)
    lastPrefetchCenterByChapter.remove(chapterId)
    dirtyRatioChapters.remove(chapterId)
    val prefix = "$chapterId::"
    aspectRatios.keys.filter { it.startsWith(prefix) }.forEach { aspectRatios.remove(it) }
    memoryCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { memoryCache.remove(it) }
    activePinCounts.keys.filter { it.startsWith(prefix) }.forEach { activePinCounts.remove(it) }
    closeZipSession(chapterId)
    prefetchScope.launch {
      closePdfSession(chapterId)
      try {
        chapterCacheDir(chapterId).deleteRecursively()
      } catch (_: Throwable) {
      }
    }
  }

  fun flushChapterAspectRatios(chapterId: String) {
    prefetchScope.launch {
      persistAspectRatios(chapterId, chapterCacheDir(chapterId))
    }
  }

  suspend fun clearAllCaches(): Long =
    withContext(Dispatchers.IO) {
      prefetchTasksByChapter.values.forEach { map -> map.values.forEach { it.cancel() } }
      prefetchTasksByChapter.clear()
      preindexedChapters.clear()
      lastPrefetchCenterByChapter.clear()
      dirtyRatioChapters.clear()
      aspectRatios.clear()
      activePinCounts.clear()
      memoryCache.evictAll()
      clearBitmapPool()
      closeAllZipSessions()
      closeAllPdfSessions()
      var freedBytes = 0L
      synchronized(diskLock) {
        try {
          cacheRoot.walkTopDown().filter { it.isFile }.forEach { freedBytes += it.length() }
          cacheRoot.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Throwable) {
        }
      }
      _ratioVersion.value++
      freedBytes
    }

  fun trimMemory() {
    memoryCache.evictAll()
    clearBitmapPool()
    closeAllZipSessions()
    pruneAspectRatiosIfOversized(maxEntries = 800)
    prefetchScope.launch { closeAllPdfSessions() }
  }

  private fun pruneAspectRatiosIfOversized(maxEntries: Int) {
    if (aspectRatios.size <= maxEntries) return
    val toRemove = aspectRatios.size - maxEntries
    var removed = 0
    val iter = aspectRatios.keys.iterator()
    while (iter.hasNext() && removed < toRemove) {
      val key = iter.next()
      val sep = key.indexOf("::")
      val chId = if (sep > 0) key.substring(0, sep) else ""
      if (chId !in dirtyRatioChapters) {
        iter.remove()
        removed++
      }
    }
  }

  fun release() {
    AppDiagnostics.unregisterMemoryTrimListener(trimListener)
    prefetchTasksByChapter.values.forEach { map -> map.values.forEach { it.cancel() } }
    prefetchTasksByChapter.clear()
    memoryCache.evictAll()
    clearBitmapPool()
    closeAllZipSessions()
    try {
      pdfExecutor.submit { closeAllPdfSessionsDirect() }
    } catch (_: Throwable) {
      closeAllPdfSessionsDirect()
    }
    pdfExecutor.shutdown()
    prefetchScope.cancel()
  }

  // ---------------- Thread-Confined PdfRenderer + L2 WebP Cache ----------------

  private fun closeAllPdfSessionsDirect() {
    pdfSessions.values.forEach { it.closeQuietly() }
    pdfSessions.clear()
  }

  private suspend fun closeAllPdfSessions() {
    withContext(pdfDispatcher) {
      pdfMutex.withLock {
        closeAllPdfSessionsDirect()
      }
    }
  }

  private suspend fun closePdfSession(chapterId: String) {
    withContext(pdfDispatcher) {
      pdfMutex.withLock {
        pdfSessions.remove(chapterId)?.closeQuietly()
      }
    }
  }

  private fun getOrOpenPdfSessionConfined(chapterId: String, uri: Uri): PdfSession? {
    pdfSessions[chapterId]?.let { return it }

    while (pdfSessions.size >= MAX_OPEN_ARCHIVES) {
      val oldestKey = pdfSessions.entries.firstOrNull()?.key ?: break
      pdfSessions.remove(oldestKey)?.closeQuietly()
    }

    val dir = chapterCacheDir(chapterId)
    val cachedPdf = File(dir, PDF_CACHE_FILE_NAME)

    fun tryOpenPfd(pfd: ParcelFileDescriptor?): PdfSession? {
      if (pfd == null) return null
      return try {
        val renderer = PdfRenderer(pfd)
        PdfSession(pfd, renderer).also { pdfSessions[chapterId] = it }
      } catch (_: Throwable) {
        try {
          pfd.close()
        } catch (_: Exception) {
        }
        null
      }
    }

    if (uri.scheme == "file" && uri.path != null) {
      val f = File(uri.path!!)
      if (f.exists()) {
        tryOpenPfd(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY))?.let { return it }
      }
    }

    if (cachedPdf.exists() && cachedPdf.length() > 0 && File(dir, ".complete").exists()) {
      tryOpenPfd(ParcelFileDescriptor.open(cachedPdf, ParcelFileDescriptor.MODE_READ_ONLY))?.let { return it }
    }

    if (uri.scheme == "content") {
      try {
        val directPfd = context.contentResolver.openFileDescriptor(uri, "r")
        tryOpenPfd(directPfd)?.let { return it }
      } catch (_: Throwable) {
      }
    }

    try {
      dir.mkdirs()
      evictOldChapterDirsLocked(keepDirName = dir.name)
      val tmp = File(dir, "$PDF_CACHE_FILE_NAME.part")
      context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(tmp).use { output -> input.copyTo(output, 64 * 1024) }
      }
      if (tmp.exists() && tmp.length() > 0) {
        if (cachedPdf.exists()) cachedPdf.delete()
        tmp.renameTo(cachedPdf)
        File(dir, ".complete").createNewFile()
        dir.setLastModified(System.currentTimeMillis())
        tryOpenPfd(ParcelFileDescriptor.open(cachedPdf, ParcelFileDescriptor.MODE_READ_ONLY))?.let { return it }
      }
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "PDF copy fallback failed for $chapterId", t)
    }
    return null
  }

  private fun resolvePdfDiskCacheFile(chapterId: String, pageIndex: Int, targetWidthPx: Int): File {
    val widthBucket = targetWidthPx.coerceIn(720, 2160)
    return File(chapterCacheDir(chapterId), "pdf_p${pageIndex}_w$widthBucket.webp")
  }

  private suspend fun preparePdfEntries(chapterId: String, uri: Uri, dir: File): List<String> {
    return withContext(pdfDispatcher) {
      pdfMutex.withLock {
        val session = getOrOpenPdfSessionConfined(chapterId, uri) ?: return@withLock emptyList()
        val count = session.renderer.pageCount
        val entries = List(count) { idx -> StorageManager.pdfPageEntryName(idx) }
        if (entries.isNotEmpty() && aspectRatios["$chapterId::${entries.first()}"] == null) {
          for (idx in 0 until count) {
            try {
              session.renderer.openPage(idx).use { page ->
                if (page.height > 0) {
                  val ratio = (page.width.toFloat() / page.height.toFloat()).coerceIn(0.04f, 10f)
                  aspectRatios["$chapterId::${entries[idx]}"] = ratio
                  dirtyRatioChapters.add(chapterId)
                }
              }
            } catch (_: Throwable) {
            }
          }
          _ratioVersion.value++
          persistAspectRatios(chapterId, dir)
        }
        entries
      }
    }
  }

  private suspend fun renderPdfPageSlices(
    chapterId: String,
    uri: Uri,
    pageIndex: Int,
    targetWidthPx: Int,
    cacheKey: String,
    diskCacheFile: File,
  ): List<PageSlice>? {
    val rendered565 =
      withContext(pdfDispatcher) {
        pdfMutex.withLock {
          val session = getOrOpenPdfSessionConfined(chapterId, uri) ?: return@withLock null
          if (pageIndex < 0 || pageIndex >= session.renderer.pageCount) return@withLock null
          session.renderer.openPage(pageIndex).use { page ->
            val pw = page.width.coerceAtLeast(1)
            val ph = page.height.coerceAtLeast(1)
            val ratio = (pw.toFloat() / ph.toFloat()).coerceIn(0.04f, 10f)
            aspectRatios[cacheKey] = ratio
            dirtyRatioChapters.add(chapterId)

            var renderW = targetWidthPx.coerceIn(720, 2160)
            var renderH = (renderW / ratio).toInt().coerceAtLeast(1)
            val pixels = renderW.toLong() * renderH.toLong()
            if (pixels > MAX_DECODE_PIXELS) {
              val scaleDown = sqrt(MAX_DECODE_PIXELS.toDouble() / pixels.toDouble())
              renderW = (renderW * scaleDown).toInt().coerceAtLeast(480)
              renderH = (renderH * scaleDown).toInt().coerceAtLeast(480)
            }

            // PdfRenderer requires ARGB_8888 target; copy immediately to RGB_565 to cut L1/GPU RAM in half
            val argb = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
            try {
              Canvas(argb).drawColor(Color.WHITE)
              page.render(argb, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
              writePdfPageToL2Webp(argb, diskCacheFile)
              val rgb565 = argb.copy(Bitmap.Config.RGB_565, false)
              if (rgb565 != null) {
                argb.recycle()
                rgb565
              } else {
                argb
              }
            } catch (t: Throwable) {
              if (!argb.isRecycled) argb.recycle()
              throw t
            }
          }
        }
      } ?: return null

    return sliceBitmapIfTall(rendered565)
  }

  private suspend fun renderPdfClippedTile(
    chapterId: String,
    uri: Uri,
    pageIndex: Int,
    normLeft: Float,
    normTop: Float,
    normRight: Float,
    normBottom: Float,
    outW: Int,
    outH: Int,
  ): ImageBitmap? {
    return withContext(pdfDispatcher) {
      pdfMutex.withLock {
        val session = getOrOpenPdfSessionConfined(chapterId, uri) ?: return@withLock null
        if (pageIndex < 0 || pageIndex >= session.renderer.pageCount) return@withLock null
        session.renderer.openPage(pageIndex).use { page ->
          val pw = page.width.toFloat().coerceAtLeast(1f)
          val ph = page.height.toFloat().coerceAtLeast(1f)
          val srcW = ((normRight - normLeft) * pw).coerceAtLeast(1f)
          val srcH = ((normBottom - normTop) * ph).coerceAtLeast(1f)
          val scaleX = outW.toFloat() / srcW
          val scaleY = outH.toFloat() / srcH
          val matrix =
            Matrix().apply {
              postTranslate(-normLeft * pw, -normTop * ph)
              postScale(scaleX, scaleY)
            }
          val tileArgb = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
          try {
            Canvas(tileArgb).drawColor(Color.WHITE)
            page.render(tileArgb, Rect(0, 0, outW, outH), matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val rgb565 = tileArgb.copy(Bitmap.Config.RGB_565, false)
            val finalBmp =
              if (rgb565 != null) {
                tileArgb.recycle()
                rgb565
              } else {
                tileArgb
              }
            finalBmp.prepareToDraw()
            finalBmp.asImageBitmap()
          } catch (_: Throwable) {
            if (!tileArgb.isRecycled) tileArgb.recycle()
            null
          }
        }
      }
    }
  }

  @Suppress("DEPRECATION")
  private fun writePdfPageToL2Webp(bitmap: Bitmap, dest: File) {
    try {
      val parent = dest.parentFile ?: return
      parent.mkdirs()
      val tmp = File(parent, "${dest.name}.part")
      val format =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          Bitmap.CompressFormat.WEBP_LOSSY
        } else {
          Bitmap.CompressFormat.WEBP
        }
      FileOutputStream(tmp).use { out ->
        bitmap.compress(format, 88, out)
      }
      if (tmp.exists() && tmp.length() > 0L) {
        if (dest.exists()) dest.delete()
        tmp.renameTo(dest)
        parent.setLastModified(System.currentTimeMillis())
      } else {
        tmp.delete()
      }
    } catch (_: Throwable) {
    }
  }

  // ---------------- Single-pass extraction + cached index ----------------

  private fun readCachedEntriesIfComplete(dir: File): List<String>? {
    val doneMarker = File(dir, ".complete")
    if (!doneMarker.exists()) return null

    val entriesFile = File(dir, ENTRIES_FILE_NAME)
    if (entriesFile.exists()) {
      val lines =
        try {
          entriesFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        } catch (_: Throwable) {
          emptyList()
        }
      if (lines.isNotEmpty() && File(dir, diskFileName(lines.first())).exists()) {
        return lines
      }
    }

    val existing =
      dir.listFiles()
        ?.filter {
          it.isFile &&
            it.name != ".complete" &&
            it.name != ".zip_complete" &&
            it.name != ENTRIES_FILE_NAME &&
            it.name != RATIOS_FILE_NAME &&
            it.name != ZIP_CACHE_FILE_NAME &&
            it.name != PDF_CACHE_FILE_NAME &&
            !it.name.startsWith("pdf_p") &&
            !it.name.endsWith(".part") &&
            isImageEntry(it.name)
        }
        ?.map { it.name }
        ?.sortedWith(::naturalCompare)
    return existing?.takeIf { it.isNotEmpty() }
  }

  private fun startSinglePassExtraction(chapterId: String, uri: Uri): ExtractionSession {
    activeExtractions[chapterId]?.let { existing ->
      if (!existing.completed.isCompleted || File(existing.dir, ".complete").exists()) {
        return existing
      }
    }

    val dir = chapterCacheDir(chapterId).apply { mkdirs() }
    val session = ExtractionSession(dir = dir)
    val prev = activeExtractions.putIfAbsent(chapterId, session)
    if (prev != null && (!prev.completed.isCompleted || File(prev.dir, ".complete").exists())) {
      return prev
    }
    activeExtractions[chapterId] = session

    prefetchScope.launch {
      val collectedNames = mutableListOf<String>()
      try {
        evictOldChapterDirsLocked(keepDirName = dir.name)
        val cached = readCachedEntriesIfComplete(dir)
        if (cached != null) {
          dir.setLastModified(System.currentTimeMillis())
          session.sortedEntries.complete(cached)
          return@launch
        }

        val doneMarker = File(dir, ".complete")
        context.contentResolver.openInputStream(uri)?.use { raw ->
          ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zis ->
            val buf = ByteArray(32 * 1024)
            var entry = zis.nextEntry
            while (entry != null) {
              if (!entry.isDirectory && isImageEntry(entry.name)) {
                val outFile = resolveConfinedEntryFile(dir, entry.name)
                if (outFile != null) {
                  val diskName = outFile.name
                  val tmpFile = File(dir, "$diskName.part")
                  var entryBytes = 0L
                  var exceededCap = false
                  FileOutputStream(tmpFile).use { fos ->
                    var r = zis.read(buf)
                    while (r != -1) {
                      entryBytes += r
                      if (entryBytes > MAX_ARCHIVE_ENTRY_BYTES) {
                        exceededCap = true
                        break
                      }
                      fos.write(buf, 0, r)
                      r = zis.read(buf)
                    }
                  }
                  if (exceededCap || entryBytes <= 0L) {
                    tmpFile.delete()
                  } else {
                    if (outFile.exists()) outFile.delete()
                    tmpFile.renameTo(outFile)
                    collectedNames.add(entry.name)
                    if (indexBoundsFromFile(chapterId, entry.name, outFile) && collectedNames.size % 4 == 0) {
                      _ratioVersion.value++
                    }
                    session.entryFiles[entry.name] = outFile
                    session.entryFiles[diskName] = outFile
                    session.entrySignals[entry.name]?.complete(outFile)
                    session.entrySignals[diskName]?.complete(outFile)
                  }
                }
              }
              zis.closeEntry()
              entry = zis.nextEntry
            }
          }
        }
        val sorted = collectedNames.distinct().sortedWith(::naturalCompare)
        if (sorted.isNotEmpty()) {
          File(dir, ENTRIES_FILE_NAME).writeText(sorted.joinToString("\n"))
          doneMarker.createNewFile()
          dir.setLastModified(System.currentTimeMillis())
        }
        session.sortedEntries.complete(sorted)
      } catch (ce: CancellationException) {
        session.sortedEntries.cancel(ce)
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Single-pass CBZ extraction failed for $chapterId", t)
        if (!session.sortedEntries.isCompleted) {
          session.sortedEntries.complete(collectedNames.distinct().sortedWith(::naturalCompare))
        }
      } finally {
        session.entrySignals.values.forEach { if (!it.isCompleted) it.complete(null) }
        if (!session.sortedEntries.isCompleted) {
          session.sortedEntries.complete(emptyList())
        }
        session.completed.complete(Unit)
      }
    }
    return session
  }

  private fun startSinglePassCbrExtraction(chapterId: String, uri: Uri): ExtractionSession {
    activeExtractions[chapterId]?.let { existing ->
      if (!existing.completed.isCompleted || File(existing.dir, ".complete").exists()) {
        return existing
      }
    }

    val dir = chapterCacheDir(chapterId).apply { mkdirs() }
    val session = ExtractionSession(dir = dir)
    val prev = activeExtractions.putIfAbsent(chapterId, session)
    if (prev != null && (!prev.completed.isCompleted || File(prev.dir, ".complete").exists())) {
      return prev
    }
    activeExtractions[chapterId] = session

    prefetchScope.launch {
      val collectedNames = mutableListOf<String>()
      var tempArchiveCopy: File? = null
      try {
        evictOldChapterDirsLocked(keepDirName = dir.name)
        val cached = readCachedEntriesIfComplete(dir)
        if (cached != null) {
          dir.setLastModified(System.currentTimeMillis())
          session.sortedEntries.complete(cached)
          return@launch
        }

        val sourceFile =
          if (uri.scheme == "file" && uri.path != null && File(uri.path!!).exists()) {
            File(uri.path!!)
          } else {
            val spool = File(dir, "spool_archive.cbr.part")
            tempArchiveCopy = spool
            context.contentResolver.openInputStream(uri)?.use { input ->
              FileOutputStream(spool).use { output -> input.copyTo(output, 64 * 1024) }
            }
            spool
          }

        if (sourceFile.exists() && sourceFile.length() > 0) {
          RandomAccessFile(sourceFile, "r").use { raf ->
            RandomAccessFileInStream(raf).use { inStream ->
              SevenZip.openInArchive(null, inStream).use { archive ->
                val count = archive.numberOfItems
                val itemNames = arrayOfNulls<String>(count)
                val extractIndices = mutableListOf<Int>()
                for (i in 0 until count) {
                  val isFolder = archive.getProperty(i, PropID.IS_FOLDER) as? Boolean ?: false
                  val path = (archive.getProperty(i, PropID.PATH) as? String)?.trim()
                  if (!isFolder && !path.isNullOrBlank() && isImageEntry(path)) {
                    itemNames[i] = path
                    collectedNames.add(path)
                    extractIndices.add(i)
                  }
                }
                val sorted = collectedNames.distinct().sortedWith(::naturalCompare)
                session.sortedEntries.complete(sorted)

                if (extractIndices.isNotEmpty()) {
                  val outStreams = HashMap<Int, FileOutputStream>()
                  val tmpFiles = HashMap<Int, File>()
                  val finalFiles = HashMap<Int, File>()
                  archive.extract(
                    extractIndices.toIntArray(),
                    false,
                    object : IArchiveExtractCallback {
                      override fun getStream(index: Int, extractAskMode: ExtractAskMode?): ISequentialOutStream? {
                        if (extractAskMode != ExtractAskMode.EXTRACT) return null
                        val entryName = itemNames.getOrNull(index) ?: return null
                        val outFile = resolveConfinedEntryFile(dir, entryName) ?: return null
                        val diskName = outFile.name
                        val tmpFile = File(dir, "$diskName.part")
                        tmpFiles[index] = tmpFile
                        finalFiles[index] = outFile
                        val fos = FileOutputStream(tmpFile)
                        outStreams[index] = fos
                        var written = 0L
                        return ISequentialOutStream { data ->
                          if (data != null && data.isNotEmpty()) {
                            written += data.size
                            if (written > MAX_ARCHIVE_ENTRY_BYTES) {
                              throw IllegalStateException("Archive entry exceeds max safe size")
                            }
                            fos.write(data)
                          }
                          data?.size ?: 0
                        }
                      }

                      override fun prepareOperation(extractAskMode: ExtractAskMode?) = Unit

                      override fun setOperationResult(extractOperationResult: ExtractOperationResult?) {
                        val doneIndices = outStreams.keys.toList()
                        doneIndices.forEach { idx ->
                          try {
                            outStreams.remove(idx)?.close()
                          } catch (_: Exception) {
                          }
                          val tmp = tmpFiles.remove(idx)
                          val outFile = finalFiles.remove(idx)
                          val entryName = itemNames.getOrNull(idx)
                          if (tmp != null && outFile != null && entryName != null) {
                            if (extractOperationResult == ExtractOperationResult.OK && tmp.exists() && tmp.length() > 0) {
                              if (outFile.exists()) outFile.delete()
                              tmp.renameTo(outFile)
                              val diskName = outFile.name
                              if (indexBoundsFromFile(chapterId, entryName, outFile) && session.entryFiles.size % 4 == 0) {
                                _ratioVersion.value++
                              }
                              session.entryFiles[entryName] = outFile
                              session.entryFiles[diskName] = outFile
                              session.entrySignals[entryName]?.complete(outFile)
                              session.entrySignals[diskName]?.complete(outFile)
                            } else {
                              tmp.delete()
                            }
                          }
                        }
                      }

                      override fun setTotal(total: Long) = Unit
                      override fun setCompleted(complete: Long) = Unit
                    },
                  )
                }

                if (sorted.isNotEmpty()) {
                  File(dir, ENTRIES_FILE_NAME).writeText(sorted.joinToString("\n"))
                  File(dir, ".complete").createNewFile()
                  dir.setLastModified(System.currentTimeMillis())
                }
              }
            }
          }
        }
      } catch (ce: CancellationException) {
        session.sortedEntries.cancel(ce)
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Single-pass CBR extraction failed for $chapterId", t)
        if (!session.sortedEntries.isCompleted) {
          session.sortedEntries.complete(collectedNames.distinct().sortedWith(::naturalCompare))
        }
      } finally {
        try {
          tempArchiveCopy?.delete()
        } catch (_: Exception) {
        }
        session.entrySignals.values.forEach { if (!it.isCompleted) it.complete(null) }
        if (!session.sortedEntries.isCompleted) {
          session.sortedEntries.complete(emptyList())
        }
        session.completed.complete(Unit)
      }
    }
    return session
  }

  private suspend fun awaitExtractedFile(
    chapterId: String,
    uri: Uri,
    entryName: String,
    forceCbr: Boolean = false,
  ): File? {
    val dir = chapterCacheDir(chapterId)
    val direct = resolveConfinedEntryFile(dir, entryName)
    val diskName = direct?.name ?: return null
    if (direct.exists() && direct.length() > 0 && !File(dir, "$diskName.part").exists()) {
      return direct
    }

    val session =
      if (forceCbr) startSinglePassCbrExtraction(chapterId, uri)
      else startSinglePassExtraction(chapterId, uri)
    session.entryFiles[entryName]?.let { return it }
    session.entryFiles[diskName]?.let { return it }
    if (session.completed.isCompleted) {
      return if (direct.exists()) direct else null
    }
    val signal = session.entrySignals.getOrPut(entryName) { CompletableDeferred() }
    session.entryFiles[entryName]?.let { return it }
    if (session.completed.isCompleted) {
      return if (direct.exists()) direct else null
    }
    return signal.await() ?: if (direct.exists()) direct else null
  }

  private fun evictOldChapterDirsLocked(keepDirName: String) {
    synchronized(diskLock) {
      try {
        val activeDirNames =
          activeExtractions.values
            .filter { !it.completed.isCompleted }
            .map { it.dir.name }
            .toSet()
        val dirs =
          cacheRoot.listFiles()
            ?.filter { it.isDirectory && it.name != keepDirName && it.name !in activeDirNames }
            ?.sortedByDescending { it.lastModified() }
            ?: return

        var runningBytes =
          File(cacheRoot, keepDirName).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        dirs.forEachIndexed { idx, dir ->
          val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
          if (idx >= MAX_CACHED_OTHER_CHAPTERS || runningBytes + size > MAX_DISK_CACHE_BYTES) {
            dir.deleteRecursively()
          } else {
            runningBytes += size
          }
        }
      } catch (_: Exception) {
      }
    }
  }

  private fun chapterCacheDir(chapterId: String): File {
    val digest = MessageDigest.getInstance("SHA-1").digest(chapterId.toByteArray())
    val hex = digest.take(10).joinToString("") { "%02x".format(it) }
    return File(cacheRoot, hex)
  }

  private fun diskFileName(entryName: String): String {
    var normalized =
      entryName
        .replace('\\', '/')
        .split('/')
        .filter { it.isNotBlank() && it != "." && it != ".." }
        .joinToString("_")
        .trimStart('.')
    while (".." in normalized) {
      normalized = normalized.replace("..", "_")
    }
    normalized = normalized.trimStart('.').trim()
    if (normalized.isEmpty() ||
      normalized == ".complete" ||
      normalized == ".zip_complete" ||
      normalized == ENTRIES_FILE_NAME ||
      normalized == RATIOS_FILE_NAME ||
      normalized == ZIP_CACHE_FILE_NAME ||
      normalized == PDF_CACHE_FILE_NAME
    ) {
      return "page_${Integer.toHexString(entryName.hashCode())}.jpg"
    }
    return normalized
  }

  private fun resolveConfinedEntryFile(dir: File, entryName: String): File? {
    val safeName = diskFileName(entryName)
    if (safeName.startsWith(".")) return null
    val candidate = File(dir, safeName)
    val basePath = dir.canonicalPath
    val targetPath = candidate.canonicalPath
    if (!targetPath.startsWith(basePath + File.separator)) return null
    return candidate
  }

  private fun readBoundedEntryStream(input: InputStream, maxBytes: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
      val r = input.read(buf)
      if (r == -1) break
      total += r
      if (total > maxBytes) return null
      out.write(buf, 0, r)
    }
    return out.toByteArray()
  }

  private fun loadPersistedAspectRatios(chapterId: String, dir: File) {
    val ratiosFile = File(dir, RATIOS_FILE_NAME)
    if (!ratiosFile.exists()) return
    try {
      val obj = JSONObject(ratiosFile.readText())
      val keys = obj.keys()
      while (keys.hasNext()) {
        val entryName = keys.next()
        val ratio = obj.optDouble(entryName, Double.NaN)
        if (!ratio.isNaN() && ratio > 0.0) {
          aspectRatios.putIfAbsent("$chapterId::$entryName", ratio.toFloat())
        }
      }
    } catch (_: Throwable) {
    }
  }

  private fun flushDirtyAspectRatiosIfNeeded(chapterId: String) {
    if (!dirtyRatioChapters.contains(chapterId)) return
    val prefix = "$chapterId::"
    val count = aspectRatios.keys.count { it.startsWith(prefix) }
    if (count % 5 == 0) {
      persistAspectRatios(chapterId, chapterCacheDir(chapterId))
    }
  }

  private fun persistAspectRatios(chapterId: String, dir: File) {
    if (!dirtyRatioChapters.remove(chapterId)) return
    try {
      dir.mkdirs()
      val obj = JSONObject()
      val prefix = "$chapterId::"
      aspectRatios.entries.forEach { (k, v) ->
        if (k.startsWith(prefix)) {
          obj.put(k.removePrefix(prefix), v.toDouble())
        }
      }
      if (obj.length() > 0) {
        File(dir, RATIOS_FILE_NAME).writeText(obj.toString())
      }
    } catch (_: Throwable) {
    }
  }

  private fun indexBoundsFromFile(chapterId: String, entryName: String, file: File): Boolean {
    val key = memoryKey(chapterId, entryName)
    if (aspectRatios.containsKey(key)) return false
    return try {
      val opts =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
          inTempStorage = tempDecodeStorage.get()
        }
      BitmapFactory.decodeFile(file.absolutePath, opts)
      if (opts.outWidth > 0 && opts.outHeight > 0) {
        aspectRatios[key] = (opts.outWidth.toFloat() / opts.outHeight.toFloat()).coerceIn(0.04f, 10f)
        dirtyRatioChapters.add(chapterId)
        true
      } else {
        false
      }
    } catch (_: Throwable) {
      false
    }
  }

  private fun indexBoundsFromZipSession(chapterId: String, session: ZipSession, entryName: String): Boolean {
    val key = memoryKey(chapterId, entryName)
    if (aspectRatios.containsKey(key)) return false
    val entry = session.entryMap[entryName] ?: return false
    return try {
      val opts =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
          inTempStorage = tempDecodeStorage.get()
        }
      synchronized(session.zipFile) {
        session.zipFile.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, opts) }
      }
      if (opts.outWidth > 0 && opts.outHeight > 0) {
        aspectRatios[key] = (opts.outWidth.toFloat() / opts.outHeight.toFloat()).coerceIn(0.04f, 10f)
        dirtyRatioChapters.add(chapterId)
        true
      } else {
        false
      }
    } catch (_: Throwable) {
      false
    }
  }

  // ---------------- High-Quality, GPU-Safe, Pooled Bitmap Decoding ----------------

  private fun decodeFromFile(
    file: File,
    targetWidthPx: Int,
    chapterId: String,
    cacheKey: String,
  ): List<PageSlice>? {
    val boundsOpts =
      BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        inTempStorage = tempDecodeStorage.get()
      }
    BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
    val decodeOpts = buildDecodeOptions(boundsOpts, targetWidthPx, chapterId, cacheKey) ?: return null

    val sample = decodeOpts.inSampleSize.coerceAtLeast(1)
    val expectedOutW = (boundsOpts.outWidth / sample).coerceAtLeast(1)
    val expectedOutH = (boundsOpts.outHeight / sample).coerceAtLeast(1)
    if (expectedOutH > MAX_SLICE_HEIGHT) {
      val regionSlices =
        decodeRegions(
          openDecoder = { newRegionDecoder(file.absolutePath) },
          srcW = boundsOpts.outWidth,
          srcH = boundsOpts.outHeight,
          decodeOpts = decodeOpts,
        )
      if (!regionSlices.isNullOrEmpty()) return regionSlices
    }

    val full =
      decodeWithInBitmapPool(decodeOpts, expectedOutW, expectedOutH) { opts ->
        BitmapFactory.decodeFile(file.absolutePath, opts)
      } ?: return null
    return sliceBitmapIfTall(full)
  }

  private fun decodeFromZipSession(
    chapterId: String,
    zipFile: File,
    entryName: String,
    targetWidthPx: Int,
    cacheKey: String,
  ): List<PageSlice>? {
    val session = getOrOpenZipSession(chapterId, zipFile) ?: return null
    val entry = session.entryMap[entryName] ?: return null
    if (entry.size > MAX_ARCHIVE_ENTRY_BYTES) return null

    // Read entry bytes once inside synchronized(zipFile) so bounds + decode/region require zero extra archive seeks
    val entryBytes =
      try {
        synchronized(session.zipFile) {
          session.zipFile.getInputStream(entry).use { readBoundedEntryStream(it, MAX_ARCHIVE_ENTRY_BYTES) }
        }
      } catch (_: Throwable) {
        null
      } ?: return null

    return decodeFromBytes(entryBytes, targetWidthPx, chapterId, cacheKey)
  }

  private fun decodeFromBytes(
    bytes: ByteArray,
    targetWidthPx: Int,
    chapterId: String,
    cacheKey: String,
  ): List<PageSlice>? {
    val boundsOpts =
      BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        inTempStorage = tempDecodeStorage.get()
      }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
    val decodeOpts = buildDecodeOptions(boundsOpts, targetWidthPx, chapterId, cacheKey) ?: return null

    val sample = decodeOpts.inSampleSize.coerceAtLeast(1)
    val expectedOutW = (boundsOpts.outWidth / sample).coerceAtLeast(1)
    val expectedOutH = (boundsOpts.outHeight / sample).coerceAtLeast(1)
    if (expectedOutH > MAX_SLICE_HEIGHT) {
      val regionSlices =
        decodeRegions(
          openDecoder = { newRegionDecoder(bytes) },
          srcW = boundsOpts.outWidth,
          srcH = boundsOpts.outHeight,
          decodeOpts = decodeOpts,
        )
      if (!regionSlices.isNullOrEmpty()) return regionSlices
    }

    val full =
      decodeWithInBitmapPool(decodeOpts, expectedOutW, expectedOutH) { opts ->
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
      } ?: return null
    return sliceBitmapIfTall(full)
  }

  private inline fun decodeWithInBitmapPool(
    baseOpts: BitmapFactory.Options,
    @Suppress("UNUSED_PARAMETER") expectedW: Int,
    @Suppress("UNUSED_PARAMETER") expectedH: Int,
    decodeCall: (BitmapFactory.Options) -> Bitmap?,
  ): Bitmap? {
    // Always decode into a fresh immutable Bitmap so Compose/RenderThread never reads mutated/aliased buffers
    baseOpts.inBitmap = null
    baseOpts.inMutable = false
    baseOpts.inScaled = false
    baseOpts.inDensity = 0
    baseOpts.inTargetDensity = 0
    return decodeCall(baseOpts)
  }

  @Suppress("DEPRECATION")
  private fun newRegionDecoder(path: String): BitmapRegionDecoder? =
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BitmapRegionDecoder.newInstance(path)
      } else {
        BitmapRegionDecoder.newInstance(path, false)
      }
    } catch (_: Throwable) {
      null
    }

  @Suppress("DEPRECATION")
  private fun newRegionDecoder(bytes: ByteArray): BitmapRegionDecoder? =
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
      } else {
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
      }
    } catch (_: Throwable) {
      null
    }

  private fun decodeRegions(
    openDecoder: () -> BitmapRegionDecoder?,
    srcW: Int,
    srcH: Int,
    decodeOpts: BitmapFactory.Options,
  ): List<PageSlice>? {
    val decoder = openDecoder() ?: return null
    val slices = mutableListOf<PageSlice>()
    return try {
      val sample = decodeOpts.inSampleSize.coerceAtLeast(1)
      val srcSliceH = MAX_SLICE_HEIGHT * sample
      var top = 0
      while (top < srcH) {
        val bottom = minOf(srcH, top + srcSliceH)
        val rect = Rect(0, top, srcW, bottom)
        val regionOpts =
          BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = decodeOpts.inPreferredConfig
            inMutable = true
            inTempStorage = tempDecodeStorage.get()
          }
        val expectedRegionW = (rect.width() / sample).coerceAtLeast(1)
        val expectedRegionH = (rect.height() / sample).coerceAtLeast(1)
        val bmp = decodeWithInBitmapPool(regionOpts, expectedRegionW, expectedRegionH) { opts ->
          decoder.decodeRegion(rect, opts)
        }
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) {
          slices.forEach { it.bitmap.recycle() }
          return null
        }
        bmp.prepareToDraw()
        val imgBmp = bmp.asImageBitmap()
        val painter = BitmapPainter(imgBmp, filterQuality = FilterQuality.Low)
        val ratio = (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.04f, 20f)
        slices.add(PageSlice(bitmap = bmp, imageBitmap = imgBmp, painter = painter, aspectRatio = ratio))
        top = bottom
      }
      slices
    } catch (_: Throwable) {
      slices.forEach {
        try {
          it.bitmap.recycle()
        } catch (_: Throwable) {
        }
      }
      null
    } finally {
      try {
        decoder.recycle()
      } catch (_: Throwable) {
      }
    }
  }

  private fun sliceBitmapIfTall(full: Bitmap): List<PageSlice> {
    if (full.height <= MAX_SLICE_HEIGHT || full.width <= 0) {
      full.prepareToDraw()
      val imgBmp = full.asImageBitmap()
      val painter = BitmapPainter(imgBmp, filterQuality = FilterQuality.Low)
      val ratio = (full.width.toFloat() / full.height.coerceAtLeast(1).toFloat()).coerceIn(0.04f, 20f)
      return listOf(PageSlice(bitmap = full, imageBitmap = imgBmp, painter = painter, aspectRatio = ratio))
    }

    val slices = mutableListOf<PageSlice>()
    try {
      var top = 0
      while (top < full.height) {
        val h = minOf(MAX_SLICE_HEIGHT, full.height - top)
        val chunk = Bitmap.createBitmap(full, 0, top, full.width, h)
        chunk.prepareToDraw()
        val imgBmp = chunk.asImageBitmap()
        val painter = BitmapPainter(imgBmp, filterQuality = FilterQuality.Low)
        val ratio = (chunk.width.toFloat() / chunk.height.coerceAtLeast(1).toFloat()).coerceIn(0.04f, 20f)
        slices.add(PageSlice(bitmap = chunk, imageBitmap = imgBmp, painter = painter, aspectRatio = ratio))
        top += h
      }
      full.recycle()
      return slices
    } catch (_: Throwable) {
      slices.forEach {
        try {
          it.bitmap.recycle()
        } catch (_: Throwable) {
        }
      }
      full.prepareToDraw()
      val imgBmp = full.asImageBitmap()
      val painter = BitmapPainter(imgBmp, filterQuality = FilterQuality.Low)
      val ratio = (full.width.toFloat() / full.height.coerceAtLeast(1).toFloat()).coerceIn(0.04f, 20f)
      return listOf(PageSlice(bitmap = full, imageBitmap = imgBmp, painter = painter, aspectRatio = ratio))
    }
  }

  private fun buildDecodeOptions(
    boundsOpts: BitmapFactory.Options,
    targetWidthPx: Int,
    chapterId: String,
    cacheKey: String,
  ): BitmapFactory.Options? {
    val w = boundsOpts.outWidth
    val h = boundsOpts.outHeight
    if (w <= 0 || h <= 0) return null

    aspectRatios[cacheKey] = (w.toFloat() / h.toFloat()).coerceIn(0.04f, 10f)
    dirtyRatioChapters.add(chapterId)

    val sample = computeSampleSize(w, h, targetWidthPx, MAX_DECODE_PIXELS)
    return BitmapFactory.Options().apply {
      inSampleSize = sample
      inScaled = false
      inDensity = 0
      inTargetDensity = 0
      inPreferredConfig = Bitmap.Config.RGB_565
      inTempStorage = tempDecodeStorage.get()
    }
  }

  companion object {
    private const val ENTRIES_FILE_NAME = ".entries.txt"
    private const val RATIOS_FILE_NAME = ".aspect_ratios.json"
    private const val ZIP_CACHE_FILE_NAME = "archive.cbz"
    private const val PDF_CACHE_FILE_NAME = "document.pdf"
    private const val MAX_CACHED_OTHER_CHAPTERS = 5
    private const val MAX_OPEN_ARCHIVES = 2
    private const val MAX_DISK_CACHE_BYTES = 180L * 1024L * 1024L
    private const val MAX_ARCHIVE_ENTRY_BYTES = 40L * 1024L * 1024L
    private const val MAX_POOL_COUNT = 6
    private const val MAX_POOL_BYTES = 24L * 1024L * 1024L
    private const val MAX_SINGLE_POOL_BITMAP_BYTES = 8L * 1024L * 1024L
    const val PREFETCH_BEHIND = 3
    const val PREFETCH_AHEAD = 6
    const val CANCEL_BACK_MARGIN = 4
    const val CANCEL_FORWARD_MARGIN = 8
    const val MAX_DECODE_PIXELS = 24_000_000L
    const val MAX_SLICE_HEIGHT = 1280

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
    private val NATURAL_TOKEN_REGEX = Regex("\\d+|\\D+")

    fun computeSampleSize(
      width: Int,
      height: Int,
      targetWidthPx: Int,
      maxDecodePixels: Long = MAX_DECODE_PIXELS,
    ): Int {
      if (width <= 0 || height <= 0) return 1
      val clampedTargetW = targetWidthPx.coerceIn(720, 2160)
      var sample = 1
      while ((width / (sample * 2)) >= clampedTargetW) {
        sample *= 2
      }
      while (((width / sample).toLong() * (height / sample).toLong()) > maxDecodePixels && sample < 16) {
        sample *= 2
      }
      return sample
    }

    fun isImageEntry(name: String): Boolean {
      val ext = name.substringAfterLast('.', "").lowercase()
      return ext in IMAGE_EXTS || StorageManager.isPdfPageEntry(name) || '.' !in name
    }

    fun naturalCompare(a: String, b: String): Int {
      val tokensA = NATURAL_TOKEN_REGEX.findAll(a).map { it.value }.toList()
      val tokensB = NATURAL_TOKEN_REGEX.findAll(b).map { it.value }.toList()
      val count = minOf(tokensA.size, tokensB.size)
      for (i in 0 until count) {
        val ta = tokensA[i]
        val tb = tokensB[i]
        val na = ta.toLongOrNull()
        val nb = tb.toLongOrNull()
        val cmp =
          if (na != null && nb != null) {
            na.compareTo(nb)
          } else {
            ta.compareTo(tb, ignoreCase = true)
          }
        if (cmp != 0) return cmp
      }
      return tokensA.size.compareTo(tokensB.size)
    }
  }
}
