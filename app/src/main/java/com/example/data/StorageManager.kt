package com.example.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Stable
import com.example.model.DownloadedChapter
import com.example.scraper.MangaUtils
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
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
class StorageManager(private val context: Context) {

  data class SaveResult(val success: Boolean, val uriString: String? = null, val error: String? = null)

  data class ExistingChapterMatch(val fileName: String, val pageCount: Int)

  private val pageCountCache = ConcurrentHashMap<String, Int>()
  @Volatile private var pageCacheLoaded = false
  private val pageCacheFile by lazy { File(context.filesDir, "cbz_page_counts.json") }

  suspend fun checkExistingChapterPages(
    seriesName: String,
    chapterName: String,
    treeUriString: String?,
  ): Int = findExistingChapterConflict(seriesName, chapterName, treeUriString)?.pageCount ?: 0

  suspend fun findExistingChapterConflict(
    seriesName: String,
    chapterName: String,
    treeUriString: String?,
  ): ExistingChapterMatch? =
    withContext(Dispatchers.IO) {
      val safeSeries = MangaUtils.sanitizeFilename(seriesName)
      val safeChapter = MangaUtils.sanitizeFilename(chapterName)
      val candidateNames = listOf("$safeChapter.cbz", "$safeChapter.cbr", "$safeChapter.pdf")

      if (!treeUriString.isNullOrBlank()) {
        val treeUri = Uri.parse(treeUriString)
        val rootId =
          try {
            DocumentsContract.getTreeDocumentId(treeUri)
          } catch (_: Exception) {
            null
          }
        if (rootId != null) {
          val seriesPair = findSafChildIgnoreCase(treeUri, rootId, safeSeries, wantDir = true)
          if (seriesPair != null) {
            for (candidate in candidateNames) {
              val filePair = findSafChildIgnoreCase(treeUri, seriesPair.first, candidate, wantDir = false)
              if (filePair != null) {
                val pages = countArchivePagesDirect(filePair.second, null, resolveArchiveFormat(filePair.second, candidate))
                return@withContext ExistingChapterMatch(fileName = candidate, pageCount = pages)
              }
            }
          }
        }
        return@withContext null
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        for (candidate in candidateNames) {
          val existingUri = findMediaStoreChapterUri(safeSeries, candidate)
          if (existingUri != null) {
            val pages = countArchivePagesDirect(existingUri, null, resolveArchiveFormat(existingUri, candidate))
            return@withContext ExistingChapterMatch(fileName = candidate, pageCount = pages)
          }
        }
      }

      val seriesDir = File(legacyBaseDir(), safeSeries)
      if (seriesDir.exists() && seriesDir.isDirectory) {
        for (candidate in candidateNames) {
          val file = File(seriesDir, candidate)
          if (file.exists()) {
            val uri = Uri.fromFile(file)
            val pages = countArchivePagesDirect(uri, file, resolveArchiveFormat(uri, candidate))
            return@withContext ExistingChapterMatch(fileName = candidate, pageCount = pages)
          }
        }
      }
      null
    }

  data class SpooledArchiveFile(
    val ext: String,
    val file: File,
    val sizeBytes: Long,
    val crc32: Long,
  )

  fun scrapeSpoolDir(): File = File(context.cacheDir, "scrape_spool").apply { mkdirs() }

  fun pruneOrphanedScrapeSpools() {
    try {
      val root = File(context.cacheDir, "scrape_spool")
      if (!root.exists() || !root.isDirectory) return
      root.listFiles()?.forEach { child ->
        try {
          child.deleteRecursively()
        } catch (_: Throwable) {
        }
      }
    } catch (_: Throwable) {
    }
  }

  suspend fun saveChapterCbz(
    seriesName: String,
    chapterName: String,
    orderedImages: List<Pair<String, ByteArray>>,
    treeUriString: String?,
  ): SaveResult =
    saveChapterWithWriter(seriesName, chapterName, orderedImages.isEmpty(), treeUriString) { out ->
      writeZipStored(out, orderedImages)
    }

  suspend fun saveChapterCbzFromFiles(
    seriesName: String,
    chapterName: String,
    orderedFiles: List<Pair<String, File>>,
    treeUriString: String?,
  ): SaveResult =
    saveChapterWithWriter(seriesName, chapterName, orderedFiles.isEmpty(), treeUriString) { out ->
      writeZipStoredFromFiles(out, orderedFiles)
    }

  suspend fun saveChapterCbzFromSpooled(
    seriesName: String,
    chapterName: String,
    orderedEntries: List<SpooledArchiveFile>,
    treeUriString: String?,
  ): SaveResult =
    saveChapterWithWriter(seriesName, chapterName, orderedEntries.isEmpty(), treeUriString) { out ->
      writeZipStoredFromSpooled(out, orderedEntries)
    }

  private suspend fun saveChapterWithWriter(
    seriesName: String,
    chapterName: String,
    isEmpty: Boolean,
    treeUriString: String?,
    writer: (OutputStream) -> Unit,
  ): SaveResult =
    withContext(Dispatchers.IO) {
      if (isEmpty) {
        return@withContext SaveResult(false, error = "No images to write")
      }
      val safeSeries = MangaUtils.sanitizeFilename(seriesName)
      val safeChapter = MangaUtils.sanitizeFilename(chapterName)
      val fileName = "$safeChapter.cbz"

      return@withContext try {
        if (!treeUriString.isNullOrBlank()) {
          saveToSaf(Uri.parse(treeUriString), safeSeries, fileName, writer)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val mediaResult = saveToMediaStore(safeSeries, fileName, writer)
          if (mediaResult.success) mediaResult else saveToLegacyDir(safeSeries, fileName, writer)
        } else {
          saveToLegacyDir(safeSeries, fileName, writer)
        }
      } catch (e: Throwable) {
        AppDiagnostics.record("ERROR", "Primary CBZ save failed for $fileName, falling back to app dir", e)
        try {
          saveToLegacyDir(safeSeries, fileName, writer)
        } catch (fallbackEx: Throwable) {
          SaveResult(false, error = fallbackEx.message ?: e.message ?: "Failed to write CBZ")
        }
      }
    }

  suspend fun saveExportedLog(
    fileName: String,
    content: String,
    treeUriString: String?,
  ): SaveResult =
    withContext(Dispatchers.IO) {
      val safeName = MangaUtils.sanitizeFilename(fileName)
      val payload = content.toByteArray(Charsets.UTF_8)
      val writer: (OutputStream) -> Unit = { out ->
        out.write(payload)
        out.flush()
      }
      return@withContext try {
        if (!treeUriString.isNullOrBlank()) {
          saveToSaf(
            treeUri = Uri.parse(treeUriString),
            seriesName = EXPORT_APPLICATION_FOLDER,
            fileName = safeName,
            writer = writer,
            mimeType = "text/plain",
          )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val mediaResult =
            saveToMediaStore(
              seriesName = EXPORT_APPLICATION_FOLDER,
              fileName = safeName,
              writer = writer,
              mimeType = "text/plain",
            )
          if (mediaResult.success) mediaResult
          else saveToLegacyDir(EXPORT_APPLICATION_FOLDER, safeName, writer)
        } else {
          saveToLegacyDir(EXPORT_APPLICATION_FOLDER, safeName, writer)
        }
      } catch (e: Throwable) {
        AppDiagnostics.record("ERROR", "Failed to export logs to $EXPORT_APPLICATION_FOLDER/$safeName", e)
        try {
          saveToLegacyDir(EXPORT_APPLICATION_FOLDER, safeName, writer)
        } catch (fallbackEx: Throwable) {
          SaveResult(false, error = fallbackEx.message ?: e.message ?: "Failed to export logs")
        }
      }
    }

  suspend fun saveExportedApk(treeUriString: String?): SaveResult =
    withContext(Dispatchers.IO) {
      val sourceDir = context.applicationInfo.sourceDir
      val apkFile = if (!sourceDir.isNullOrBlank()) File(sourceDir) else null
      if (apkFile == null || !apkFile.exists() || !apkFile.canRead()) {
        return@withContext SaveResult(false, error = "Cannot read installed APK from $sourceDir")
      }
      val fileName = "ComicHub.apk"
      val writer: (OutputStream) -> Unit = { out ->
        FileInputStream(apkFile).use { input -> input.copyTo(out, 64 * 1024) }
        out.flush()
      }
      return@withContext try {
        if (!treeUriString.isNullOrBlank()) {
          saveToSaf(
            treeUri = Uri.parse(treeUriString),
            seriesName = EXPORT_APPLICATION_FOLDER,
            fileName = fileName,
            writer = writer,
            mimeType = "application/vnd.android.package-archive",
          )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val mediaResult =
            saveToMediaStore(
              seriesName = EXPORT_APPLICATION_FOLDER,
              fileName = fileName,
              writer = writer,
              mimeType = "application/vnd.android.package-archive",
            )
          if (mediaResult.success) mediaResult
          else saveToLegacyDir(EXPORT_APPLICATION_FOLDER, fileName, writer)
        } else {
          saveToLegacyDir(EXPORT_APPLICATION_FOLDER, fileName, writer)
        }
      } catch (e: Throwable) {
        AppDiagnostics.record("ERROR", "Failed to export APK to $EXPORT_APPLICATION_FOLDER/$fileName", e)
        try {
          saveToLegacyDir(EXPORT_APPLICATION_FOLDER, fileName, writer)
        } catch (fallbackEx: Throwable) {
          SaveResult(false, error = fallbackEx.message ?: e.message ?: "Failed to export APK")
        }
      }
    }

  data class FolderScanLog(
    val sourceLabel: String,
    val uriOrPath: String,
    val hasReadPermission: Boolean = true,
    val directoriesVisited: Int = 0,
    val cbzFound: Int = 0,
    val nonCbzSkipped: Int = 0,
    val sampleSkippedNames: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
  ) {
    fun formatLine(): String {
      val permNote = if (hasReadPermission) "" else " [NO_PERSISTED_PERM]"
      val errNote = if (errors.isNotEmpty()) " | ERR: ${errors.joinToString("; ")}" else ""
      val skippedNote =
        if (nonCbzSkipped > 0) {
          val samples =
            if (sampleSkippedNames.isNotEmpty()) " (${sampleSkippedNames.joinToString(", ")})"
            else ""
          ", skipped $nonCbzSkipped other$samples"
        } else {
          ""
        }
      return "$sourceLabel$permNote: visited $directoriesVisited folder(s), found $cbzFound comic(s)$skippedNote$errNote"
    }
  }

  data class LibraryScanResult(
    val chapters: List<DownloadedChapter>,
    val sourceLogs: List<FolderScanLog>,
    val duplicatesMerged: Int,
  )

  suspend fun listDownloadedChapters(treeUriString: String?): List<DownloadedChapter> =
    listDownloadedChapters(listOfNotNull(treeUriString), emptySet())

  suspend fun listDownloadedChapters(
    treeUriStrings: Collection<String>,
    importedCbzUris: Collection<String> = emptySet(),
  ): List<DownloadedChapter> =
    listDownloadedChaptersWithReport(treeUriStrings, importedCbzUris).chapters

  suspend fun listDownloadedChaptersWithReport(
    treeUriStrings: Collection<String>,
    importedCbzUris: Collection<String> = emptySet(),
  ): LibraryScanResult =
    withContext(Dispatchers.IO) {
      ensurePageCacheLoaded()
      val safResults = mutableListOf<DownloadedChapter>()
      val mediaAndLegacyResults = mutableListOf<DownloadedChapter>()
      val scanLogs = mutableListOf<FolderScanLog>()

      val persistedReadUris =
        try {
          context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
        } catch (_: Exception) {
          emptySet()
        }

      treeUriStrings
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .forEach { rawUri ->
          val parsed = Uri.parse(rawUri)
          val label = resolveSafDisplayName(parsed)
          val hasPerm = rawUri in persistedReadUris
          val errors = mutableListOf<String>()
          val skippedSamples = mutableListOf<String>()
          val stats = SafScanStats(skippedSamples = skippedSamples, errors = errors)
          val beforeCount = safResults.size
          try {
            listFromSaf(parsed, label, safResults, stats)
          } catch (t: Throwable) {
            errors.add("${t.javaClass.simpleName}: ${t.message ?: "scan failed"}")
          }
          val foundHere = safResults.size - beforeCount
          scanLogs.add(
            FolderScanLog(
              sourceLabel = "SAF[$label]",
              uriOrPath = rawUri,
              hasReadPermission = hasPerm,
              directoriesVisited = stats.dirsVisited,
              cbzFound = foundHere,
              nonCbzSkipped = stats.nonCbzSkipped,
              sampleSkippedNames = skippedSamples.toList(),
              errors = errors.toList(),
            )
          )
        }

      if (importedCbzUris.isNotEmpty()) {
        val impErrors = mutableListOf<String>()
        val impSkipped = mutableListOf<String>()
        val beforeImp = safResults.size
        try {
          listFromImportedUris(importedCbzUris, safResults, impSkipped, impErrors)
        } catch (t: Throwable) {
          impErrors.add("${t.javaClass.simpleName}: ${t.message ?: "import scan failed"}")
        }
        scanLogs.add(
          FolderScanLog(
            sourceLabel = "Imported Files",
            uriOrPath = "${importedCbzUris.size} URI(s)",
            directoriesVisited = 0,
            cbzFound = safResults.size - beforeImp,
            nonCbzSkipped = impSkipped.size,
            sampleSkippedNames = impSkipped.take(6),
            errors = impErrors,
          )
        )
      }

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val mediaErrors = mutableListOf<String>()
        val beforeMedia = mediaAndLegacyResults.size
        try {
          listFromMediaStore(mediaAndLegacyResults)
        } catch (t: Throwable) {
          mediaErrors.add("${t.javaClass.simpleName}: ${t.message ?: "MediaStore error"}")
        }
        scanLogs.add(
          FolderScanLog(
            sourceLabel = "MediaStore Downloads",
            uriOrPath = Environment.DIRECTORY_DOWNLOADS,
            directoriesVisited = 1,
            cbzFound = mediaAndLegacyResults.size - beforeMedia,
            errors = mediaErrors,
          )
        )
      }

      val legacyErrors = mutableListOf<String>()
      val beforeLegacy = mediaAndLegacyResults.size
      val legacyStats = SafScanStats(skippedSamples = mutableListOf(), errors = legacyErrors)
      try {
        listFromLegacyDir(mediaAndLegacyResults, legacyStats)
      } catch (t: Throwable) {
        legacyErrors.add("${t.javaClass.simpleName}: ${t.message ?: "App dir error"}")
      }
      if (mediaAndLegacyResults.size - beforeLegacy > 0 || legacyErrors.isNotEmpty()) {
        scanLogs.add(
          FolderScanLog(
            sourceLabel = "App Downloads Dir",
            uriOrPath = legacyBaseDir().absolutePath,
            directoriesVisited = legacyStats.dirsVisited,
            cbzFound = mediaAndLegacyResults.size - beforeLegacy,
            nonCbzSkipped = legacyStats.nonCbzSkipped,
            sampleSkippedNames = legacyStats.skippedSamples.toList(),
            errors = legacyErrors,
          )
        )
      }

      // Deduplicate SAF/imported results by URI and by SAF DocumentId (so overlapping parent/child
      // trees don't duplicate, while distinct files with the same name & size in different folders stay!)
      val dedupedSaf = mutableListOf<DownloadedChapter>()
      val seenSafUris = HashSet<String>()
      val seenSafDocKeys = HashSet<String>()
      var duplicatesMerged = 0

      safResults.forEach { ch ->
        if (!seenSafUris.add(ch.uriString)) {
          duplicatesMerged++
          return@forEach
        }
        val docKey = safDocumentDedupKey(ch.uriString)
        if (docKey != null && !seenSafDocKeys.add(docKey)) {
          duplicatesMerged++
          return@forEach
        }
        dedupedSaf.add(ch)
      }

      val seenSafSignatures =
        dedupedSaf
          .filter { it.sizeBytes > 0L }
          .map { "${it.seriesName.lowercase(Locale.US)}::${it.fileName.lowercase(Locale.US)}::${it.sizeBytes}" }
          .toHashSet()

      val finalResults = ArrayList<DownloadedChapter>(dedupedSaf.size + mediaAndLegacyResults.size)
      finalResults.addAll(dedupedSaf)

      mediaAndLegacyResults.forEach { ch ->
        if (!seenSafUris.add(ch.uriString)) {
          duplicatesMerged++
          return@forEach
        }
        if (ch.sizeBytes > 0L) {
          val sig = "${ch.seriesName.lowercase(Locale.US)}::${ch.fileName.lowercase(Locale.US)}::${ch.sizeBytes}"
          if (!seenSafSignatures.add(sig)) {
            duplicatesMerged++
            return@forEach
          }
        }
        finalResults.add(ch)
      }

      LibraryScanResult(
        chapters = finalResults.sortedByDescending { it.lastModifiedMillis },
        sourceLogs = scanLogs,
        duplicatesMerged = duplicatesMerged,
      )
    }

  private fun safDocumentDedupKey(uriString: String): String? {
    return try {
      val uri = Uri.parse(uriString)
      if (!DocumentsContract.isDocumentUri(context, uri)) return null
      val docId = DocumentsContract.getDocumentId(uri) ?: return null
      "${uri.authority ?: ""}::$docId"
    } catch (_: Exception) {
      null
    }
  }

  suspend fun computeAndCachePageCount(chapter: DownloadedChapter): Int =
    withContext(Dispatchers.IO) {
      ensurePageCacheLoaded()
      val uri = Uri.parse(chapter.uriString)
      val file = if (uri.scheme == "file") uri.path?.let { File(it) } else null
      val format = resolveArchiveFormat(uri, chapter.fileName)
      val count =
        cachedPageCount(
          uri = uri,
          sizeBytes = chapter.sizeBytes,
          lastModifiedMillis = chapter.lastModifiedMillis,
          file = file,
          format = format,
        )
      if (count > 0) {
        persistPageCache()
      }
      count
    }

  fun resolveArchiveFormat(uri: Uri, fileNameHint: String = ""): ArchiveFormat {
    val mime =
      if (uri.scheme == "content") {
        try {
          context.contentResolver.getType(uri) ?: ""
        } catch (_: Exception) {
          ""
        }
      } else {
        ""
      }
    val byNameOrMime = detectArchiveFormat(uri.toString(), mimeType = mime, fileNameHint = fileNameHint)
    if (fileNameHint.isNotBlank() && isComicArchiveName(fileNameHint)) {
      // Still verify magic header if possible so misnamed ZIP/RAR/PDF work seamlessly
      val header = readHeaderBytes(uri)
      if (header != null) {
        detectFormatFromMagic(header)?.let { return it }
      }
      return byNameOrMime
    }
    val header = readHeaderBytes(uri)
    if (header != null) {
      detectFormatFromMagic(header)?.let { return it }
    }
    return byNameOrMime
  }

  private fun readHeaderBytes(uri: Uri): ByteArray? {
    return try {
      openUriStream(uri)?.use { stream ->
        val buf = ByteArray(8)
        val n = stream.read(buf)
        if (n > 0) buf.copyOf(n) else null
      }
    } catch (_: Throwable) {
      null
    }
  }

  suspend fun deleteChapter(uriString: String): Boolean =
    withContext(Dispatchers.IO) {
      try {
        val uri = Uri.parse(uriString)
        when (uri.scheme) {
          "file" -> uri.path?.let { File(it).delete() } ?: false
          "content" -> {
            if (DocumentsContract.isDocumentUri(context, uri)) {
              DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
              context.contentResolver.delete(uri, null, null) > 0
            }
          }
          else -> false
        }
      } catch (_: Exception) {
        false
      }
    }

  suspend fun deleteEmptyLocalSeriesFolder(seriesName: String) =
    withContext(Dispatchers.IO) {
      try {
        val safeSeries = MangaUtils.sanitizeFilename(seriesName)
        val dir = File(legacyBaseDir(), safeSeries)
        if (dir.exists() && dir.isDirectory && (dir.listFiles()?.isEmpty() == true)) {
          dir.delete()
        }
      } catch (_: Exception) {
      }
    }

  suspend fun listCbzEntries(uriString: String): List<String> =
    withContext(Dispatchers.IO) {
      val uri = Uri.parse(uriString)
      val format = resolveArchiveFormat(uri)
      when (format) {
        ArchiveFormat.PDF -> {
          val count = countPdfPages(uri, if (uri.scheme == "file") uri.path?.let { File(it) } else null)
          return@withContext List(count) { idx -> pdfPageEntryName(idx) }
        }
        ArchiveFormat.CBR -> {
          val rarEntries = listRarImageEntries(uri, if (uri.scheme == "file") uri.path?.let { File(it) } else null)
          if (rarEntries.isNotEmpty()) return@withContext rarEntries
        }
        ArchiveFormat.CBZ -> Unit
      }
      val names = mutableListOf<String>()
      try {
        openUriStream(uri)?.use { stream ->
          ZipInputStream(BufferedInputStream(stream)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
              if (!entry.isDirectory) {
                names.add(entry.name)
              }
              zis.closeEntry()
              entry = zis.nextEntry
            }
          }
        }
      } catch (_: Exception) {
      }
      if (names.isEmpty() && format != ArchiveFormat.CBR) {
        val rarFallback = listRarImageEntries(uri, if (uri.scheme == "file") uri.path?.let { File(it) } else null)
        if (rarFallback.isNotEmpty()) return@withContext rarFallback
      }
      names.sorted()
    }

  suspend fun readCbzEntryBytes(uriString: String, entryName: String): ByteArray? =
    withContext(Dispatchers.IO) {
      val uri = Uri.parse(uriString)
      if (isPdfPageEntry(entryName)) {
        return@withContext renderPdfPageToJpegBytes(uri, parsePdfPageIndex(entryName))
      }
      try {
        openUriStream(uri)?.use { stream ->
          ZipInputStream(BufferedInputStream(stream)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
              if (!entry.isDirectory && entry.name == entryName) {
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var read = zis.read(buf)
                while (read != -1) {
                  out.write(buf, 0, read)
                  read = zis.read(buf)
                }
                return@withContext out.toByteArray()
              }
              zis.closeEntry()
              entry = zis.nextEntry
            }
          }
        }
      } catch (_: Exception) {
      }
      readRarEntryBytes(uri, if (uri.scheme == "file") uri.path?.let { File(it) } else null, entryName)
    }

  fun resolveSafDisplayName(treeUri: Uri): String {
    val rootId =
      try {
        DocumentsContract.getTreeDocumentId(treeUri)
      } catch (_: Exception) {
        return treeUri.lastPathSegment ?: "Selected Folder"
      }
    try {
      val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
      context.contentResolver
        .query(rootDocUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val display = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim() else null
            if (!display.isNullOrBlank()) {
              return display
            }
          }
        }
    } catch (_: Exception) {
    }
    val cleaned = rootId.substringAfter(':', rootId).trim('/')
    return cleaned.substringAfterLast('/').ifBlank { cleaned.ifBlank { "Selected Folder" } }
  }

  private fun openUriStream(uri: Uri): InputStream? {
    return if (uri.scheme == "file") {
      uri.path?.let { FileInputStream(File(it)) }
    } else {
      context.contentResolver.openInputStream(uri)
    }
  }

  private fun writeZipStored(out: OutputStream, orderedImages: List<Pair<String, ByteArray>>) {
    ZipOutputStream(out).use { zos ->
      zos.setLevel(ZipOutputStream.STORED)
      orderedImages.forEachIndexed { idx, (ext, bytes) ->
        val entryName = "%04d.%s".format(idx + 1, ext)
        val crc = CRC32().apply { update(bytes) }
        val entry =
          ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc.value
          }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
      }
    }
  }

  private fun writeZipStoredFromFiles(out: OutputStream, orderedFiles: List<Pair<String, File>>) {
    val buf = ByteArray(64 * 1024)
    ZipOutputStream(out).use { zos ->
      zos.setLevel(ZipOutputStream.STORED)
      orderedFiles.forEachIndexed { idx, (ext, file) ->
        if (!file.exists()) return@forEachIndexed
        val entryName = "%04d.%s".format(idx + 1, ext)
        val crc = CRC32()
        var totalSize = 0L
        FileInputStream(file).use { fis ->
          var read = fis.read(buf)
          while (read != -1) {
            crc.update(buf, 0, read)
            totalSize += read
            read = fis.read(buf)
          }
        }
        val entry =
          ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = totalSize
            compressedSize = totalSize
            this.crc = crc.value
          }
        zos.putNextEntry(entry)
        FileInputStream(file).use { fis ->
          var read = fis.read(buf)
          while (read != -1) {
            zos.write(buf, 0, read)
            read = fis.read(buf)
          }
        }
        zos.closeEntry()
      }
    }
  }

  /**
   * Single-pass ZIP STORED writer using precomputed CRC32 + exact file sizes computed while spooling
   * panels to disk. Eliminates the second full read of every image file during CBZ assembly.
   */
  private fun writeZipStoredFromSpooled(out: OutputStream, orderedEntries: List<SpooledArchiveFile>) {
    val buf = ByteArray(128 * 1024)
    ZipOutputStream(BufferedOutputStream(out, 256 * 1024)).use { zos ->
      zos.setLevel(ZipOutputStream.STORED)
      orderedEntries.forEachIndexed { idx, item ->
        if (!item.file.exists()) return@forEachIndexed
        val entryName = "%04d.%s".format(idx + 1, item.ext)
        val actualSize = item.file.length()
        val crcValue =
          if (actualSize == item.sizeBytes && item.crc32 >= 0L) {
            item.crc32
          } else {
            val crc = CRC32()
            FileInputStream(item.file).use { fis ->
              var read = fis.read(buf)
              while (read != -1) {
                crc.update(buf, 0, read)
                read = fis.read(buf)
              }
            }
            crc.value
          }
        val entry =
          ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = actualSize
            compressedSize = actualSize
            this.crc = crcValue
          }
        zos.putNextEntry(entry)
        FileInputStream(item.file).use { fis ->
          var read = fis.read(buf)
          while (read != -1) {
            zos.write(buf, 0, read)
            read = fis.read(buf)
          }
        }
        zos.closeEntry()
      }
    }
  }

  private fun ensurePageCacheLoaded() {
    if (pageCacheLoaded) return
    synchronized(this) {
      if (pageCacheLoaded) return
      try {
        if (pageCacheFile.exists()) {
          val obj = JSONObject(pageCacheFile.readText())
          val keys = obj.keys()
          while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optInt(k, 0)
            if (v > 0) pageCountCache[k] = v
          }
        }
      } catch (_: Exception) {
      }
      pageCacheLoaded = true
    }
  }

  private fun persistPageCache() {
    synchronized(this) {
      try {
        val obj = JSONObject()
        pageCountCache.entries.take(5000).forEach { (k, v) -> obj.put(k, v) }
        val tmp = File(context.filesDir, "cbz_page_counts.json.tmp")
        tmp.writeText(obj.toString())
        tmp.renameTo(pageCacheFile)
      } catch (_: Exception) {
      }
    }
  }

  private fun pageCacheKey(uri: Uri, sizeBytes: Long, lastModifiedMillis: Long): String =
    "$uri::$sizeBytes::$lastModifiedMillis"

  private fun cachedPageCountOrZero(
    uri: Uri,
    sizeBytes: Long,
    lastModifiedMillis: Long,
  ): Int = pageCountCache[pageCacheKey(uri, sizeBytes, lastModifiedMillis)] ?: 0

  private fun countArchivePagesDirect(
    uri: Uri,
    file: File? = null,
    format: ArchiveFormat = ArchiveFormat.CBZ,
  ): Int =
    try {
      when (format) {
        ArchiveFormat.PDF -> countPdfPages(uri, file)
        ArchiveFormat.CBR -> listRarImageEntries(uri, file).size
        ArchiveFormat.CBZ -> {
          if (file != null && file.exists()) {
            ZipFile(file).use { zf ->
              zf.entries().asSequence().count { !it.isDirectory && CbzReaderCache.isImageEntry(it.name) }
            }
          } else {
            countZipEntriesFromUri(uri)
          }
        }
      }
    } catch (_: Throwable) {
      0
    }

  private fun cachedPageCount(
    uri: Uri,
    sizeBytes: Long,
    lastModifiedMillis: Long,
    file: File? = null,
    format: ArchiveFormat = ArchiveFormat.CBZ,
  ): Int {
    val key = pageCacheKey(uri, sizeBytes, lastModifiedMillis)
    pageCountCache[key]?.let { return it }
    val count = countArchivePagesDirect(uri, file, format)
    if (count > 0) {
      pageCountCache[key] = count
    }
    return count
  }

  private fun countZipEntriesFromUri(uri: Uri): Int {
    return try {
      openUriStream(uri)?.use { countZipEntries(it) } ?: 0
    } catch (_: Exception) {
      0
    }
  }

  private fun countZipEntries(input: InputStream): Int {
    var count = 0
    ZipInputStream(BufferedInputStream(input, 32 * 1024)).use { zis ->
      var entry = zis.nextEntry
      while (entry != null) {
        if (!entry.isDirectory && CbzReaderCache.isImageEntry(entry.name)) count++
        zis.closeEntry()
        entry = zis.nextEntry
      }
    }
    return count
  }

  private fun withSeekableTempArchive(uri: Uri, existingFile: File?, ext: String, block: (File) -> Unit) {
    if (existingFile != null && existingFile.exists()) {
      block(existingFile)
      return
    }
    val tmp = File(context.cacheDir, "tmp_probe_${System.nanoTime()}.$ext")
    try {
      openUriStream(uri)?.use { input ->
        FileOutputStream(tmp).use { output -> input.copyTo(output, 32 * 1024) }
      } ?: return
      if (tmp.exists() && tmp.length() > 0) {
        block(tmp)
      }
    } catch (_: Throwable) {
    } finally {
      try {
        tmp.delete()
      } catch (_: Exception) {
      }
    }
  }

  private fun countPdfPages(uri: Uri, file: File?): Int {
    try {
      val pfd =
        when {
          file != null && file.exists() ->
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
          uri.scheme == "content" -> context.contentResolver.openFileDescriptor(uri, "r")
          else -> null
        }
      if (pfd != null) {
        try {
          pfd.use { fd ->
            PdfRenderer(fd).use { renderer -> return renderer.pageCount }
          }
        } catch (_: Throwable) {
        }
      }
    } catch (_: Throwable) {
    }
    var count = 0
    withSeekableTempArchive(uri, file, "pdf") { localPdf ->
      ParcelFileDescriptor.open(localPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer -> count = renderer.pageCount }
      }
    }
    return count
  }

  private fun renderPdfPageToJpegBytes(uri: Uri, pageIndex: Int): ByteArray? {
    val file = if (uri.scheme == "file") uri.path?.let { File(it) } else null
    fun renderFromFd(fd: ParcelFileDescriptor): ByteArray? {
      PdfRenderer(fd).use { renderer ->
        if (pageIndex < 0 || pageIndex >= renderer.pageCount) return null
        renderer.openPage(pageIndex).use { page ->
          val scale = (1440f / page.width.coerceAtLeast(1)).coerceIn(0.75f, 3.0f)
          val w = (page.width * scale).toInt().coerceIn(480, 1600)
          val h = (page.height * scale).toInt().coerceIn(480, 4096)
          val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
          try {
            Canvas(bmp).drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
            return baos.toByteArray()
          } finally {
            bmp.recycle()
          }
        }
      }
    }

    try {
      val pfd =
        when {
          file != null && file.exists() ->
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
          uri.scheme == "content" -> context.contentResolver.openFileDescriptor(uri, "r")
          else -> null
        }
      if (pfd != null) {
        pfd.use { return renderFromFd(it) }
      }
    } catch (_: Throwable) {
    }
    var result: ByteArray? = null
    withSeekableTempArchive(uri, file, "pdf") { localPdf ->
      ParcelFileDescriptor.open(localPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        result = renderFromFd(fd)
      }
    }
    return result
  }

  private fun listRarImageEntries(uri: Uri, file: File?): List<String> {
    val entries = mutableListOf<String>()
    withSeekableTempArchive(uri, file, "cbr") { archiveFile ->
      try {
        RandomAccessFile(archiveFile, "r").use { raf ->
          RandomAccessFileInStream(raf).use { inStream ->
            SevenZip.openInArchive(null, inStream).use { archive ->
              val count = archive.numberOfItems
              for (i in 0 until count) {
                val isFolder = archive.getProperty(i, PropID.IS_FOLDER) as? Boolean ?: false
                val path = (archive.getProperty(i, PropID.PATH) as? String)?.trim()
                if (!isFolder && !path.isNullOrBlank() && CbzReaderCache.isImageEntry(path)) {
                  entries.add(path)
                }
              }
            }
          }
        }
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "CBR listing failed for ${archiveFile.name}", t)
      }
    }
    return entries.distinct().sortedWith(CbzReaderCache::naturalCompare)
  }

  private fun readRarEntryBytes(uri: Uri, file: File?, targetEntry: String): ByteArray? {
    var result: ByteArray? = null
    withSeekableTempArchive(uri, file, "cbr") { archiveFile ->
      try {
        RandomAccessFile(archiveFile, "r").use { raf ->
          RandomAccessFileInStream(raf).use { inStream ->
            SevenZip.openInArchive(null, inStream).use { archive ->
              val count = archive.numberOfItems
              var targetIdx = -1
              for (i in 0 until count) {
                val path = (archive.getProperty(i, PropID.PATH) as? String)?.trim()
                if (path == targetEntry) {
                  targetIdx = i
                  break
                }
              }
              if (targetIdx < 0) return@use
              val baos = ByteArrayOutputStream()
              archive.extract(
                intArrayOf(targetIdx),
                false,
                object : IArchiveExtractCallback {
                  override fun getStream(index: Int, extractAskMode: ExtractAskMode?): ISequentialOutStream? {
                    if (extractAskMode != ExtractAskMode.EXTRACT || index != targetIdx) return null
                    return ISequentialOutStream { data ->
                      if (data != null && data.isNotEmpty()) {
                        baos.write(data)
                      }
                      data?.size ?: 0
                    }
                  }

                  override fun prepareOperation(extractAskMode: ExtractAskMode?) = Unit
                  override fun setOperationResult(extractOperationResult: ExtractOperationResult?) = Unit
                  override fun setTotal(total: Long) = Unit
                  override fun setCompleted(complete: Long) = Unit
                },
              )
              if (baos.size() > 0) result = baos.toByteArray()
            }
          }
        }
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "CBR entry read failed for $targetEntry", t)
      }
    }
    return result
  }

  // ---------------- SAF Storage ----------------

  private fun findSafChild(
    treeUri: Uri,
    parentDocId: String,
    targetName: String,
    wantDir: Boolean,
  ): Pair<String, Uri>? {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val projection =
      arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
      )
    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
      val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
      if (idIdx < 0 || nameIdx < 0) return null
      while (cursor.moveToNext()) {
        val name = cursor.getString(nameIdx) ?: continue
        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
        if (name == targetName && isDir == wantDir) {
          val docId = cursor.getString(idIdx) ?: continue
          val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          return docId to docUri
        }
      }
    }
    return null
  }

  private fun findSafChildIgnoreCase(
    treeUri: Uri,
    parentDocId: String,
    targetName: String,
    wantDir: Boolean,
  ): Pair<String, Uri>? {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val projection =
      arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
      )
    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
      val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
      if (idIdx < 0 || nameIdx < 0) return null
      while (cursor.moveToNext()) {
        val name = cursor.getString(nameIdx) ?: continue
        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
        if (name.equals(targetName, ignoreCase = true) && isDir == wantDir) {
          val docId = cursor.getString(idIdx) ?: continue
          val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          return docId to docUri
        }
      }
    }
    return null
  }

  private fun findSafChapterUri(treeUri: Uri, seriesName: String, fileName: String): Uri? {
    val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    val seriesPair = findSafChild(treeUri, rootId, seriesName, wantDir = true) ?: return null
    val filePair = findSafChild(treeUri, seriesPair.first, fileName, wantDir = false) ?: return null
    return filePair.second
  }

  private fun saveToSaf(
    treeUri: Uri,
    seriesName: String,
    fileName: String,
    writer: (OutputStream) -> Unit,
    mimeType: String = "application/octet-stream",
  ): SaveResult {
    val resolver = context.contentResolver
    val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)

    val seriesPair =
      findSafChild(treeUri, rootId, seriesName, wantDir = true)
        ?: run {
          val createdUri =
            DocumentsContract.createDocument(
              resolver,
              rootUri,
              DocumentsContract.Document.MIME_TYPE_DIR,
              seriesName,
            ) ?: return SaveResult(false, error = "Could not create series folder")
          DocumentsContract.getDocumentId(createdUri) to createdUri
        }

    findSafChild(treeUri, seriesPair.first, fileName, wantDir = false)?.let { (_, existingUri) ->
      try {
        DocumentsContract.deleteDocument(resolver, existingUri)
      } catch (_: Exception) {
      }
    }

    val targetUri =
      DocumentsContract.createDocument(
        resolver,
        seriesPair.second,
        mimeType,
        fileName,
      ) ?: return SaveResult(false, error = "Could not create document")

    resolver.openOutputStream(targetUri, "wt")?.use { out -> writer(out) }
      ?: return SaveResult(false, error = "Could not open output stream")

    return SaveResult(true, uriString = targetUri.toString())
  }

  private class SafScanStats(
    var dirsVisited: Int = 0,
    var nonCbzSkipped: Int = 0,
    val skippedSamples: MutableList<String>,
    val errors: MutableList<String>,
  )

  private fun listFromSaf(
    treeUri: Uri,
    rootFolderLabel: String,
    out: MutableList<DownloadedChapter>,
    stats: SafScanStats,
  ) {
    val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    val visitedDocIds = HashSet<String>()
    val cleanRootLabel = rootFolderLabel.substringAfterLast('/').trim()
    val beforeCount = out.size

    listFromSafRecursive(
      treeUri = treeUri,
      parentDocId = rootId,
      rootFolderLabel = cleanRootLabel,
      folderStack = emptyList(),
      depth = 0,
      visitedDocIds = visitedDocIds,
      out = out,
      stats = stats,
    )

    // Fallback for Downloads provider raw:/ paths when SAF query returns 0 chapters
    if (out.size == beforeCount && rootId.startsWith("raw:", ignoreCase = true)) {
      val rawPath = rootId.substring(4)
      val rawDir = File(rawPath)
      if (rawDir.exists() && rawDir.isDirectory && rawDir.canRead()) {
        listFromLegacyRecursive(
          dir = rawDir,
          folderStack = emptyList(),
          depth = 0,
          out = out,
          stats = stats,
          rootFolderLabel = cleanRootLabel,
        )
      } else if (!rawDir.canRead()) {
        stats.errors.add("Downloads 'raw:' folder isn't directly readable; try picking via Internal Storage -> Download -> Folder")
      }
    }
  }

  private fun listFromSafRecursive(
    treeUri: Uri,
    parentDocId: String,
    rootFolderLabel: String,
    folderStack: List<String>,
    depth: Int,
    visitedDocIds: MutableSet<String>,
    out: MutableList<DownloadedChapter>,
    stats: SafScanStats,
  ) {
    if (depth > MAX_SCAN_DEPTH || !visitedDocIds.add(parentDocId)) return
    stats.dirsVisited++
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val proj =
      arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
      )

    val cursor =
      try {
        context.contentResolver.query(childrenUri, proj, null, null, null)
          ?: context.contentResolver.query(childrenUri, null, null, null, null)
      } catch (e: Exception) {
        try {
          context.contentResolver.query(childrenUri, null, null, null, null)
        } catch (fallbackEx: Exception) {
          val targetLabel = folderStack.lastOrNull() ?: rootFolderLabel
          stats.errors.add("$targetLabel: ${fallbackEx.javaClass.simpleName}: ${fallbackEx.message ?: e.message}")
          null
        }
      }

    if (cursor == null) {
      if (depth == 0) {
        stats.errors.add("Provider returned null cursor for '$rootFolderLabel'")
      }
      return
    }

    try {
      cursor.use { c ->
        val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
        val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
        val modCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        if (idCol < 0 || nameCol < 0) {
          stats.errors.add("Missing docId/displayName columns in SAF cursor")
          return
        }

        while (c.moveToNext()) {
          try {
            val docId = c.getString(idCol) ?: continue
            val rawName = c.getString(nameCol) ?: continue
            val name = rawName.trim()
            if (name.isEmpty() || name.startsWith(".")) continue
            val mime = (if (mimeCol >= 0) c.getString(mimeCol) ?: "" else "").trim()

            if (mime.equals(DocumentsContract.Document.MIME_TYPE_DIR, ignoreCase = true)) {
              if (depth < MAX_SCAN_DEPTH) {
                listFromSafRecursive(
                  treeUri = treeUri,
                  parentDocId = docId,
                  rootFolderLabel = rootFolderLabel,
                  folderStack = folderStack + name,
                  depth = depth + 1,
                  visitedDocIds = visitedDocIds,
                  out = out,
                  stats = stats,
                )
              }
            } else if (isComicArchiveEntry(name, docId, mime)) {
              val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
              val fSize = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else 0L
              val fMod = if (modCol >= 0 && !c.isNull(modCol)) c.getLong(modCol) else 0L
              val normalizedFileName = normalizedArchiveFileName(name, docId, mime)
              val seriesName =
                resolveSeriesNameFromPath(
                  folderSegments = folderStack,
                  rootFolderLabel = rootFolderLabel,
                  fileName = normalizedFileName,
                )
              out.add(
                DownloadedChapter(
                  id = docUri.toString(),
                  seriesName = seriesName,
                  chapterName = normalizedFileName.substringBeforeLast('.'),
                  fileName = normalizedFileName,
                  uriString = docUri.toString(),
                  sizeBytes = fSize,
                  pageCount = cachedPageCountOrZero(docUri, fSize, fMod),
                  lastModifiedMillis = fMod,
                )
              )
            } else {
              stats.nonCbzSkipped++
              if (stats.skippedSamples.size < 6) {
                stats.skippedSamples.add(name)
              }
            }
          } catch (rowEx: Exception) {
            if (stats.errors.size < 4) {
              stats.errors.add("Row read: ${rowEx.message ?: rowEx.javaClass.simpleName}")
            }
          }
        }
      }
    } catch (e: Exception) {
      stats.errors.add("${e.javaClass.simpleName}: ${e.message ?: "cursor failed"}")
    }
  }

  private fun listFromImportedUris(
    importedCbzUris: Collection<String>,
    out: MutableList<DownloadedChapter>,
    skippedNames: MutableList<String>,
    errors: MutableList<String>,
  ) {
    val resolver = context.contentResolver
    val projection =
      arrayOf(
        OpenableColumns.DISPLAY_NAME,
        OpenableColumns.SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
      )
    importedCbzUris.forEach { rawUri ->
      try {
        val uri = Uri.parse(rawUri)
        var name: String? = null
        var sizeBytes = 0L
        var lastMod = 0L

        resolver.query(uri, projection, null, null, null)?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            if (nameIdx >= 0) name = cursor.getString(nameIdx)
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
            if (modIdx >= 0 && !cursor.isNull(modIdx)) lastMod = cursor.getLong(modIdx)
          }
        }

        val mime = try { resolver.getType(uri) ?: "" } catch (_: Exception) { "" }
        val finalName =
          (name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "chapter.cbz").trim()
        if (!isComicArchiveEntry(finalName, uri.toString(), mime)) {
          skippedNames.add(finalName)
          return@forEach
        }
        val normalizedFileName = normalizedArchiveFileName(finalName, uri.toString(), mime)
        val seriesName = inferSeriesNameFromFilename(normalizedFileName)
        out.add(
          DownloadedChapter(
            id = uri.toString(),
            seriesName = seriesName,
            chapterName = normalizedFileName.substringBeforeLast('.'),
            fileName = normalizedFileName,
            uriString = uri.toString(),
            sizeBytes = sizeBytes,
            pageCount = cachedPageCountOrZero(uri, sizeBytes, lastMod),
            lastModifiedMillis = lastMod,
          )
        )
      } catch (e: Exception) {
        errors.add("${e.javaClass.simpleName}: ${e.message ?: "import URI unreadable"}")
      }
    }
  }

  // ---------------- MediaStore.Downloads (API 29+) ----------------

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun mediaRelativePath(seriesName: String): String =
    "${Environment.DIRECTORY_DOWNLOADS}/PanelRip/$seriesName"

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun findMediaStoreChapterUri(seriesName: String, fileName: String): Uri? {
    val relPath = mediaRelativePath(seriesName) + "/"
    val projection = arrayOf(MediaStore.Downloads._ID)
    val selection =
      "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?"
    val args = arrayOf(fileName, relPath)
    context.contentResolver
      .query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)
      ?.use { cursor ->
        if (cursor.moveToFirst()) {
          val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID))
          return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
        }
      }
    return null
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun saveToMediaStore(
    seriesName: String,
    fileName: String,
    writer: (OutputStream) -> Unit,
    mimeType: String = "application/octet-stream",
  ): SaveResult {
    val resolver = context.contentResolver
    findMediaStoreChapterUri(seriesName, fileName)?.let { oldUri ->
      try {
        resolver.delete(oldUri, null, null)
      } catch (_: Exception) {
      }
    }

    val values =
      ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
        put(MediaStore.Downloads.RELATIVE_PATH, mediaRelativePath(seriesName))
        put(MediaStore.Downloads.IS_PENDING, 1)
      }

    val itemUri =
      try {
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      } catch (_: Exception) {
        null
      } ?: return SaveResult(false, error = "MediaStore insert failed")

    return try {
      resolver.openOutputStream(itemUri, "wt")?.use { out -> writer(out) }
        ?: return SaveResult(false, error = "Failed to open MediaStore stream")

      values.clear()
      values.put(MediaStore.Downloads.IS_PENDING, 0)
      resolver.update(itemUri, values, null, null)
      SaveResult(true, uriString = itemUri.toString())
    } catch (e: Exception) {
      try {
        resolver.delete(itemUri, null, null)
      } catch (_: Exception) {
      }
      SaveResult(false, error = e.message ?: "Write error")
    }
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun listFromMediaStore(out: MutableList<DownloadedChapter>) {
    val projection =
      arrayOf(
        MediaStore.Downloads._ID,
        MediaStore.Downloads.DISPLAY_NAME,
        MediaStore.Downloads.RELATIVE_PATH,
        MediaStore.Downloads.SIZE,
        MediaStore.Downloads.DATE_MODIFIED,
      )
    val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
    val args = arrayOf("${Environment.DIRECTORY_DOWNLOADS}/%")
    context.contentResolver
      .query(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        projection,
        selection,
        args,
        "${MediaStore.Downloads.DATE_MODIFIED} DESC",
      )
      ?.use { cursor ->
        val idCol = cursor.getColumnIndex(MediaStore.Downloads._ID)
        val nameCol = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
        val pathCol = cursor.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH)
        val sizeCol = cursor.getColumnIndex(MediaStore.Downloads.SIZE)
        val modCol = cursor.getColumnIndex(MediaStore.Downloads.DATE_MODIFIED)
        if (idCol < 0 || nameCol < 0) return

        while (cursor.moveToNext()) {
          try {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(nameCol) ?: continue
            if (!isComicArchiveName(name)) continue
            val rel = if (pathCol >= 0) cursor.getString(pathCol) ?: "" else ""
            val segments =
              rel.trim('/').split('/').map { it.trim() }.filter { it.isNotEmpty() }
            val series =
              resolveSeriesNameFromPath(
                folderSegments = segments,
                rootFolderLabel = "",
                fileName = name,
              )
            val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
            val fSize = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
            val fMod =
              if (modCol >= 0 && !cursor.isNull(modCol)) cursor.getLong(modCol) * 1000L else 0L
            out.add(
              DownloadedChapter(
                id = uri.toString(),
                seriesName = series,
                chapterName = name.substringBeforeLast('.'),
                fileName = name,
                uriString = uri.toString(),
                sizeBytes = fSize,
                pageCount = cachedPageCountOrZero(uri, fSize, fMod),
                lastModifiedMillis = fMod,
              )
            )
          } catch (_: Exception) {
          }
        }
      }
  }

  // ---------------- App-External Downloads Fallback ----------------

  private fun legacyBaseDir(): File {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    return File(base, "PanelRip").apply { mkdirs() }
  }

  private fun saveToLegacyDir(
    seriesName: String,
    fileName: String,
    writer: (OutputStream) -> Unit,
  ): SaveResult {
    val safeSeries = MangaUtils.sanitizeFilename(seriesName)
    val safeFileName = MangaUtils.sanitizeFilename(fileName)
    val baseDir = legacyBaseDir()
    val seriesDir = File(baseDir, safeSeries).apply { mkdirs() }
    val target = File(seriesDir, safeFileName)
    val tmp = File(seriesDir, "$safeFileName.part")
    val baseCanon = baseDir.canonicalPath
    if (!target.canonicalPath.startsWith(baseCanon + File.separator)) {
      return SaveResult(false, error = "Invalid output file path")
    }
    try {
      FileOutputStream(tmp).use { out -> writer(out) }
      if (target.exists()) target.delete()
      if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
      }
      return SaveResult(true, uriString = Uri.fromFile(target).toString())
    } finally {
      if (tmp.exists()) {
        tmp.delete()
      }
    }
  }

  private fun listFromLegacyDir(
    out: MutableList<DownloadedChapter>,
    stats: SafScanStats = SafScanStats(skippedSamples = mutableListOf(), errors = mutableListOf()),
  ) {
    listFromLegacyRecursive(legacyBaseDir(), emptyList(), 0, out, stats, rootFolderLabel = "")
  }

  private fun listFromLegacyRecursive(
    dir: File,
    folderStack: List<String>,
    depth: Int,
    out: MutableList<DownloadedChapter>,
    stats: SafScanStats,
    rootFolderLabel: String = "",
  ) {
    if (depth > MAX_SCAN_DEPTH || !dir.exists() || !dir.isDirectory) return
    stats.dirsVisited++
    val children = dir.listFiles() ?: return
    children.forEach { child ->
      try {
        if (child.name.startsWith(".")) return@forEach
        if (child.isDirectory) {
          listFromLegacyRecursive(
            dir = child,
            folderStack = folderStack + child.name,
            depth = depth + 1,
            out = out,
            stats = stats,
            rootFolderLabel = rootFolderLabel,
          )
        } else if (child.isFile && isComicArchiveName(child.name.trim())) {
          val fileUri = Uri.fromFile(child)
          val fSize = child.length()
          val fMod = child.lastModified()
          val seriesName =
            resolveSeriesNameFromPath(
              folderSegments = folderStack,
              rootFolderLabel = rootFolderLabel,
              fileName = child.name,
            )
          val pages =
            cachedPageCountOrZero(fileUri, fSize, fMod).let {
              if (it > 0) it else cachedPageCount(fileUri, fSize, fMod, file = child)
            }
          out.add(
            DownloadedChapter(
              id = child.absolutePath,
              seriesName = seriesName,
              chapterName = child.name.substringBeforeLast('.'),
              fileName = child.name,
              uriString = fileUri.toString(),
              sizeBytes = fSize,
              pageCount = pages,
              lastModifiedMillis = fMod,
            )
          )
        } else if (child.isFile) {
          stats.nonCbzSkipped++
          if (stats.skippedSamples.size < 6) {
            stats.skippedSamples.add(child.name)
          }
        }
      } catch (_: Exception) {
      }
    }
  }

  companion object {
    enum class ArchiveFormat {
      CBZ,
      CBR,
      PDF,
    }

    private const val MAX_SCAN_DEPTH = 16
    const val EXPORT_APPLICATION_FOLDER = "application"

    private val ARCHIVE_EXTENSIONS = setOf(".cbz", ".zip", ".cbr", ".rar", ".pdf")

    private val CBZ_MIME_TYPES =
      setOf(
        "application/vnd.comicbook+zip",
        "application/x-cbz",
        "application/cbz",
      )

    private val CBR_MIME_TYPES =
      setOf(
        "application/vnd.comicbook-rar",
        "application/x-cbr",
        "application/cbr",
        "application/x-rar-compressed",
        "application/vnd.rar",
        "application/rar",
      )

    private val PDF_MIME_TYPES =
      setOf(
        "application/pdf",
        "application/x-pdf",
      )

    private val GENERIC_CONTAINER_FOLDERS =
      setOf(
        "download",
        "downloads",
        "panelrip",
        "manga",
        "manhwa",
        "manhua",
        "webtoon",
        "webtoons",
        "comic",
        "comics",
        "library",
        "books",
        "cbz",
        "cbr",
        "pdf",
        "pdfs",
        "local",
        "primary",
        "documents",
      )

    private val SEASON_OR_VOL_FOLDER_REGEX =
      Regex("^(?:season|s|vol(?:ume)?|v|part|pt|arc|chapters?)\\s*[-_.]?\\s*\\d+.*$", RegexOption.IGNORE_CASE)

    fun isComicArchiveName(name: String): Boolean {
      val trimmed = name.trim().lowercase(Locale.US)
      return ARCHIVE_EXTENSIONS.any { trimmed.endsWith(it) }
    }

    fun isComicArchiveEntry(displayName: String, docId: String, mimeType: String): Boolean {
      if (isComicArchiveName(displayName)) return true
      val mime = mimeType.trim().lowercase(Locale.US)
      if (mime in CBZ_MIME_TYPES || mime in CBR_MIME_TYPES || mime in PDF_MIME_TYPES) {
        return true
      }
      return isComicArchiveName(docId.substringAfterLast('/'))
    }

    fun normalizedArchiveFileName(displayName: String, docId: String, mimeType: String): String {
      val cleanDisplay = displayName.trim()
      if (isComicArchiveName(cleanDisplay)) return cleanDisplay
      val docTail = docId.substringAfterLast('/').trim()
      if (isComicArchiveName(docTail)) return docTail
      val mime = mimeType.trim().lowercase(Locale.US)
      return when {
        mime in PDF_MIME_TYPES -> "$cleanDisplay.pdf"
        mime in CBR_MIME_TYPES -> "$cleanDisplay.cbr"
        else -> "$cleanDisplay.cbz"
      }
    }

    fun detectArchiveFormat(
      nameOrUri: String,
      mimeType: String = "",
      fileNameHint: String = "",
    ): ArchiveFormat {
      val lowerHint = fileNameHint.trim().lowercase(Locale.US)
      val lowerName = nameOrUri.trim().lowercase(Locale.US)
      val lowerMime = mimeType.trim().lowercase(Locale.US)
      return when {
        lowerHint.endsWith(".pdf") || lowerName.endsWith(".pdf") || lowerMime in PDF_MIME_TYPES ->
          ArchiveFormat.PDF
        lowerHint.endsWith(".cbr") ||
          lowerHint.endsWith(".rar") ||
          lowerName.endsWith(".cbr") ||
          lowerName.endsWith(".rar") ||
          lowerMime in CBR_MIME_TYPES -> ArchiveFormat.CBR
        else -> ArchiveFormat.CBZ
      }
    }

    fun detectFormatFromMagic(header: ByteArray): ArchiveFormat? {
      if (header.size >= 4 &&
        header[0] == 0x25.toByte() &&
        header[1] == 0x50.toByte() &&
        header[2] == 0x44.toByte() &&
        header[3] == 0x46.toByte()
      ) {
        return ArchiveFormat.PDF // %PDF
      }
      if (header.size >= 4 &&
        header[0] == 0x52.toByte() &&
        header[1] == 0x61.toByte() &&
        header[2] == 0x72.toByte() &&
        header[3] == 0x21.toByte()
      ) {
        return ArchiveFormat.CBR // Rar!
      }
      if (header.size >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
        return ArchiveFormat.CBZ // PK
      }
      return null
    }

    fun pdfPageEntryName(index: Int): String = "page_%04d.pdf".format(Locale.US, index + 1)

    fun isPdfPageEntry(entryName: String): Boolean =
      entryName.startsWith("page_", ignoreCase = true) && entryName.endsWith(".pdf", ignoreCase = true)

    fun parsePdfPageIndex(entryName: String): Int {
      val num = entryName.substringAfter("page_", "").substringBefore('.').toIntOrNull() ?: 1
      return (num - 1).coerceAtLeast(0)
    }

    fun resolveSeriesNameFromPath(
      folderSegments: List<String>,
      rootFolderLabel: String,
      fileName: String,
    ): String {
      val cleanedSegments = folderSegments.map { it.trim() }.filter { it.isNotEmpty() }
      // Walk backward from immediate parent folder to find the most specific non-container, non-season folder
      for (segment in cleanedSegments.asReversed()) {
        val lower = segment.lowercase(Locale.US)
        if (lower in GENERIC_CONTAINER_FOLDERS) continue
        if (SEASON_OR_VOL_FOLDER_REGEX.matches(segment)) continue
        return segment
      }
      val cleanRoot = rootFolderLabel.trim()
      if (
        cleanRoot.isNotEmpty() &&
          cleanRoot.lowercase(Locale.US) !in GENERIC_CONTAINER_FOLDERS &&
          !SEASON_OR_VOL_FOLDER_REGEX.matches(cleanRoot)
      ) {
        return cleanRoot
      }
      return inferSeriesNameFromFilename(fileName)
    }

    fun inferSeriesNameFromFilename(fileName: String): String {
      var stem = fileName.substringBeforeLast('.').trim()
      if (stem.isEmpty()) return "Local CBZ"
      // Remove bracketed scanlator tags e.g. [Asura], (Digital)
      stem = stem.replace(Regex("\\s*[\\[(][^\\])]{1,36}[\\])]"), " ").trim()
      val spaced = stem.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
      // Strip trailing chapter / episode / volume marker
      val chapterSepRegex =
        Regex(
          """(?i)(?:\s*[-–|:]\s*|\s+)(?:chapter|chap|ch\.?|episode|ep\.?|vol(?:ume)?\.?|v\.?|c)(?:\s*#?\s*\d+(?:\.\d+)?).*$"""
        )
      var stripped = spaced.replace(chapterSepRegex, "").trim()
      if (stripped == spaced || stripped.isBlank()) {
        // Fallback: strip trailing "- 012" or "#012"
        stripped =
          spaced
            .replace(chapterSepRegex, "")
            .replace(Regex("""(?:\s*[-–|:]\s*#?\d+(?:\.\d+)?(?:\s.*)?|\s+#\d+(?:\.\d+)?)$"""), "")
            .trim()
      }
      stripped = stripped.trim('-', '_', '.', ' ', '|', ':')
      return stripped.ifBlank { spaced.ifBlank { "Local CBZ" } }
    }
  }
}
