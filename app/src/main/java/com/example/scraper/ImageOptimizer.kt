package com.example.scraper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.util.Locale

object ImageOptimizer {

  const val DEFAULT_WEBP_QUALITY = 92
  private const val WEBP_MAX_DIMENSION = 16_383
  private const val MIN_LOSSLESS_COMPRESS_BYTES = 110 * 1024
  private const val MIN_JPEG_COMPRESS_BYTES = 240 * 1024
  private const val MIN_WEBP_COMPRESS_BYTES = 650 * 1024
  private const val MAX_KEEP_RATIO = 0.85

  fun shouldAttemptCompression(
    ext: String,
    sizeBytes: Int,
    enabled: Boolean,
  ): Boolean {
    if (!enabled) return false
    return when (ext.lowercase(Locale.US)) {
      "png", "bmp" -> sizeBytes >= MIN_LOSSLESS_COMPRESS_BYTES
      "jpg", "jpeg" -> sizeBytes >= MIN_JPEG_COMPRESS_BYTES
      "webp" -> sizeBytes >= MIN_WEBP_COMPRESS_BYTES
      else -> false
    }
  }

  fun selectBestPayload(
    originalBytes: ByteArray,
    originalExt: String,
    candidateBytes: ByteArray?,
    candidateExt: String,
  ): Pair<String, ByteArray> {
    if (candidateBytes == null || candidateBytes.size < 64) {
      return originalExt to originalBytes
    }
    val threshold = (originalBytes.size * MAX_KEEP_RATIO).toInt()
    return if (candidateBytes.size <= threshold) {
      candidateExt to candidateBytes
    } else {
      originalExt to originalBytes
    }
  }

  /**
   * Re-encodes oversized static comic images into high-quality WebP (quality 92) at
   * 100% original pixel resolution (explicitly disabling density scaling and checking
   * WebP's 16,383px dimension cap), keeping the compressed output only when it decodes
   * back to identical pixel dimensions and yields >= 15% space savings.
   */
  fun optimizeForArchive(
    bytes: ByteArray,
    originalExt: String,
    enabled: Boolean = true,
    quality: Int = DEFAULT_WEBP_QUALITY,
  ): Pair<String, ByteArray> {
    val cleanExt = originalExt.lowercase(Locale.US)
    if (!shouldAttemptCompression(cleanExt, bytes.size, enabled)) {
      return cleanExt to bytes
    }

    var bmp: Bitmap? = null
    return try {
      val bounds =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
          inScaled = false
        }
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
      val srcW = bounds.outWidth
      val srcH = bounds.outHeight
      if (srcW <= 0 || srcH <= 0 || srcW > WEBP_MAX_DIMENSION || srcH > WEBP_MAX_DIMENSION) {
        return cleanExt to bytes
      }

      val opts =
        BitmapFactory.Options().apply {
          inSampleSize = 1
          inScaled = false
          inDensity = 0
          inTargetDensity = 0
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
      bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return cleanExt to bytes
      if (bmp.width != srcW || bmp.height != srcH) {
        return cleanExt to bytes
      }

      val baos = ByteArrayOutputStream(bytes.size / 2)
      @Suppress("DEPRECATION")
      val format =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          Bitmap.CompressFormat.WEBP_LOSSY
        } else {
          Bitmap.CompressFormat.WEBP
        }
      val ok = bmp.compress(format, quality.coerceIn(85, 98), baos)
      if (!ok) {
        return cleanExt to bytes
      }
      val candidate = baos.toByteArray()
      // Verify re-encoded output decodes cleanly at exact original dimensions (never stretched/clipped)
      val verify =
        BitmapFactory.Options().apply {
          inJustDecodeBounds = true
          inScaled = false
        }
      BitmapFactory.decodeByteArray(candidate, 0, candidate.size, verify)
      if (verify.outWidth != srcW || verify.outHeight != srcH) {
        return cleanExt to bytes
      }
      selectBestPayload(bytes, cleanExt, candidate, "webp")
    } catch (_: Throwable) {
      cleanExt to bytes
    } finally {
      try {
        bmp?.recycle()
      } catch (_: Throwable) {
      }
    }
  }
}
