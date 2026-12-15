package com.example.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.example.scraper.MangaUtils
import java.io.ByteArrayOutputStream
import java.util.Locale

data class ImageOptimizeResult(
  val bytes: ByteArray,
  val ext: String,
  val originalBytes: Int,
  val wasCompressed: Boolean,
)

object ImageOptimizer {

  private const val MIN_OPTIMIZE_BYTES = 75_000
  private const val WEBP_MAX_DIMENSION = 16_383
  private const val HIGH_QUALITY_WEBP = 92
  private const val HIGH_QUALITY_JPEG = 92

  /**
   * Decides whether [ext] + [sizeBytes] is worth decoding to attempt compression.
   */
  fun shouldAttemptOptimize(ext: String, sizeBytes: Int): Boolean {
    val clean = ext.lowercase(Locale.US)
    if (clean == "gif") return false
    if (clean == "bmp") return sizeBytes > 10_000
    if (clean == "png") return sizeBytes > 40_000
    return sizeBytes >= MIN_OPTIMIZE_BYTES
  }

  /**
   * Decides whether compressed output should replace the original file bytes.
   * For lossless formats (PNG/BMP) any meaningful reduction (> 4%) is kept.
   * For already-lossy formats (JPG/WebP/AVIF) we require >= 12% savings so
   * well-compressed originals stay bit-exact with zero generation loss.
   */
  fun shouldAcceptCompressed(originalExt: String, originalSize: Int, compressedSize: Int): Boolean {
    if (compressedSize <= 0 || originalSize <= 0) return false
    val clean = originalExt.lowercase(Locale.US)
    val maxAllowed =
      if (clean == "png" || clean == "bmp") {
        (originalSize * 0.96).toInt()
      } else {
        (originalSize * 0.88).toInt()
      }
    return compressedSize < maxAllowed
  }

  fun selectEncodeTarget(width: Int, height: Int): String {
    return if (width in 1..WEBP_MAX_DIMENSION && height in 1..WEBP_MAX_DIMENSION) {
      "webp"
    } else {
      "jpg"
    }
  }

  /**
   * Preserves 100% native pixel dimensions (never downscales panels) and re-encodes bloated
   * images (PNG/BMP/high-bitrate JPG) to high-quality WebP (q=92) when doing so meaningfully
   * reduces CBZ size. Always falls back to the original bytes if compression doesn't shrink
   * the file enough or if decoding fails.
   */
  fun optimizeForArchive(
    bytes: ByteArray,
    url: String,
    enabled: Boolean = true,
  ): ImageOptimizeResult {
    val origExt = MangaUtils.sniffExtension(bytes, url)
    if (!enabled || !MangaUtils.isValidImage(bytes) || !shouldAttemptOptimize(origExt, bytes.size)) {
      return ImageOptimizeResult(
        bytes = bytes,
        ext = origExt,
        originalBytes = bytes.size,
        wasCompressed = false,
      )
    }

    var bitmap: Bitmap? = null
    return try {
      val bounds =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
          inScaled = false
          inDensity = 0
          inTargetDensity = 0
        }
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
      val w = bounds.outWidth
      val h = bounds.outHeight
      if (w <= 0 || h <= 0) {
        return ImageOptimizeResult(bytes, origExt, bytes.size, false)
      }

      val decodeOpts =
        BitmapFactory.Options().apply {
          inSampleSize = 1
          inScaled = false
          inDensity = 0
          inTargetDensity = 0
          inPreferredConfig = Bitmap.Config.ARGB_8888
          inMutable = false
        }
      bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
      val decoded = bitmap ?: return ImageOptimizeResult(bytes, origExt, bytes.size, false)
      if (decoded.width != w || decoded.height != h) {
        return ImageOptimizeResult(bytes, origExt, bytes.size, false)
      }

      val targetExt = selectEncodeTarget(decoded.width, decoded.height)
      val compressFormat =
        when (targetExt) {
          "webp" -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
              Bitmap.CompressFormat.WEBP_LOSSY
            } else {
              @Suppress("DEPRECATION")
              Bitmap.CompressFormat.WEBP
            }
          }
          else -> Bitmap.CompressFormat.JPEG
        }
      val quality = if (targetExt == "webp") HIGH_QUALITY_WEBP else HIGH_QUALITY_JPEG

      val out = ByteArrayOutputStream(minOf(bytes.size, 512 * 1024))
      val ok = decoded.compress(compressFormat, quality, out)
      if (!ok) {
        return ImageOptimizeResult(bytes, origExt, bytes.size, false)
      }

      val compressed = out.toByteArray()
      val verified = MangaUtils.verifyImagePayload(compressed)
      if (
        verified != null &&
          (verified.width == 0 || (verified.width == w && verified.height == h)) &&
          shouldAcceptCompressed(origExt, bytes.size, compressed.size)
      ) {
        ImageOptimizeResult(
          bytes = compressed,
          ext = targetExt,
          originalBytes = bytes.size,
          wasCompressed = true,
        )
      } else {
        ImageOptimizeResult(bytes, origExt, bytes.size, false)
      }
    } catch (_: OutOfMemoryError) {
      ImageOptimizeResult(bytes, origExt, bytes.size, false)
    } catch (_: Throwable) {
      ImageOptimizeResult(bytes, origExt, bytes.size, false)
    } finally {
      try {
        bitmap?.recycle()
      } catch (_: Throwable) {
      }
    }
  }
}
