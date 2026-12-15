package com.example.scraper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import com.example.data.AppDiagnostics
import com.example.data.StorageManager
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream

enum class ScrambleMode {
  NONE,
  EXPLICIT_GRID,
  MANGAGO_DESHUFFLE,
}

/**
 * Tile grid specification for native Kotlin descrambling on `Dispatchers.Default`.
 * [tileOrder] maps each destination tile slot `dstIdx` (row-major `0 until cols*rows`) to the
 * corresponding source tile slot `srcIdx` in the scrambled image.
 */
data class TileDescrambleSpec(
  val cols: Int,
  val rows: Int,
  val tileOrder: IntArray,
  val mode: ScrambleMode = ScrambleMode.EXPLICIT_GRID,
) {
  fun isValid(): Boolean {
    if (mode == ScrambleMode.NONE) return false
    if (cols <= 0 || rows <= 0) return false
    val total = cols * rows
    if (total <= 1 || tileOrder.size != total) return false
    val seen = BooleanArray(total)
    for (srcIdx in tileOrder) {
      if (srcIdx !in 0 until total || seen[srcIdx]) return false
      seen[srcIdx] = true
    }
    return true
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is TileDescrambleSpec) return false
    return cols == other.cols &&
      rows == other.rows &&
      mode == other.mode &&
      tileOrder.contentEquals(other.tileOrder)
  }

  override fun hashCode(): Int {
    var result = cols
    result = 31 * result + rows
    result = 31 * result + mode.hashCode()
    result = 31 * result + tileOrder.contentHashCode()
    return result
  }
}

/**
 * Pure JVM-testable rectangle coordinates describing one tile blit from source to destination.
 */
data class TileBlitRect(
  val srcLeft: Int,
  val srcTop: Int,
  val srcRight: Int,
  val srcBottom: Int,
  val dstLeft: Int,
  val dstTop: Int,
  val dstRight: Int,
  val dstBottom: Int,
)

/**
 * Parallel-safe Native Kotlin Tile Descrambler (`Dispatchers.Default`).
 *
 * Replaces slow serial WebView `<canvas>.toDataURL()` Base64 IPC for scrambled Mangago panels:
 * - Decodes raw scrambled bytes at 100% original resolution (`inScaled = false`, `ARGB_8888`)
 * - Reassembles the `cols x rows` tile grid plus right/bottom remainder strips via Android [Canvas]
 * - Immediately recycles both source and destination [Bitmap] instances to prevent native heap leaks
 * - Encodes directly through a [CheckedOutputStream] with [CRC32] into the chapter's isolated spool dir
 */
object NativeTileDescrambler {

  private const val WEBP_MAX_DIMENSION = 16_383
  private const val DEFAULT_WEBP_QUALITY = 94
  private const val DEFAULT_JPEG_QUALITY = 95

  /**
   * Computes exact source-to-destination tile blit coordinates for a `cols x rows` grid, including
   * any non-divisible right-edge and bottom-edge remainder strips so zero pixels are lost or clipped.
   */
  fun computeTileTransferRects(
    width: Int,
    height: Int,
    spec: TileDescrambleSpec,
  ): List<TileBlitRect> {
    if (width <= 0 || height <= 0 || !spec.isValid()) return emptyList()
    val cols = spec.cols
    val rows = spec.rows
    val tileW = width / cols
    val tileH = height / rows
    if (tileW <= 0 || tileH <= 0) return emptyList()

    val gridW = tileW * cols
    val gridH = tileH * rows
    val rects = ArrayList<TileBlitRect>(cols * rows + 3)

    for (dstIdx in 0 until (cols * rows)) {
      val srcIdx = spec.tileOrder[dstIdx]
      val srcCol = srcIdx % cols
      val srcRow = srcIdx / cols
      val dstCol = dstIdx % cols
      val dstRow = dstIdx / cols

      val sLeft = srcCol * tileW
      val sTop = srcRow * tileH
      val dLeft = dstCol * tileW
      val dTop = dstRow * tileH

      rects.add(
        TileBlitRect(
          srcLeft = sLeft,
          srcTop = sTop,
          srcRight = sLeft + tileW,
          srcBottom = sTop + tileH,
          dstLeft = dLeft,
          dstTop = dTop,
          dstRight = dLeft + tileW,
          dstBottom = dTop + tileH,
        )
      )
    }

    // Preserve right remainder strip (if image width is not divisible by cols)
    if (gridW < width) {
      rects.add(
        TileBlitRect(
          srcLeft = gridW,
          srcTop = 0,
          srcRight = width,
          srcBottom = gridH,
          dstLeft = gridW,
          dstTop = 0,
          dstRight = width,
          dstBottom = gridH,
        )
      )
    }
    // Preserve bottom remainder strip (if image height is not divisible by rows)
    if (gridH < height) {
      rects.add(
        TileBlitRect(
          srcLeft = 0,
          srcTop = gridH,
          srcRight = width,
          srcBottom = height,
          dstLeft = 0,
          dstTop = gridH,
          dstRight = width,
          dstBottom = height,
        )
      )
    }
    return rects
  }

  /**
   * Builds a Mangago-style tile permutation spec from an explicit order list (e.g. `cols * rows`
   * indices parsed from chapter JS metadata, or Mangago's `deshuffle` key string).
   */
  fun buildSpecFromOrder(
    cols: Int,
    rows: Int,
    order: List<Int>,
    mode: ScrambleMode = ScrambleMode.MANGAGO_DESHUFFLE,
  ): TileDescrambleSpec? {
    val total = cols * rows
    if (cols <= 0 || rows <= 0 || order.size != total) return null
    val spec = TileDescrambleSpec(cols = cols, rows = rows, tileOrder = order.toIntArray(), mode = mode)
    return if (spec.isValid()) spec else null
  }

  /**
   * Inverts a forward scramble mapping (`srcIdx -> dstIdx`) into the descramble mapping
   * (`dstIdx -> srcIdx`) expected by [TileDescrambleSpec].
   */
  fun invertPermutation(forwardMap: IntArray): IntArray {
    val inverse = IntArray(forwardMap.size)
    for (srcIdx in forwardMap.indices) {
      val dstIdx = forwardMap[srcIdx]
      if (dstIdx in inverse.indices) {
        inverse[dstIdx] = srcIdx
      }
    }
    return inverse
  }

  /**
   * Decodes [rawBytes], descrambles according to [spec] on the calling worker thread
   * (intended to be `Dispatchers.Default`), and streams the descrambled bitmap straight into
   * [spoolDir] with single-pass [CRC32] calculation.
   */
  fun descrambleToSpoolFile(
    rawBytes: ByteArray,
    spoolDir: File,
    panelIndex: Int,
    spec: TileDescrambleSpec,
    compressHighQuality: Boolean,
  ): StorageManager.SpooledArchiveFile? {
    if (!spec.isValid() || rawBytes.size < 32) return null

    var srcBitmap: Bitmap? = null
    var dstBitmap: Bitmap? = null
    return try {
      val opts =
        BitmapFactory.Options().apply {
          inScaled = false
          inDensity = 0
          inTargetDensity = 0
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
      srcBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
      val width = srcBitmap.width
      val height = srcBitmap.height
      if (width < 32 || height < 32) return null

      val blits = computeTileTransferRects(width, height, spec)
      if (blits.isEmpty()) return null

      dstBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(dstBitmap)
      val srcRect = Rect()
      val dstRect = Rect()
      for (blit in blits) {
        srcRect.set(blit.srcLeft, blit.srcTop, blit.srcRight, blit.srcBottom)
        dstRect.set(blit.dstLeft, blit.dstTop, blit.dstRight, blit.dstBottom)
        canvas.drawBitmap(srcBitmap, srcRect, dstRect, null)
      }

      // Recycle source bitmap immediately before encoding to minimize peak native RAM
      srcBitmap.recycle()
      srcBitmap = null

      val useWebp = width <= WEBP_MAX_DIMENSION && height <= WEBP_MAX_DIMENSION
      val ext = if (useWebp) "webp" else "jpg"
      @Suppress("DEPRECATION")
      val format =
        when {
          !useWebp -> Bitmap.CompressFormat.JPEG
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Bitmap.CompressFormat.WEBP_LOSSY
          else -> Bitmap.CompressFormat.WEBP
        }
      val quality =
        when {
          !useWebp -> DEFAULT_JPEG_QUALITY
          compressHighQuality -> ImageOptimizer.DEFAULT_WEBP_QUALITY
          else -> DEFAULT_WEBP_QUALITY
        }

      val outFile = File(spoolDir, "%04d.%s".format(panelIndex + 1, ext))
      val crc = CRC32()
      val ok: Boolean
      CheckedOutputStream(BufferedOutputStream(FileOutputStream(outFile), 64 * 1024), crc).use { cos ->
        ok = dstBitmap.compress(format, quality, cos)
        cos.flush()
      }
      if (!ok || !outFile.exists() || outFile.length() < 32L) {
        outFile.delete()
        return null
      }
      StorageManager.SpooledArchiveFile(
        ext = ext,
        file = outFile,
        sizeBytes = outFile.length(),
        crc32 = crc.value,
      )
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Native tile descramble failed for panel #$panelIndex", t)
      null
    } finally {
      try {
        srcBitmap?.recycle()
      } catch (_: Throwable) {
      }
      try {
        dstBitmap?.recycle()
      } catch (_: Throwable) {
      }
    }
  }
}
