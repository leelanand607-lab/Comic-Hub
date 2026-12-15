package com.example.scraper

import android.graphics.BitmapFactory
import android.util.Base64
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

data class VerifiedImageInfo(
  val ext: String,
  val width: Int,
  val height: Int,
)

object MangaUtils {

  private val INVALID_FILENAME_CHARS = charArrayOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')
  private val PAGE_SEGMENT_REGEX = Regex("^(pg-)?\\d+$", RegexOption.IGNORE_CASE)
  private val TIP_REGEX = Regex("\\(\\s*(\\d+)\\s*/\\s*(\\d+)\\s*\\)")
  private val TARGET_CHAPTER_NUM_REGEX = Regex("(\\d+(?:\\.\\d+)?)")
  private val VOLUME_PREFIX_REGEX = Regex("\\b(?:vol(?:ume)?|v|season|s)[.\\s_-]*\\d+(?:\\.\\d+)?\\b", RegexOption.IGNORE_CASE)
  private val EXPLICIT_CHAPTER_REGEX =
    Regex("(?:\\bch(?:apter|ap)?|\\bep(?:isode)?|\\bc\\.|#)[.\\s_:-]*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
  private val URL_CHAPTER_REGEX =
    Regex("(?:ch(?:apter|ap)?|ep(?:isode)?|c)[-_.]?(\\d+(?:\\.\\d+)?)(?![0-9])", RegexOption.IGNORE_CASE)
  private val MAX_REALISTIC_CHAPTER_NUMBER = 99_999.0
  private const val MAX_SAFE_FILENAME_LEN = 160

  fun sanitizeFilename(name: String?): String {
    if (name.isNullOrBlank()) return "Unknown"
    val sb = StringBuilder(minOf(name.length, MAX_SAFE_FILENAME_LEN))
    for (ch in name) {
      if (sb.length >= MAX_SAFE_FILENAME_LEN) break
      sb.append(if (ch in INVALID_FILENAME_CHARS || ch.code < 32 || ch.code == 127) '_' else ch)
    }
    var cleaned = sb.toString().trim().trimStart('.').trimEnd('.', ' ')
    while (".." in cleaned) {
      cleaned = cleaned.replace("..", "_")
    }
    cleaned = cleaned.trim().trimStart('.').trimEnd('.', ' ')
    return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "Unknown" else cleaned
  }

  fun parseTargetStopChapter(input: String?): Double? {
    if (input.isNullOrBlank()) return null
    val cleaned = input.trim().replace(',', '.')
    val match = TARGET_CHAPTER_NUM_REGEX.find(cleaned) ?: return null
    val value = match.groupValues[1].toDoubleOrNull() ?: return null
    return if (value >= 0.0 && value <= MAX_REALISTIC_CHAPTER_NUMBER) value else null
  }

  /**
   * Extracts a realistic human-readable chapter number (supports integers & decimals like 50 or 45.5).
   * Always prioritizes the rendered DOM chapter label over the URL because sites like MangaGo
   * embed opaque 7-digit internal IDs in chapter URLs (e.g. `/chapter-1202428/1/`).
   */
  fun extractChapterNumber(chapterTitle: String?, url: String?): Double? {
    val title = chapterTitle?.trim().orEmpty()
    if (title.isNotEmpty() && !title.startsWith("Unknown", ignoreCase = true)) {
      val explicit = EXPLICIT_CHAPTER_REGEX.find(title)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
      if (explicit != null && explicit <= MAX_REALISTIC_CHAPTER_NUMBER) {
        return explicit
      }
      val withoutVol = VOLUME_PREFIX_REGEX.replace(title, " ")
      val numbers =
        TARGET_CHAPTER_NUM_REGEX.findAll(withoutVol)
          .mapNotNull { it.groupValues[1].toDoubleOrNull() }
          .filter { it <= MAX_REALISTIC_CHAPTER_NUMBER }
          .toList()
      if (numbers.isNotEmpty()) {
        return numbers.first()
      }
    }

    if (!url.isNullOrBlank()) {
      val path =
        try {
          URI(url).path ?: url
        } catch (_: Exception) {
          url
        }
      val parts = path.split('/').filter { it.isNotBlank() }.toMutableList()
      if (parts.isNotEmpty() && PAGE_SEGMENT_REGEX.matches(parts.last())) {
        parts.removeAt(parts.lastIndex)
      }
      for (segment in parts.asReversed()) {
        val cleanedSeg = VOLUME_PREFIX_REGEX.replace(segment, " ")
        val explicitUrlMatch =
          URL_CHAPTER_REGEX.findAll(cleanedSeg)
            .mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .firstOrNull { it <= MAX_REALISTIC_CHAPTER_NUMBER }
        if (explicitUrlMatch != null) return explicitUrlMatch
      }
    }
    return null
  }

  /**
   * Returns true when [target] appears as a chapter number in [chapterTitle] or [url],
   * or when ascending chapters cross past [target] after seeing a lower chapter number
   * (avoiding false positives from 4-digit release years like "2024 Special").
   */
  fun doesChapterMatchTargetNumber(
    chapterTitle: String?,
    url: String?,
    target: Double,
    hasSeenPriorLowerChapter: Boolean = false,
  ): Boolean {
    val eps = 1e-4
    val title = chapterTitle?.trim().orEmpty()
    if (title.isNotEmpty() && !title.startsWith("Unknown", ignoreCase = true)) {
      val explicitMatches =
        EXPLICIT_CHAPTER_REGEX.findAll(title)
          .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
          .filter { it <= MAX_REALISTIC_CHAPTER_NUMBER }
          .toList()
      if (explicitMatches.any { kotlin.math.abs(it - target) < eps }) {
        return true
      }

      val withoutVol = VOLUME_PREFIX_REGEX.replace(title, " ")
      val titleNumbers =
        TARGET_CHAPTER_NUM_REGEX.findAll(withoutVol)
          .mapNotNull { it.groupValues[1].toDoubleOrNull() }
          .filter { it <= MAX_REALISTIC_CHAPTER_NUMBER }
          .filter { num ->
            val looksLikeYear = num in 1900.0..2099.0 && num % 1.0 == 0.0
            !looksLikeYear || target >= 1900.0
          }
          .toList()
      if (titleNumbers.any { kotlin.math.abs(it - target) < eps }) {
        return true
      }
    }

    val extracted = extractChapterNumber(chapterTitle, url) ?: return false
    if (kotlin.math.abs(extracted - target) < eps) return true
    val extractedLooksLikeYear =
      extracted in 1900.0..2099.0 && extracted % 1.0 == 0.0 && target < 1900.0
    if (hasSeenPriorLowerChapter && !extractedLooksLikeYear && extracted > target - eps) {
      return true
    }
    return false
  }

  /**
   * Returns true if [targetChapter] has already been scanned in the active run (either exact match
   * or lower than the highest scanned chapter while running), or is behind the currently opened
   * browser chapter before starting.
   */
  fun isStopChapterAlreadyScanned(
    targetChapter: Double?,
    scannedChapterNumbers: Set<Double>,
    isRunning: Boolean,
    browserPageTitle: String = "",
    browserUrl: String = "",
  ): Boolean {
    if (targetChapter == null) return false
    val eps = 1e-4
    if (scannedChapterNumbers.any { kotlin.math.abs(it - targetChapter) < eps }) {
      return true
    }
    val maxScanned = scannedChapterNumbers.maxOrNull()
    if (isRunning && maxScanned != null && targetChapter < maxScanned - eps) {
      return true
    }
    if (!isRunning && browserUrl.isNotBlank()) {
      val currentBrowserChapter = extractChapterNumber(browserPageTitle, browserUrl)
      if (currentBrowserChapter != null && targetChapter < currentBrowserChapter - eps) {
        return true
      }
    }
    return false
  }

  private val UNDERSCORE_AUTHORITY_HOST_REGEX =
    Regex("^[A-Za-z0-9](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9])?)+$")

  private fun parseSafeAuthorityHost(uri: URI): String? {
    if (!uri.userInfo.isNullOrEmpty()) return null
    val stdHost = uri.host
    if (!stdHost.isNullOrBlank()) return stdHost
    val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
    if ('@' in rawAuthority) return null
    val colonIdx = rawAuthority.lastIndexOf(':')
    val hostPart =
      if (colonIdx > 0 && ']' !in rawAuthority) {
        val portStr = rawAuthority.substring(colonIdx + 1)
        val port = portStr.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        rawAuthority.substring(0, colonIdx)
      } else {
        rawAuthority
      }
    return if (UNDERSCORE_AUTHORITY_HOST_REGEX.matches(hostPart)) hostPart else null
  }

  fun isSafeHttpUrl(url: String?, allowHttp: Boolean = true): Boolean {
    if (url.isNullOrBlank()) return false
    val trimmed = url.trim()
    if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
    return try {
      val uri = URI(trimmed)
      val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
      if (scheme != "https" && !(allowHttp && scheme == "http")) return false
      parseSafeAuthorityHost(uri) != null
    } catch (_: Exception) {
      false
    }
  }

  fun isHttpsUrl(url: String?): Boolean = isSafeHttpUrl(url, allowHttp = false)

  fun extractHost(url: String?): String {
    if (url.isNullOrBlank()) return ""
    return try {
      parseSafeAuthorityHost(URI(url.trim()))?.lowercase(Locale.US) ?: ""
    } catch (_: Exception) {
      ""
    }
  }

  fun isSameOrSubdomainHost(url: String?, domain: String): Boolean {
    val host = extractHost(url)
    val cleanDomain = domain.lowercase(Locale.US).trim('.')
    if (host.isEmpty() || cleanDomain.isEmpty()) return false
    return host == cleanDomain || host.endsWith(".$cleanDomain")
  }

  fun shouldForwardCookiesOnRedirect(originalUrl: String, targetUrl: String): Boolean {
    if (!isSafeHttpUrl(targetUrl, allowHttp = false)) return false
    val origHost = extractHost(originalUrl)
    val targetHost = extractHost(targetUrl)
    if (origHost.isEmpty() || targetHost.isEmpty()) return false
    if (origHost == targetHost) return true
    val origBase = registrableDomainHint(origHost)
    val targetBase = registrableDomainHint(targetHost)
    return origBase.isNotEmpty() && origBase == targetBase
  }

  private fun registrableDomainHint(host: String): String {
    val parts = host.trim('.').split('.').filter { it.isNotEmpty() }
    if (parts.size < 2) return ""
    return "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
  }

  fun isDisallowedInetAddress(addr: InetAddress): Boolean {
    if (addr.isAnyLocalAddress ||
      addr.isLoopbackAddress ||
      addr.isLinkLocalAddress ||
      addr.isSiteLocalAddress ||
      addr.isMulticastAddress
    ) {
      return true
    }
    val bytes = addr.address
    if (addr is Inet4Address && bytes.size == 4) {
      val b0 = bytes[0].toInt() and 0xFF
      val b1 = bytes[1].toInt() and 0xFF
      // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 198.18.0.0/15 (benchmark)
      if (b0 == 0 || (b0 == 100 && b1 in 64..127) || (b0 == 198 && b1 in 18..19)) {
        return true
      }
    } else if (addr is Inet6Address && bytes.size == 16) {
      val firstByte = bytes[0].toInt() and 0xFF
      // fc00::/7 Unique Local IPv6 Unicast
      if ((firstByte and 0xFE) == 0xFC) return true
    }
    return false
  }

  fun chapterKey(url: String): String {
    val path =
      try {
        URI(url).path ?: ""
      } catch (_: Exception) {
        url
      }
    val parts = path.split('/').filter { it.isNotBlank() }.toMutableList()
    if (parts.isNotEmpty() && PAGE_SEGMENT_REGEX.matches(parts.last())) {
      parts.removeAt(parts.lastIndex)
    }
    return parts.lastOrNull() ?: url
  }

  fun normalizePageUrl(url: String?): String {
    if (url.isNullOrBlank()) return ""
    return url.trim().substringBefore('#').trimEnd('/')
  }

  fun parseTip(tip: String?): Pair<Int?, Int?> {
    if (tip.isNullOrBlank()) return null to null
    val match = TIP_REGEX.find(tip) ?: return null to null
    return match.groupValues[1].toIntOrNull() to match.groupValues[2].toIntOrNull()
  }

  fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
    val trimmed = relativeOrAbsolute.trim().replace(" ", "%20")
    if (
      trimmed.startsWith("data:", ignoreCase = true) ||
        trimmed.startsWith("blob:", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
      return trimmed
    }
    if (trimmed.startsWith("//")) {
      val scheme = if (baseUrl.startsWith("http://", ignoreCase = true)) "http:" else "https:"
      return scheme + trimmed
    }
    return try {
      URI(baseUrl).resolve(trimmed).toString()
    } catch (_: Exception) {
      trimmed
    }
  }

  fun decodeDataUri(dataUri: String): ByteArray? {
    if (!dataUri.startsWith("data:", ignoreCase = true)) return null
    val commaIdx = dataUri.indexOf(',')
    if (commaIdx <= 0) return null
    val meta = dataUri.substring(0, commaIdx).lowercase(Locale.US)
    val payload = dataUri.substring(commaIdx + 1)
    if (!meta.contains(";base64")) return null
    return try {
      Base64.decode(payload, Base64.DEFAULT)
    } catch (_: Exception) {
      null
    }
  }

  private fun detectMagicFormat(data: ByteArray): String? {
    if (data.size < 12) return null
    // JPEG
    if (data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() && data[2] == 0xFF.toByte()) {
      return "jpg"
    }
    // PNG
    if (
      data[0] == 0x89.toByte() &&
        data[1] == 0x50.toByte() &&
        data[2] == 0x4E.toByte() &&
        data[3] == 0x47.toByte() &&
        data[4] == 0x0D.toByte() &&
        data[5] == 0x0A.toByte() &&
        data[6] == 0x1A.toByte() &&
        data[7] == 0x0A.toByte()
    ) {
      return "png"
    }
    // WEBP (RIFF....WEBP)
    if (
      data[0] == 'R'.code.toByte() &&
        data[1] == 'I'.code.toByte() &&
        data[2] == 'F'.code.toByte() &&
        data[3] == 'F'.code.toByte() &&
        data[8] == 'W'.code.toByte() &&
        data[9] == 'E'.code.toByte() &&
        data[10] == 'B'.code.toByte() &&
        data[11] == 'P'.code.toByte()
    ) {
      return "webp"
    }
    // GIF
    if (
      data[0] == 'G'.code.toByte() &&
        data[1] == 'I'.code.toByte() &&
        data[2] == 'F'.code.toByte() &&
        data[3] == '8'.code.toByte()
    ) {
      return "gif"
    }
    // AVIF (....ftypavif / ....ftypavis)
    if (
      data[4] == 'f'.code.toByte() &&
        data[5] == 't'.code.toByte() &&
        data[6] == 'y'.code.toByte() &&
        data[7] == 'p'.code.toByte()
    ) {
      val brand = String(data, 8, 4, Charsets.US_ASCII)
      if (brand == "avif" || brand == "avis") return "avif"
    }
    // BMP
    if (data[0] == 'B'.code.toByte() && data[1] == 'M'.code.toByte()) {
      return "bmp"
    }
    return null
  }

  private fun hasJpegEoi(data: ByteArray): Boolean {
    val start = (data.size - 64).coerceAtLeast(2)
    for (i in data.size - 2 downTo start) {
      if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD9.toByte()) {
        return true
      }
    }
    return false
  }

  private fun hasPngIend(data: ByteArray): Boolean {
    val start = (data.size - 32).coerceAtLeast(8)
    for (i in data.size - 4 downTo start) {
      if (
        data[i] == 'I'.code.toByte() &&
          data[i + 1] == 'E'.code.toByte() &&
          data[i + 2] == 'N'.code.toByte() &&
          data[i + 3] == 'D'.code.toByte()
      ) {
        return true
      }
    }
    return false
  }

  /**
   * Strict binary + header verification for scraped comic panels.
   * Rejects HTML/JSON error pages, truncated JPEG/PNG files, 1x1 tracking pixels,
   * and undecodable payloads so corrupted slices trigger automatic in-place retries.
   */
  fun verifyImagePayload(data: ByteArray?, minDimensionPx: Int = 32): VerifiedImageInfo? {
    if (data == null || data.size < 32) return null
    val ext = detectMagicFormat(data) ?: return null

    if (ext == "jpg" && !hasJpegEoi(data)) return null
    if (ext == "png" && !hasPngIend(data)) return null
    if (ext == "webp" && data.size >= 12) {
      val riffLen =
        (data[4].toInt() and 0xFF) or
          ((data[5].toInt() and 0xFF) shl 8) or
          ((data[6].toInt() and 0xFF) shl 16) or
          ((data[7].toInt() and 0xFF) shl 24)
      if (riffLen > 0 && data.size + 16 < riffLen + 8) {
        return null
      }
    }

    val decodedBounds =
      try {
        val opts =
          BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
            inDensity = 0
            inTargetDensity = 0
          }
        BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        opts.outWidth to opts.outHeight
      } catch (_: Throwable) {
        // Plain JVM unit test environments without Android runtime stubs
        return VerifiedImageInfo(ext = ext, width = 0, height = 0)
      }

    val w = decodedBounds.first
    val h = decodedBounds.second
    if (w > 0 && h > 0) {
      if (w < minDimensionPx || h < minDimensionPx) return null
      return VerifiedImageInfo(ext = ext, width = w, height = h)
    }

    // AVIF decoding may not be supported in BitmapFactory on Android < 12; accept valid magic if >= 128 B
    if (ext == "avif" && data.size >= 128) {
      return VerifiedImageInfo(ext = ext, width = 0, height = 0)
    }
    return null
  }

  fun isValidImage(data: ByteArray?): Boolean = verifyImagePayload(data) != null

  fun sniffExtension(data: ByteArray, url: String): String {
    detectMagicFormat(data)?.let { return it }
    if (url.startsWith("data:image/png", ignoreCase = true)) return "png"
    if (url.startsWith("data:image/webp", ignoreCase = true)) return "webp"
    val path =
      try {
        URI(url).path ?: ""
      } catch (_: Exception) {
        ""
      }
    val ext = path.substringAfterLast('.', "").lowercase(Locale.US)
    return if (ext in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")) ext else "jpg"
  }

  fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.2f MB", mb)
  }

  fun formatDuration(millis: Long): String {
    val safeMs = millis.coerceAtLeast(0L)
    if (safeMs < 1000L) {
      return String.format(Locale.US, "%.2fs", safeMs / 1000.0)
    }
    val totalSeconds = safeMs / 1000.0
    if (totalSeconds < 60.0) {
      return String.format(Locale.US, "%.1fs", totalSeconds)
    }
    val wholeSec = (safeMs / 1000L)
    val hours = wholeSec / 3600L
    val mins = (wholeSec % 3600L) / 60L
    val secs = wholeSec % 60L
    return if (hours > 0L) {
      String.format(Locale.US, "%dh %02dm %02ds", hours, mins, secs)
    } else {
      String.format(Locale.US, "%dm %02ds", mins, secs)
    }
  }

  fun formatSpeed(bytes: Long, millis: Long): String {
    if (bytes <= 0L) return "0 B/s"
    val seconds = (millis.coerceAtLeast(1L)) / 1000.0
    val bytesPerSec = bytes / seconds
    return when {
      bytesPerSec < 1024.0 -> String.format(Locale.US, "%.0f B/s", bytesPerSec)
      bytesPerSec < 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
      else -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
    }
  }

  fun isLikelySeriesOverviewUrl(url: String?): Boolean {
    if (url.isNullOrBlank() || !isSafeHttpUrl(url)) return false
    val path =
      try {
        URI(url.trim()).path?.lowercase(Locale.US) ?: ""
      } catch (_: Exception) {
        url.lowercase(Locale.US)
      }
    if (path.isBlank() || path == "/") return false
    // Chapter pages usually contain chapter-N, ch-N, ep-N, /pg-N, or trailing numeric page segments
    val hasChapterMarker =
      Regex("(?:^|[/_.\\-])(?:chapter|chap|ch|ep|episode)[-_./]?\\d+", RegexOption.IGNORE_CASE)
        .containsMatchIn(path) ||
        Regex("(?:^|/)pg-\\d+(?:/|$)", RegexOption.IGNORE_CASE).containsMatchIn(path) ||
        Regex("/read-manga/[^/]+/[^/]+/.+", RegexOption.IGNORE_CASE).containsMatchIn(path)
    if (hasChapterMarker) return false
    return path.contains("/read-manga/") ||
      path.contains("/manga/") ||
      path.contains("/series/") ||
      path.contains("/comic/") ||
      path.contains("/title/") ||
      path.contains("/webtoon/")
  }

  // ---------------- JS Snippets ----------------

  private const val COLLECT_IMAGES_HELPER =
    """
    const bad = /ajax-loader|blank\.gif|spacer\.|^data:image\/gif|^data:image\/svg\+xml|loading\.|spinner|placeholder|avatar|favicon|logo|1x1\.|pixel\.|transparent\./i;
    const lowResHint = /\/thumb[_\/-]|blur_|placeholder|loading|mini_|preview_/i;
    const pickBestSrcset = (raw) => {
      if (!raw || typeof raw !== 'string') return '';
      let bestUrl = '';
      let bestScore = -1;
      for (const part of raw.split(',')) {
        const tokens = part.trim().split(/\s+/);
        const u = (tokens[0] || '').trim();
        if (!u || bad.test(u)) continue;
        let score = 1;
        const desc = (tokens[1] || '').toLowerCase();
        if (desc.endsWith('w')) {
          score = parseFloat(desc) || 1;
        } else if (desc.endsWith('x')) {
          score = (parseFloat(desc) || 1) * 1000;
        }
        if (score > bestScore) {
          bestScore = score;
          bestUrl = u;
        }
      }
      return bestUrl;
    };
    const pickImgs = () => {
      const selectors = [
        '#pic_container img',
        '.pic_container img',
        '#_imageList img',
        '.reading-content img',
        '#readerarea img',
        '.chapter-content img',
        '#chapter-content img',
        '.container-chapter-reader img',
        'img.wp-manga-chapter-img',
        'img.manga_pic'
      ];
      for (const sel of selectors) {
        const found = Array.from(document.querySelectorAll(sel));
        if (found.length > 0) return found;
      }
      // Generic fallback: comic/webtoon panels (supports thin horizontal webtoon slices >= 60px high)
      return Array.from(document.querySelectorAll('img')).filter(img => {
        const cls = (img.className || '').toLowerCase();
        if (/avatar|icon|logo|emoji|badge|banner|thumb/.test(cls)) return false;
        const r = img.getBoundingClientRect();
        const nw = img.naturalWidth || 0;
        const nh = img.naturalHeight || 0;
        const w = Math.max(nw, r.width || 0);
        const h = Math.max(nh, r.height || 0);
        if (nw > 0 && (nw < 180 || nh < 40)) return false;
        return (w >= 220 && h >= 60) || Boolean(img.getAttribute('data-src') || img.getAttribute('data-original') || img.getAttribute('data-lazy-src'));
      });
    };
    const getCand = (i) => {
      let pictureSet = '';
      if (i.parentElement && i.parentElement.tagName === 'PICTURE') {
        const srcEl = i.parentElement.querySelector('source[srcset], source[data-srcset]');
        if (srcEl) {
          pictureSet = pickBestSrcset(srcEl.getAttribute('srcset') || srcEl.getAttribute('data-srcset'));
        }
      }
      const attrSrcset = pickBestSrcset(i.getAttribute('data-srcset') || i.getAttribute('srcset'));
      // Prioritize explicit HD / lazy-load attributes before placeholder/thumbnail src
      const hdCands = [
        pictureSet,
        attrSrcset,
        i.getAttribute('data-full-src'),
        i.getAttribute('data-original'),
        i.getAttribute('data-hi-res-src'),
        i.getAttribute('data-raw-src'),
        i.getAttribute('data-src'),
        i.getAttribute('data-lazy-src'),
        i.getAttribute('data-url'),
        i.getAttribute('data-cfsrc'),
        i.getAttribute('data-echo'),
        i.getAttribute('data-img')
      ];
      const hdHit = hdCands.find(c => c && c.trim() && !bad.test(c.trim()));
      if (hdHit) return hdHit.trim();
      const fallbacks = [i.currentSrc, i.getAttribute('src')];
      const fbHit = fallbacks.find(c => c && c.trim() && !bad.test(c.trim()) && !lowResHint.test(c.trim()));
      if (fbHit) return fbHit.trim();
      const anyHit = fallbacks.find(c => c && c.trim() && !bad.test(c.trim()));
      return anyHit ? anyHit.trim() : null;
    };
    """

  val JS_IMAGE_INFO =
    """
    (() => {
      $COLLECT_IMAGES_HELPER
      const imgs = pickImgs();
      const urls = [];
      let placeholders = 0;
      let loading = 0;
      for (const i of imgs) {
        const good = getCand(i);
        if (good) {
          urls.push(good);
          if (i.getAttribute('src') && !i.complete) {
            loading++;
          }
        } else {
          placeholders++;
        }
      }
      if (urls.length === 0) {
        const canvases = Array.from(document.querySelectorAll('#pic_container canvas, .pic_container canvas, #viewer canvas, #_imageList canvas, .reading-content canvas'));
        for (const cv of canvases) {
          if (cv.width > 100 && cv.height > 60) {
            try {
              let d = cv.toDataURL('image/webp', 0.96);
              if (!d || !d.startsWith('data:image/webp')) {
                d = cv.toDataURL('image/png');
              }
              if (d && d.length > 200) urls.push(d);
            } catch (_) {}
          }
        }
        return JSON.stringify({ urls: urls, placeholders: 0, loading: 0, total: Math.max(urls.length, canvases.length) });
      }
      return JSON.stringify({ urls: urls, placeholders: placeholders, loading: loading, total: imgs.length });
    })();
    """.trimIndent()

  val JS_PANEL_SNAPSHOT =
    """
    (() => {
      $COLLECT_IMAGES_HELPER
      const containerSelectors = [
        '#pic_container',
        '.pic_container',
        '#_imageList',
        '.reading-content',
        '#readerarea',
        '.chapter-content',
        '#chapter-content',
        '.container-chapter-reader',
        '#viewer'
      ];
      let root = null;
      for (const sel of containerSelectors) {
        const el = document.querySelector(sel);
        if (el && el.querySelectorAll('img, canvas').length > 0) {
          root = el;
          break;
        }
      }
      const isVisible = (el) => {
        if (!el) return false;
        const st = window.getComputedStyle(el);
        if (!st) return true;
        if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') <= 0.01) return false;
        return true;
      };
      const isCanvasPainted = (cv) => {
        if (!cv || cv.width < 80 || cv.height < 32) return false;
        try {
          const ctx = cv.getContext('2d');
          if (!ctx) return true;
          const samples = [
            [0.2, 0.2], [0.5, 0.2], [0.8, 0.2],
            [0.2, 0.5], [0.5, 0.5], [0.8, 0.5],
            [0.2, 0.8], [0.5, 0.8], [0.8, 0.8]
          ];
          for (const [fx, fy] of samples) {
            const x = Math.min(cv.width - 1, Math.max(0, Math.floor(cv.width * fx)));
            const y = Math.min(cv.height - 1, Math.max(0, Math.floor(cv.height * fy)));
            const px = ctx.getImageData(x, y, 1, 1).data;
            if (px[3] > 5) return true;
          }
          return false;
        } catch (_) {
          // Cross-origin tainted canvas still has painted pixels even if getImageData throws
          return true;
        }
      };

      const nodes = root
        ? Array.from(root.querySelectorAll('img, canvas'))
        : Array.from(document.querySelectorAll('img, canvas')).filter(el => {
            if (el.tagName === 'CANVAS') {
              return el.width >= 160 && el.height >= 40;
            }
            const cls = (el.className || '').toLowerCase();
            if (/avatar|icon|logo|emoji|badge|banner|thumb/.test(cls)) return false;
            const r = el.getBoundingClientRect();
            const nw = el.naturalWidth || 0;
            const nh = el.naturalHeight || 0;
            const w = Math.max(nw, r.width || 0);
            const h = Math.max(nh, r.height || 0);
            if (nw > 0 && (nw < 180 || nh < 40)) return false;
            return (w >= 220 && h >= 60) || Boolean(el.getAttribute('data-src') || el.getAttribute('data-original') || el.getAttribute('data-lazy-src'));
          });

      const visibleCanvases = nodes.filter(n => n.tagName === 'CANVAS' && isVisible(n) && n.width >= 80 && n.height >= 32);
      const canvasParents = new Set(visibleCanvases.map(c => c.parentElement).filter(Boolean));
      let nextCid = window.__comichubCidSeq || 0;

      const panels = [];
      let placeholders = 0;
      let unloaded = 0;
      let totalSlots = 0;
      let canvasCount = 0;

      for (const el of nodes) {
        if (el.tagName === 'CANVAS') {
          if (!isVisible(el)) continue;
          const r = el.getBoundingClientRect();
          const w = el.width || Math.round(r.width || 0);
          const h = el.height || Math.round(r.height || 0);
          if (w < 80 || h < 32) continue;
          let cid = el.getAttribute('data-comichub-cid');
          if (!cid) {
            cid = 'ch_cv_' + (nextCid++);
            el.setAttribute('data-comichub-cid', cid);
          }
          const ready = isCanvasPainted(el);
          totalSlots++;
          canvasCount++;
          if (!ready) unloaded++;
          panels.push({
            kind: 'canvas',
            src: '',
            canvasId: cid,
            width: w,
            height: h,
            ready: ready
          });
        } else {
          // Skip hidden/replaced <img> elements when a descrambled <canvas> renders this slot
          if (!isVisible(el)) continue;
          if (el.parentElement && canvasParents.has(el.parentElement)) {
            const sibCanvas = el.parentElement.querySelector('canvas');
            if (sibCanvas && isVisible(sibCanvas) && sibCanvas.width >= 80 && sibCanvas.height >= 32) {
              continue;
            }
          }
          const cls = (el.className || '').toLowerCase();
          if (/avatar|icon|logo|emoji|badge|banner|thumb/.test(cls)) continue;
          totalSlots++;
          const src = getCand(el);
          const nw = el.naturalWidth || 0;
          const nh = el.naturalHeight || 0;
          const r = el.getBoundingClientRect();
          const w = nw || Math.round(r.width || 0);
          const h = nh || Math.round(r.height || 0);
          if (!src) {
            placeholders++;
            continue;
          }
          const isBlobOrData = /^blob:|^data:/i.test(src);
          const loadingNow = isBlobOrData && Boolean(el.getAttribute('src')) && !el.complete;
          if (loadingNow) unloaded++;
          const ready = isBlobOrData ? (el.complete && nw >= 32 && nh >= 32) : true;
          panels.push({
            kind: 'img',
            src: src,
            canvasId: '',
            width: w,
            height: h,
            ready: ready
          });
        }
      }

      window.__comichubCidSeq = nextCid;
      const scrollHeight = Math.max(
        document.body ? document.body.scrollHeight : 0,
        document.documentElement ? document.documentElement.scrollHeight : 0
      );
      const viewportHeight = window.innerHeight || document.documentElement.clientHeight || 800;
      const scrollY = window.scrollY || window.pageYOffset || 0;

      return JSON.stringify({
        panels: panels,
        placeholders: placeholders,
        unloaded: unloaded,
        totalSlots: totalSlots,
        scrollHeight: scrollHeight,
        viewportHeight: viewportHeight,
        scrollY: scrollY,
        canvasCount: canvasCount
      });
    })();
    """.trimIndent()

  fun jsScrollToY(yPx: Int): String =
    """
    (() => {
      window.scrollTo(0, $yPx);
      window.dispatchEvent(new Event('scroll'));
      window.dispatchEvent(new Event('resize'));
    })();
    """.trimIndent()

  fun jsScrollCanvasIntoView(canvasId: String): String {
    val quoted = org.json.JSONObject.quote(canvasId)
    return """
      (() => {
        const cv = document.querySelector('canvas[data-comichub-cid=' + $quoted + ']');
        if (cv) {
          try { cv.scrollIntoView({ block: 'center' }); } catch (_) {}
          window.dispatchEvent(new Event('scroll'));
          return true;
        }
        return false;
      })();
    """.trimIndent()
  }

  fun jsCaptureCanvasById(requestId: String, canvasId: String): String {
    val reqQuoted = org.json.JSONObject.quote(requestId)
    val cidQuoted = org.json.JSONObject.quote(canvasId)
    return """
      (() => {
        const reqId = $reqQuoted;
        const cid = $cidQuoted;
        try {
          const cv = document.querySelector('canvas[data-comichub-cid=' + JSON.stringify(cid) + ']');
          if (!cv || cv.width < 32 || cv.height < 32) {
            window.PanelRipBridge.onFetchResult(reqId, null);
            return;
          }
          let dataUrl = '';
          if (cv.width <= 16383 && cv.height <= 16383) {
            dataUrl = cv.toDataURL('image/webp', 0.97);
            if (!dataUrl || !dataUrl.startsWith('data:image/webp')) {
              dataUrl = cv.toDataURL('image/png');
            }
          } else {
            dataUrl = cv.toDataURL('image/jpeg', 0.96);
          }
          const idx = dataUrl ? dataUrl.indexOf(',') : -1;
          if (idx > 0) {
            window.PanelRipBridge.onFetchResult(reqId, dataUrl.substring(idx + 1));
            return;
          }
        } catch (_) {}
        window.PanelRipBridge.onFetchResult(reqId, null);
      })();
    """.trimIndent()
  }

  fun jsNudge(step: Int): String =
    """
    (() => {
      const step = $step;
      $COLLECT_IMAGES_HELPER
      const imgs = pickImgs();
      const canvases = Array.from(document.querySelectorAll('#pic_container canvas, .pic_container canvas, #viewer canvas, #_imageList canvas, .reading-content canvas'));
      const targets = imgs.concat(canvases);
      const unloaded = targets.filter(el => {
        if (el.tagName === 'CANVAS') return el.width < 80 || el.height < 32;
        return !getCand(el) || (!el.complete && el.getAttribute('src'));
      });
      if (unloaded.length > 0) {
        unloaded[step % unloaded.length].scrollIntoView({ block: 'center' });
      } else if (targets.length > 0) {
        targets[step % targets.length].scrollIntoView({ block: 'center' });
      }
      window.dispatchEvent(new Event('scroll'));
      window.dispatchEvent(new Event('resize'));
      return targets.length;
    })();
    """.trimIndent()

  fun jsSweepTo(frac: Double): String =
    """
    (() => {
      const h = Math.max(
        document.body ? document.body.scrollHeight : 0,
        document.documentElement ? document.documentElement.scrollHeight : 0
      );
      window.scrollTo(0, Math.floor(h * $frac));
      window.dispatchEvent(new Event('scroll'));
    })();
    """.trimIndent()

  val JS_PAGE_META =
    """
    (() => {
      const s = document.querySelector('#series, .series-title, h1.entry-title, .manga-title a, .subj');
      const c = document.querySelector('#dropdown-chapter-page, .chapter-title, .subj_num, h1.chapter-title');
      let seriesText = s ? (s.textContent || '') : '';
      let chapterText = c ? (c.textContent || '') : '';
      if (!seriesText.trim() && document.title) {
        seriesText = document.title.split('|')[0].split('-')[0].trim();
      }
      return JSON.stringify({
        series: seriesText,
        chapter: chapterText
      });
    })();
    """.trimIndent()

  val JS_SERIES_SOURCE_URL =
    """
    (() => {
      const selectors = [
        '#series a[href]',
        'a#series[href]',
        '.manga-title a[href]',
        '.series-title a[href]',
        '.breadcrumb a[href*="/read-manga/"]',
        '.breadcrumb a[href*="/manga/"]',
        '.breadcrumb a[href*="/series/"]',
        '.breadcrumb a[href*="/comic/"]',
        '.breadcrumb a[href*="/title/"]',
        'nav.breadcrumb a[href]',
        'ol.breadcrumb a[href]',
        'a.series-link[href]'
      ];
      for (const sel of selectors) {
        const nodes = Array.from(document.querySelectorAll(sel));
        for (const a of nodes) {
          const href = (a.href || a.getAttribute('href') || '').trim();
          if (!href || href === '#' || href.toLowerCase().startsWith('javascript')) continue;
          if (/\/(chapter|chap|ch|ep|episode)[-_./]?\d+/i.test(href)) continue;
          if (/\/home\/|\/genre\/|\/search\/|\/tag\//i.test(href)) continue;
          return href;
        }
      }
      const canonical = document.querySelector('link[rel="canonical"]');
      if (canonical && canonical.href && !/\/(chapter|chap|ch|ep|episode)[-_./]?\d+/i.test(canonical.href)) {
        return canonical.href;
      }
      return window.location.href || '';
    })();
    """.trimIndent()

  val JS_SERIES_DETAILS =
    """
    (() => {
      const clean = (s) => (s || '').replace(/\s+/g, ' ').trim();
      const seriesEl = document.querySelector('#series, .w-title h1, .manga-title h1, .detail_header .subj, h1.entry-title, h1');
      let title = clean(seriesEl ? seriesEl.textContent : '');
      if (!title && document.title) {
        title = clean(document.title.split('|')[0].split(' - ')[0]);
      }

      const coverEl = document.querySelector('.left.cover img, .cover img, .manga_pic img, .detail_header .thmb img, .summary_image img, img.cover');
      const ogImg = document.querySelector('meta[property="og:image"]');
      const coverUrl = (coverEl && (coverEl.getAttribute('data-original') || coverEl.getAttribute('data-src') || coverEl.getAttribute('src'))) || (ogImg ? ogImg.getAttribute('content') : '') || '';

      let author = '';
      const authorEl = document.querySelector('a[href*="/author/"], .author-content a, .manga-author, .detail_header .author');
      if (authorEl) author = clean(authorEl.textContent);

      let status = '';
      const rows = Array.from(document.querySelectorAll('.manga_info tr, .post-content_item, .info_list li, table tr'));
      for (const row of rows) {
        const txt = clean(row.textContent);
        const low = txt.toLowerCase();
        if (!status && low.includes('status')) {
          if (low.includes('ongoing')) status = 'Ongoing';
          else if (low.includes('completed')) status = 'Completed';
          else if (low.includes('hiatus')) status = 'Hiatus';
        }
        if (!author && (low.includes('author') || low.includes('artist'))) {
          author = clean(txt.replace(/^(author|artist)\(?s?\)?\s*:?\s*/i, ''));
        }
      }

      const genreEls = Array.from(document.querySelectorAll('.genres a, .genres-content a, a[href*="/genre/"], .manga_info a[href*="genre"]'));
      const genres = Array.from(new Set(genreEls.map(g => clean(g.textContent)).filter(Boolean))).slice(0, 10);

      const synEl = document.querySelector('.manga_summary, .manga-summary, .summary__content, #summary, .description-summary p, .detail_header .summary');
      const ogDesc = document.querySelector('meta[property="og:description"], meta[name="description"]');
      let synopsis = clean(synEl ? synEl.textContent : '');
      if (!synopsis && ogDesc) {
        synopsis = clean(ogDesc.getAttribute('content'));
      }
      synopsis = synopsis.replace(/^Summary\s*:?\s*/i, '');

      return JSON.stringify({
        title: title,
        coverUrl: coverUrl,
        author: author,
        status: status,
        genres: genres,
        synopsis: synopsis
      });
    })();
    """.trimIndent()

  val JS_PAGE_TIP =
    """
    (() => {
      const e = document.querySelector('.multi_pg_tip');
      return e ? (e.textContent || '').trim() : '';
    })();
    """.trimIndent()

  val JS_CLICK_NEXT =
    """
    (() => {
      const isVisible = (el) => {
        if (!el) return false;
        const st = window.getComputedStyle(el);
        return !st || (st.display !== 'none' && st.visibility !== 'hidden');
      };
      const primary = Array.from(document.querySelectorAll('a.next_page[rel="next"], a.next_page, div.next_page a, a[rel="next"], a.pg_next, a.next_chap, a.next-chap, a.btn-next'));
      const textFallback = primary.length > 0 ? [] : Array.from(document.querySelectorAll('a, button')).filter(el => {
        const t = (el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
        return t === 'next' || t === 'next page' || t === 'next chapter' || t === 'next >' || t === 'next ›' || t === 'next ep';
      });
      const allNodes = primary.concat(textFallback);
      const visibleFirst = allNodes.filter(isVisible).concat(allNodes.filter(n => !isVisible(n)));
      const curUrl = (window.location.href || '').split('#')[0].replace(/\/+$/, '');
      for (const btn of visibleFirst) {
        const href = (btn.getAttribute('href') || '').trim();
        if (btn.tagName === 'A' && (!href || href.toLowerCase().startsWith('javascript') || href === '#')) continue;
        if (btn.tagName === 'A' && btn.href) {
          const normBtn = btn.href.split('#')[0].replace(/\/+$/, '');
          if (normBtn === curUrl) continue;
        }
        if (btn.disabled || btn.classList.contains('disabled')) continue;
        try { btn.scrollIntoView({ block: 'center' }); } catch (_) {}
        try { btn.click(); return true; } catch (_) {
          try {
            btn.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
            return true;
          } catch (_) {}
        }
      }
      return false;
    })();
    """.trimIndent()

  val JS_NEXT_CHAPTER_HREF =
    """
    (() => {
      const isVisible = (el) => {
        if (!el) return false;
        const st = window.getComputedStyle(el);
        return !st || (st.display !== 'none' && st.visibility !== 'hidden');
      };
      const primary = Array.from(document.querySelectorAll('a.next_page[rel="next"], a.next_page, div.next_page a, a[rel="next"], a.pg_next, a.next_chap, a.next-chap, a.btn-next'));
      const textFallback = primary.length > 0 ? [] : Array.from(document.querySelectorAll('a')).filter(el => {
        const t = (el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
        return t === 'next' || t === 'next page' || t === 'next chapter' || t === 'next >' || t === 'next ›' || t === 'next ep';
      });
      const allNodes = primary.concat(textFallback);
      const visibleFirst = allNodes.filter(isVisible).concat(allNodes.filter(n => !isVisible(n)));
      const curUrl = (window.location.href || '').split('#')[0].replace(/\/+$/, '');
      for (const btn of visibleFirst) {
        const rawHref = (btn.getAttribute('href') || '').trim();
        if (!rawHref || rawHref.toLowerCase().startsWith('javascript') || rawHref === '#') continue;
        if (btn.disabled || btn.classList.contains('disabled')) continue;
        const resolved = (btn.href && !btn.href.endsWith('#')) ? btn.href : rawHref;
        const normRes = resolved.split('#')[0].replace(/\/+$/, '');
        if (normRes === curUrl) continue;
        return resolved;
      }
      return '';
    })();
    """.trimIndent()

  val JS_HAS_NEXT_BUTTON =
    """
    (() => {
      const primary = Array.from(document.querySelectorAll('a.next_page[rel="next"], a.next_page, div.next_page a, a[rel="next"], a.pg_next, a.next_chap, a.next-chap, a.btn-next'));
      const textFallback = primary.length > 0 ? [] : Array.from(document.querySelectorAll('a, button')).filter(el => {
        const t = (el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
        return t === 'next' || t === 'next page' || t === 'next chapter' || t === 'next >' || t === 'next ›' || t === 'next ep';
      });
      const allNodes = primary.concat(textFallback);
      const curUrl = (window.location.href || '').split('#')[0].replace(/\/+$/, '');
      for (const btn of allNodes) {
        if (btn.disabled || btn.classList.contains('disabled')) continue;
        if (btn.tagName === 'A') {
          const rawHref = (btn.getAttribute('href') || '').trim();
          if (!rawHref || rawHref.toLowerCase().startsWith('javascript') || rawHref === '#') continue;
          const resolved = (btn.href && !btn.href.endsWith('#')) ? btn.href : rawHref;
          const normRes = resolved.split('#')[0].replace(/\/+$/, '');
          if (normRes === curUrl) continue;
        }
        return true;
      }
      return false;
    })();
    """.trimIndent()

  fun shouldDownloadChapterPanels(hasNextButton: Boolean): Boolean = hasNextButton

  val JS_EMBEDDED_IMGSRCS =
    """
    (() => {
      try {
        const out = [];
        const addUrl = (u) => {
          if (typeof u !== 'string') return;
          const t = u.trim();
          if (t && (/^https?:\/\//i.test(t) || t.startsWith('//')) && out.indexOf(t) === -1) {
            out.push(t);
          }
        };
        const raw = window.imgsrcs || window.chapterImages || window.image_list;
        if (Array.isArray(raw)) {
          raw.forEach(addUrl);
        } else if (typeof raw === 'string' && raw.length > 8) {
          if (/https?:\/\/|^\/\//i.test(raw)) {
            raw.split(/[,\n\r]+/).forEach(addUrl);
          } else {
            try {
              const dec = atob(raw.trim());
              if (/https?:\/\/|\/\//i.test(dec)) dec.split(/[,\n\r]+/).forEach(addUrl);
            } catch (_) {}
          }
        }
        return JSON.stringify(out);
      } catch (_) {
        return '[]';
      }
    })();
    """.trimIndent()

  val JS_FIND_FIRST_CHAPTER_URL =
    """
    (() => {
      const hasImages = document.querySelectorAll('#pic_container img, .pic_container img, #_imageList img, .reading-content img, #readerarea img').length > 0;
      if (hasImages) return '';
      const readBtn = document.querySelector('a.btn-read, a.read_btn, a[href*="/chapter-"], #chapter_table a[href*="/read-manga/"]');
      const rows = Array.from(document.querySelectorAll('#chapter_table a[href*="/read-manga/"], .listing a[href*="/chapter"]'));
      if (rows.length > 0) {
        // MangaGo #chapter_table usually lists newest first, so pick the bottom-most valid chapter link (Chapter 1)
        const reversed = rows.slice().reverse();
        const hit = reversed.find(a => a.href && !a.href.endsWith('#') && !a.href.startsWith('javascript'));
        if (hit) return hit.href;
      }
      if (readBtn && readBtn.href && !readBtn.href.endsWith('#')) return readBtn.href;
      return '';
    })();
    """.trimIndent()

  fun jsAutofillLogin(email: String, password: String): String {
    val escapedEmail = org.json.JSONObject.quote(email)
    val escapedPass = org.json.JSONObject.quote(password)
    return """
      (() => {
        const e = document.querySelector('#email, input[type="email"], input[name="email"], input[name="username"]');
        const p = document.querySelector('#password, input[type="password"], input[name="password"]');
        if (!e || !p) return false;
        e.focus();
        e.value = $escapedEmail;
        e.dispatchEvent(new Event('input', { bubbles: true }));
        e.dispatchEvent(new Event('change', { bubbles: true }));
        p.focus();
        p.value = $escapedPass;
        p.dispatchEvent(new Event('input', { bubbles: true }));
        p.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      })();
    """.trimIndent()
  }

  fun jsFetchBase64(requestId: String, targetUrl: String): String {
    val reqQuoted = org.json.JSONObject.quote(requestId)
    val urlQuoted = org.json.JSONObject.quote(targetUrl)
    return """
      (async () => {
        const reqId = $reqQuoted;
        const target = $urlQuoted;
        const toB64 = (buf) => {
          let bin = '';
          const chunk = 0x8000;
          for (let i = 0; i < buf.length; i += chunk) {
            bin += String.fromCharCode.apply(null, buf.subarray(i, i + chunk));
          }
          return btoa(bin);
        };
        try {
          const r = await fetch(target, { credentials: 'include', cache: 'no-store' });
          if (r.ok) {
            const buf = new Uint8Array(await r.arrayBuffer());
            window.PanelRipBridge.onFetchResult(reqId, toB64(buf));
            return;
          }
        } catch (_) {}
        // Fallback: try reading already-loaded <img> via canvas at exact full natural resolution
        try {
          const imgs = Array.from(document.querySelectorAll('img'));
          const match = imgs.find(img => img.currentSrc === target || img.src === target || img.getAttribute('data-original') === target || img.getAttribute('data-src') === target || img.getAttribute('data-url') === target);
          if (match && match.complete && match.naturalWidth >= 32 && match.naturalHeight >= 32) {
            const cv = document.createElement('canvas');
            cv.width = match.naturalWidth;
            cv.height = match.naturalHeight;
            const ctx = cv.getContext('2d');
            ctx.drawImage(match, 0, 0, match.naturalWidth, match.naturalHeight);
            let dataUrl = '';
            if (cv.width <= 16383 && cv.height <= 16383) {
              dataUrl = cv.toDataURL('image/webp', 0.97);
              if (!dataUrl || !dataUrl.startsWith('data:image/webp')) {
                dataUrl = cv.toDataURL('image/png');
              }
            } else {
              dataUrl = cv.toDataURL('image/jpeg', 0.96);
            }
            const idx = dataUrl ? dataUrl.indexOf(',') : -1;
            if (idx > 0) {
              window.PanelRipBridge.onFetchResult(reqId, dataUrl.substring(idx + 1));
              return;
            }
          }
        } catch (_) {}
        window.PanelRipBridge.onFetchResult(reqId, null);
      })();
    """.trimIndent()
  }
}
