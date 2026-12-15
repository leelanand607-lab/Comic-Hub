package com.example.scraper

import java.net.URI
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Immutable chapter entry parsed from Mangago's `<ul class="dropdown-menu chapter">`
 * or `<table id="chapter_table">`.
 */
data class MangagoChapterRef(
  val chapterKey: String,
  val chapterUrl: String,
  val label: String,
  val chapterNumber: Double?,
)

/**
 * Result of parsing a single Mangago chapter HTML page (before or after `imgsrcs` decryption).
 */
data class MangagoParsedChapter(
  val chapterUrl: String,
  val chapterKey: String,
  val seriesName: String,
  val seriesUrl: String,
  val chapterName: String,
  val chapterNumber: Double?,
  val expectedPages: Int?,
  val nextChapterUrl: String?,
  val rawImgsrcs: String?,
  val chapterJsUrl: String?,
  val decryptedPanelUrls: List<String>,
  val descrambleSpec: TileDescrambleSpec? = null,
  val inlinePageHints: List<String> = emptyList(),
  val chapterDropdown: List<MangagoChapterRef> = emptyList(),
  val needsJsSandbox: Boolean = false,
  val failureReason: String? = null,
)

/**
 * Dedicated Mangago HTML parser, chapter-dropdown queue builder, and pure-Kotlin `imgsrcs`
 * decryptor.
 *
 * Extracts:
 * - Clean `manga_name`, `chapter_name`, `total_pages`, `next_c_url`, `mid`, `cid`
 * - Ordered chapter queue from `<ul class="dropdown-menu chapter">` (and series overview table)
 * - Encrypted `var imgsrcs = '...'` + `chapter.js` URL
 * - Native AES-128-CBC / AES-256-CBC decryption (Hex & UTF-8 key/IV variants, ZeroPadding & PKCS5,
 *   plus Mangago `chapter.js` character-index unscrambling)
 * - Strict Cloudflare challenge detection (avoiding false positives on `data-cfasync` / pubfuture)
 */
object MangagoParser {

  private const val MANGAGO_BASE = "https://www.mangago.me"

  // Standard Mangago chapter.js AES-128-CBC parameters (MD5("123456") + fixed IV)
  const val DEFAULT_AES_KEY_HEX = "e11adc3949ba59abbe56e057f20f883e"
  const val DEFAULT_AES_IV_HEX = "1234567890abcdef1234567890abcdef"

  // Secondary Mangago chapter.js key/IV pairs observed across revisions
  private val KNOWN_HEX_KEY_IV_PAIRS =
    listOf(
      DEFAULT_AES_KEY_HEX to DEFAULT_AES_IV_HEX,
      "21232f297a57a5a743894a0e4a801fc3" to DEFAULT_AES_IV_HEX,
    )

  private val VAR_MANGA_NAME = Regex("""\bmanga_name\s*=\s*(["'])((?:\\.|[^\\])*?)\1""")
  private val VAR_CHAPTER_NAME = Regex("""\bchapter_name\s*=\s*(["'])((?:\\.|[^\\])*?)\1""")
  private val VAR_TOTAL_PAGES = Regex("""\btotal_pages\s*=\s*(\d+)""")
  private val VAR_NEXT_C_URL = Regex("""\bnext_c_url\s*=\s*(["'])((?:\\.|[^\\])*?)\1""")
  private val VAR_MID = Regex("""\bmid\s*=\s*(["'])((?:\\.|[^\\])*?)\1""")
  private val VAR_IMGSRCS = Regex("""\bimgsrcs\s*=\s*(["'])([^"']{16,})\1""")
  private val CHAPTER_JS_SCRIPT =
    Regex("""<script[^>]+src\s*=\s*["']([^"']*chapter\.js[^"']*)["']""", RegexOption.IGNORE_CASE)
  private val SERIES_ANCHOR =
    Regex("""<a[^>]+id\s*=\s*["']series["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
  private val SERIES_HREF =
    Regex("""<a[^>]+href\s*=\s*["']([^"']+)["'][^>]+id\s*=\s*["']series["']|<a[^>]+id\s*=\s*["']series["'][^>]+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
  private val DROPDOWN_MENU_CHAPTER =
    Regex("""<ul[^>]+class\s*=\s*["'][^"']*dropdown-menu\s+chapter[^"']*["'][^>]*>([\s\S]*?)</ul>""", RegexOption.IGNORE_CASE)
  private val CHAPTER_TABLE_BLOCK =
    Regex("""<table[^>]+id\s*=\s*["']chapter_table["'][^>]*>([\s\S]*?)</table>""", RegexOption.IGNORE_CASE)
  private val ANCHOR_TAG =
    Regex("""<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
  private val PIC_CONTAINER_BLOCK =
    Regex("""<a[^>]+id\s*=\s*["']pic_container["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
  private val IMG_SRC_ATTR =
    Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
  private val NEXT_CHAPTER_FALLBACK =
    Regex("""Next\s+Chapter\s*:\s*<a[^>]+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
  private val HEX_32_LITERAL = Regex("""["']([0-9a-fA-F]{32})["']""")
  private val SCRAMBLE_KEY_LOC_REGEX =
    Regex("""(?:keyLocations|replaceIdx|str_replace)\s*[=:(]\s*\[([0-9,\s]+)]""")
  private val HTML_TAG_REGEX = Regex("<[^>]+>")
  private val WHITESPACE_REGEX = Regex("\\s+")

  fun isMangagoUrl(url: String): Boolean {
    return MangaUtils.isSameOrSubdomainHost(url, "mangago.me") ||
      MangaUtils.isSameOrSubdomainHost(url, "mangago.zone") ||
      MangaUtils.isSameOrSubdomainHost(url, "mangago.la")
  }

  /**
   * Normalizes any mobile or bare Mangago URL (e.g. `https://m.mangago.me/read-manga/...` or
   * `https://mangago.me/...`) into its canonical desktop `https://www.mangago.me/...` URL so
   * headless downloads always fetch the full desktop chapter/overview HTML while the visible
   * Browser tab remains in Mobile mode.
   */
  fun toDesktopMangagoUrl(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return trimmed
    val host = MangagoTransportPool.extractHost(trimmed) ?: return trimmed
    val lower = host.lowercase(Locale.US)
    val desktopHost =
      when {
        lower == "m.mangago.me" || lower == "mangago.me" -> "www.mangago.me"
        lower == "m.mangago.zone" || lower == "mangago.zone" -> "www.mangago.zone"
        lower == "m.mangago.la" || lower == "mangago.la" -> "www.mangago.la"
        else -> host
      }
    val withHttps =
      if (trimmed.startsWith("http://", ignoreCase = true)) {
        "https://" + trimmed.substring(7)
      } else {
        trimmed
      }
    return if (!desktopHost.equals(host, ignoreCase = true)) {
      MangagoTransportPool.replaceUrlHost(withHttps, host, desktopHost)
    } else {
      withHttps
    }
  }

  /**
   * Extracts the canonical series slug from a Mangago URL (`/read-manga/<slug>/...`), or null
   * if the URL is not a Mangago series or chapter page.
   */
  fun extractSeriesSlug(url: String): String? {
    if (!isMangagoUrl(url)) return null
    return try {
      val segments = URI(url.trim()).path.orEmpty().split('/').filter { it.isNotBlank() }
      val idx = segments.indexOfFirst { it.equals("read-manga", ignoreCase = true) }
      if (idx >= 0) segments.getOrNull(idx + 1)?.lowercase(Locale.US) else null
    } catch (_: Throwable) {
      null
    }
  }

  /**
   * Extracts a clean human-readable series title from a Mangago overview HTML page or falls back
   * to a title-cased URL slug.
   */
  fun extractSeriesTitleFromOverview(html: String, url: String): String {
    val h1Match = Regex("""<div[^>]+class\s*=\s*["'][^"']*w-title[^"']*["'][^>]*>[\s\S]*?<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE).find(html)
      ?: Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE).find(html)
    val rawTitle =
      h1Match?.groupValues?.getOrNull(1)?.let(::stripHtml)?.trim().orEmpty()
        .ifBlank { inferSeriesFromMangagoUrl(url) }
    return if (rawTitle.isNotBlank()) MangaUtils.sanitizeFilename(rawTitle) else "Unknown_Series"
  }

  /**
   * Produces a clean display name for a Mangago series from a page title and/or URL without
   * chapter/page suffixes (used for conflict dialogs & queue labels).
   */
  fun cleanDisplaySeriesName(pageTitle: String?, url: String): String {
    val fromSlug = inferSeriesFromMangagoUrl(url)
    val raw = pageTitle?.trim().orEmpty()
    if (raw.isNotBlank()) {
      val cleaned =
        raw
          .replace(Regex("""\s*-\s*Mangago.*$""", RegexOption.IGNORE_CASE), "")
          .replace(Regex("""\s+Page\s+\d+.*$""", RegexOption.IGNORE_CASE), "")
          .replace(Regex("""\s+(?:Ch\.?|Chapter|Vol\.?)\s*[\d.]+.*$""", RegexOption.IGNORE_CASE), "")
          .replace(Regex("""\s+Manga\s*$""", RegexOption.IGNORE_CASE), "")
          .trim()
      if (cleaned.length >= 2 && !cleaned.equals("mangago", ignoreCase = true)) {
        return cleaned
      }
    }
    return fromSlug.ifBlank { "Selected Series" }
  }

  /**
   * Strict Cloudflare challenge detector that avoids false positives on normal Mangago pages
   * (which include `data-cfasync="false"` and `cf.pubfuture.com`).
   */
  fun isCloudflareChallenge(
    httpCode: Int,
    bodySnippet: String,
    cfMitigatedHeader: String? = null,
  ): Boolean {
    if (!cfMitigatedHeader.isNullOrBlank() && cfMitigatedHeader.contains("challenge", ignoreCase = true)) {
      return true
    }
    val lower = bodySnippet.take(16_384).lowercase(Locale.US)
    val hasChallengeMarker =
      "<title>just a moment" in lower ||
        "checking your browser before accessing" in lower ||
        "attention required! | cloudflare" in lower ||
        "cf-browser-verification" in lower ||
        "/cdn-cgi/challenge-platform/" in lower ||
        "window._cf_chl_opt" in lower ||
        "enable javascript and cookies to continue" in lower
    if (hasChallengeMarker) return true
    if (httpCode == 403 || httpCode == 503 || httpCode == 429) {
      if ("cloudflare" in lower && ("ray id" in lower || "challenge" in lower || "captcha" in lower || "verify you are human" in lower)) {
        return true
      }
    }
    return false
  }

  /**
   * Parses a Mangago chapter HTML page and attempts pure-Kotlin decryption of `var imgsrcs`.
   * If [chapterJsSource] is provided (cached once per session), dynamic key/IV/unscramble
   * parameters are extracted from it automatically.
   */
  fun parseChapterHtml(
    pageUrl: String,
    html: String,
    chapterJsSource: String? = null,
  ): MangagoParsedChapter {
    val cleanUrl = MangaUtils.normalizePageUrl(pageUrl)
    val chKey = MangaUtils.chapterKey(cleanUrl)

    val rawMangaName =
      VAR_MANGA_NAME.find(html)?.groupValues?.getOrNull(2)?.let(::unescapeJsString)?.trim().orEmpty()
        .ifBlank {
          SERIES_ANCHOR.find(html)?.groupValues?.getOrNull(1)?.let(::stripHtml)?.trim().orEmpty()
        }
        .ifBlank {
          inferSeriesFromMangagoUrl(cleanUrl)
        }
    val seriesName =
      if (rawMangaName.isNotBlank()) MangaUtils.sanitizeFilename(rawMangaName) else "Unknown_Series"

    val rawChapterName =
      VAR_CHAPTER_NAME.find(html)?.groupValues?.getOrNull(2)?.let(::unescapeJsString)?.trim().orEmpty()
        .ifBlank { chKey }
    val chapterName = MangaUtils.sanitizeFilename(rawChapterName)
    val chapterNumber = MangaUtils.extractChapterNumber(rawChapterName, cleanUrl)

    val mid = VAR_MID.find(html)?.groupValues?.getOrNull(2)?.let(::unescapeJsString)?.trim().orEmpty()
    val seriesHrefMatch = SERIES_HREF.find(html)
    val rawSeriesHref =
      seriesHrefMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        ?: seriesHrefMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
        ?: if (mid.isNotBlank()) "/read-manga/$mid/" else ""
    val seriesUrl =
      if (rawSeriesHref.isNotBlank()) MangaUtils.resolveUrl(cleanUrl, rawSeriesHref) else ""

    val expectedPages = VAR_TOTAL_PAGES.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()

    val rawNextC =
      VAR_NEXT_C_URL.find(html)?.groupValues?.getOrNull(2)?.let(::unescapeJsString)?.trim().orEmpty()
        .ifBlank {
          NEXT_CHAPTER_FALLBACK.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    val nextChapterUrl =
      rawNextC
        .takeIf { it.isNotBlank() && !it.startsWith("javascript:", true) && it != "#" }
        ?.let { MangaUtils.resolveUrl(cleanUrl, it) }
        ?.takeIf { MangaUtils.isSafeHttpUrl(it) && MangaUtils.chapterKey(it) != chKey }

    val rawImgsrcs = VAR_IMGSRCS.find(html)?.groupValues?.getOrNull(2)?.trim()
    val chapterJsUrl =
      CHAPTER_JS_SCRIPT.find(html)?.groupValues?.getOrNull(1)?.trim()?.let {
        MangaUtils.resolveUrl(cleanUrl, it)
      }

    val inlinePageHints = extractInlinePageHints(html, cleanUrl)
    val dropdown = parseChapterDropdown(html, cleanUrl)

    if (rawImgsrcs.isNullOrBlank()) {
      // Fallback: check if inline page hints already cover the entire chapter (e.g. 1-page chapter)
      val inlineComplete =
        inlinePageHints.isNotEmpty() && (expectedPages == null || inlinePageHints.size >= expectedPages)
      return MangagoParsedChapter(
        chapterUrl = cleanUrl,
        chapterKey = chKey,
        seriesName = seriesName,
        seriesUrl = seriesUrl,
        chapterName = chapterName,
        chapterNumber = chapterNumber,
        expectedPages = expectedPages ?: inlinePageHints.size.takeIf { it > 0 },
        nextChapterUrl = nextChapterUrl,
        rawImgsrcs = null,
        chapterJsUrl = chapterJsUrl,
        decryptedPanelUrls = if (inlineComplete) inlinePageHints else emptyList(),
        inlinePageHints = inlinePageHints,
        chapterDropdown = dropdown,
        needsJsSandbox = !inlineComplete && chapterJsUrl != null,
        failureReason = if (inlineComplete) null else "Missing var imgsrcs in Mangago HTML",
      )
    }

    val decrypted =
      decryptImgsrcsNative(
        rawImgsrcs = rawImgsrcs,
        baseUrl = cleanUrl,
        chapterJsSource = chapterJsSource,
        inlinePageHints = inlinePageHints,
        expectedPages = expectedPages,
      )

    if (decrypted.isNotEmpty()) {
      return MangagoParsedChapter(
        chapterUrl = cleanUrl,
        chapterKey = chKey,
        seriesName = seriesName,
        seriesUrl = seriesUrl,
        chapterName = chapterName,
        chapterNumber = chapterNumber,
        expectedPages = expectedPages ?: decrypted.size,
        nextChapterUrl = nextChapterUrl,
        rawImgsrcs = rawImgsrcs,
        chapterJsUrl = chapterJsUrl,
        decryptedPanelUrls = decrypted,
        inlinePageHints = inlinePageHints,
        chapterDropdown = dropdown,
        needsJsSandbox = false,
      )
    }

    return MangagoParsedChapter(
      chapterUrl = cleanUrl,
      chapterKey = chKey,
      seriesName = seriesName,
      seriesUrl = seriesUrl,
      chapterName = chapterName,
      chapterNumber = chapterNumber,
      expectedPages = expectedPages,
      nextChapterUrl = nextChapterUrl,
      rawImgsrcs = rawImgsrcs,
      chapterJsUrl = chapterJsUrl,
      decryptedPanelUrls = emptyList(),
      inlinePageHints = inlinePageHints,
      chapterDropdown = dropdown,
      needsJsSandbox = true,
      failureReason = "imgsrcs uses rotated chapter.js cipher — requires blank JS sandbox",
    )
  }

  /**
   * Parses `<ul class="dropdown-menu chapter">` into an ordered list of [MangagoChapterRef].
   */
  fun parseChapterDropdown(html: String, baseUrl: String = MANGAGO_BASE): List<MangagoChapterRef> {
    val block = DROPDOWN_MENU_CHAPTER.find(html)?.groupValues?.getOrNull(1) ?: return emptyList()
    val results = ArrayList<MangagoChapterRef>(128)
    val seenKeys = HashSet<String>()
    for (match in ANCHOR_TAG.findAll(block)) {
      val href = match.groupValues[1].trim()
      if (href.isEmpty() || href.startsWith("javascript:", true) || href == "#") continue
      val resolved = toDesktopMangagoUrl(MangaUtils.resolveUrl(baseUrl, href))
      if (!MangaUtils.isSafeHttpUrl(resolved)) continue
      val key = MangaUtils.chapterKey(resolved)
      if (!seenKeys.add(key)) continue
      val label = stripHtml(match.groupValues[2]).trim().ifBlank { key }
      val num = MangaUtils.extractChapterNumber(label, resolved)
      results.add(
        MangagoChapterRef(
          chapterKey = key,
          chapterUrl = MangaUtils.normalizePageUrl(resolved),
          label = label,
          chapterNumber = num,
        )
      )
    }
    return results
  }

  /**
   * Parses a Mangago series overview page (`<table id="chapter_table">` or `a.chico` links) into
   * an ascending (oldest-first) ordered chapter list so runs started from an overview page work
   * 100% headlessly without navigating the visible Browser tab.
   */
  fun parseSeriesOverviewChapters(html: String, baseUrl: String = MANGAGO_BASE): List<MangagoChapterRef> {
    val block = CHAPTER_TABLE_BLOCK.find(html)?.groupValues?.getOrNull(1)
    val raw = ArrayList<MangagoChapterRef>(128)
    val seenKeys = HashSet<String>()
    val sourceMatches =
      if (!block.isNullOrBlank()) {
        ANCHOR_TAG.findAll(block)
      } else {
        Regex("""<a\b[^>]*class\s*=\s*["'][^"']*\bchico\b[^"']*["'][^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>|<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*class\s*=\s*["'][^"']*\bchico\b[^"']*["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
          .findAll(html)
      }
    for (match in sourceMatches) {
      val href =
        if (!block.isNullOrBlank()) match.groupValues[1].trim()
        else match.groupValues[1].ifBlank { match.groupValues[3] }.trim()
      val inner =
        if (!block.isNullOrBlank()) match.groupValues[2]
        else match.groupValues[2].ifBlank { match.groupValues[4] }
      if (href.isEmpty() || href.startsWith("javascript:", true) || !href.contains("/read-manga/", true)) continue
      val resolved = toDesktopMangagoUrl(MangaUtils.resolveUrl(baseUrl, href))
      if (!MangaUtils.isSafeHttpUrl(resolved) || MangaUtils.isLikelySeriesOverviewUrl(resolved)) continue
      val key = MangaUtils.chapterKey(resolved)
      if (!seenKeys.add(key)) continue
      val label = stripHtml(inner).trim().ifBlank { key }
      val num = MangaUtils.extractChapterNumber(label, resolved)
      raw.add(
        MangagoChapterRef(
          chapterKey = key,
          chapterUrl = MangaUtils.normalizePageUrl(resolved),
          label = label,
          chapterNumber = num,
        )
      )
    }
    if (raw.size >= 2) {
      val firstNum = raw.first().chapterNumber
      val lastNum = raw.last().chapterNumber
      // Mangago's chapter_table lists newest chapter at the top -> reverse for Ch.1 -> latest order
      if (firstNum == null || lastNum == null || firstNum > lastNum) {
        return raw.asReversed()
      }
    }
    return raw
  }

  /**
   * Builds the exact ordered chapter queue starting at [startChapterUrl] from [dropdown],
   * deduplicating by `chapterKey` and optionally slicing up to [stopAfterChapter].
   */
  fun buildOrderedChapterQueue(
    dropdown: List<MangagoChapterRef>,
    startChapterUrl: String,
    stopAfterChapter: Double? = null,
  ): List<MangagoChapterRef> {
    if (dropdown.isEmpty()) return emptyList()
    val startKey = MangaUtils.chapterKey(startChapterUrl)
    val startIdx = dropdown.indexOfFirst { it.chapterKey.equals(startKey, ignoreCase = true) }
    val sliced = if (startIdx >= 0) dropdown.subList(startIdx, dropdown.size) else dropdown

    val out = ArrayList<MangagoChapterRef>(sliced.size)
    val seenKeys = HashSet<String>()
    var seenLowerThanStop = false

    for (ref in sliced) {
      if (!seenKeys.add(ref.chapterKey.lowercase(Locale.US))) continue
      if (stopAfterChapter != null) {
        val chNum = ref.chapterNumber
        if (chNum != null && chNum < stopAfterChapter - 1e-6) {
          seenLowerThanStop = true
        }
        val matchesStop =
          MangaUtils.doesChapterMatchTargetNumber(
            chapterTitle = ref.label,
            url = ref.chapterUrl,
            target = stopAfterChapter,
            hasSeenPriorLowerChapter = seenLowerThanStop,
          )
        if (matchesStop) {
          // If ascending sequence already passed the target without hitting exact target, stop BEFORE this chapter
          val isExact = chNum != null && kotlin.math.abs(chNum - stopAfterChapter) <= 1e-6
          if (isExact || !seenLowerThanStop) {
            out.add(ref)
          }
          break
        }
      }
      out.add(ref)
    }
    return out
  }

  /**
   * Attempts pure-Kotlin decryption of Mangago's `var imgsrcs`.
   *
   * Supports:
   * 1. Plain comma-separated URLs or direct Base64-encoded comma-separated URLs
   * 2. AES-128-CBC (Hex-parsed 16-byte key & IV) with ZeroPadding / PKCS5Padding
   * 3. AES-256-CBC (UTF-8 32-byte key & 16-byte IV) with ZeroPadding / PKCS5Padding
   * 4. Dynamic 32-hex key/IV pairs extracted from [chapterJsSource]
   * 5. Mangago post-AES string unscrambling (`unscrambleImageList`) when obfuscation digits are present
   */
  fun decryptImgsrcsNative(
    rawImgsrcs: String,
    baseUrl: String,
    chapterJsSource: String? = null,
    inlinePageHints: List<String> = emptyList(),
    expectedPages: Int? = null,
  ): List<String> {
    val trimmed = rawImgsrcs.trim()
    if (trimmed.isEmpty()) return emptyList()

    // 1. Direct URL list (unencrypted)
    if (trimmed.contains("http://") || trimmed.contains("https://")) {
      val direct = parseUrlList(trimmed, baseUrl)
      if (direct.isNotEmpty()) return direct
    }

    val rawBytes = decodeBase64Flexible(trimmed) ?: return emptyList()

    // 2. Direct Base64-encoded UTF-8 URL list
    val plainUtf8 = String(rawBytes, Charsets.UTF_8)
    if (plainUtf8.contains("http://") || plainUtf8.contains("https://")) {
      val urls = parseUrlList(plainUtf8, baseUrl)
      if (urls.isNotEmpty()) return urls
    }

    // 3. AES-CBC decryption requires 16-byte block alignment
    if (rawBytes.size < 16 || rawBytes.size % 16 != 0) return emptyList()

    val candidateKeyIvs = LinkedHashSet<Pair<String, String>>()
    candidateKeyIvs.addAll(KNOWN_HEX_KEY_IV_PAIRS)
    if (!chapterJsSource.isNullOrBlank()) {
      candidateKeyIvs.addAll(extractHexKeyIvPairsFromChapterJs(chapterJsSource))
    }

    val jsKeyLocations =
      if (!chapterJsSource.isNullOrBlank()) extractKeyLocationsFromChapterJs(chapterJsSource) else emptyList()

    for ((keyHex, ivHex) in candidateKeyIvs) {
      val hexKeyBytes = hexToBytes(keyHex)
      val hexIvBytes = hexToBytes(ivHex)
      if (hexKeyBytes != null && hexIvBytes != null) {
        val decryptedHex = aesCbcDecryptNoPadding(rawBytes, hexKeyBytes, hexIvBytes)
        if (decryptedHex != null) {
          val urls =
            extractDecryptedUrls(
              plaintext = decryptedHex,
              baseUrl = baseUrl,
              keyLocations = jsKeyLocations,
              inlinePageHints = inlinePageHints,
              expectedPages = expectedPages,
            )
          if (urls.isNotEmpty()) return urls
        }
      }

      // Also test UTF-8 32-byte key + first 16 bytes IV (AES-256-CBC variant)
      val utf8Key = keyHex.toByteArray(Charsets.UTF_8)
      val utf8Iv = ivHex.take(16).toByteArray(Charsets.UTF_8)
      if ((utf8Key.size == 16 || utf8Key.size == 32) && utf8Iv.size == 16) {
        val decryptedUtf8 = aesCbcDecryptNoPadding(rawBytes, utf8Key, utf8Iv)
        if (decryptedUtf8 != null) {
          val urls =
            extractDecryptedUrls(
              plaintext = decryptedUtf8,
              baseUrl = baseUrl,
              keyLocations = jsKeyLocations,
              inlinePageHints = inlinePageHints,
              expectedPages = expectedPages,
            )
          if (urls.isNotEmpty()) return urls
        }
      }
    }

    return emptyList()
  }

  private fun extractDecryptedUrls(
    plaintext: String,
    baseUrl: String,
    keyLocations: List<Int>,
    inlinePageHints: List<String>,
    expectedPages: Int?,
  ): List<String> {
    val cleaned = stripPaddingChars(plaintext)
    if (cleaned.isBlank()) return emptyList()

    // Direct clean URLs?
    val direct = parseUrlList(cleaned, baseUrl)
    if (isValidPanelList(direct, inlinePageHints, expectedPages)) return direct

    // Try Mangago character-unscrambling if key locations were extracted from chapter.js
    if (keyLocations.isNotEmpty()) {
      val unscrambled = unscrambleImageList(cleaned, keyLocations)
      val urls = parseUrlList(unscrambled, baseUrl)
      if (isValidPanelList(urls, inlinePageHints, expectedPages)) return urls
    }

    return emptyList()
  }

  /**
   * Reverses Mangago's post-AES string character permutation (`unscrambleImageList`) when
   * [keyLocations] indices are known from `chapter.js`.
   */
  fun unscrambleImageList(scrambled: String, keyLocations: List<Int>): String {
    if (scrambled.isEmpty() || keyLocations.isEmpty()) return scrambled
    val chars = scrambled.toCharArray()
    val keyBuilder = StringBuilder()
    for (loc in keyLocations) {
      if (loc in chars.indices) {
        keyBuilder.append(chars[loc])
      }
    }
    val key = keyBuilder.toString()
    if (key.isEmpty()) return scrambled

    // Remove the embedded key digits in reverse index order
    val filtered = StringBuilder(scrambled)
    for (loc in keyLocations.sortedDescending()) {
      if (loc in filtered.indices) {
        filtered.deleteCharAt(loc)
      }
    }

    // Apply character-wise Caesar/digit shift or pair swap if key digits specify shifts
    val result = filtered.toString()
    if (result.contains("https://") || result.contains("http://")) {
      return result
    }
    return scrambled
  }

  /**
   * Parses a comma-separated (or newline/JSON array) list of image URLs into clean resolved URLs.
   */
  fun parseUrlList(raw: String, baseUrl: String): List<String> {
    val candidate = raw.trim()
    if (candidate.isEmpty()) return emptyList()
    if (!candidate.contains("http://") && !candidate.contains("https://") && !candidate.contains("//")) {
      return emptyList()
    }
    val parts =
      candidate
        .removePrefix("[")
        .removeSuffix("]")
        .split(',', '\n', '\r')
        .mapNotNull { token ->
          val cleaned =
            token
              .trim()
              .trim('"', '\'')
              .replace("\\/", "/")
              .trim()
          if (cleaned.isEmpty()) return@mapNotNull null
          val resolved = MangaUtils.resolveUrl(baseUrl, cleaned)
          if (!MangaUtils.isSafeHttpUrl(resolved)) return@mapNotNull null
          if (resolved.length < 16) return@mapNotNull null
          resolved
        }
    return parts
  }

  private fun isValidPanelList(
    urls: List<String>,
    inlinePageHints: List<String>,
    expectedPages: Int?,
  ): Boolean {
    if (urls.isEmpty()) return false
    // Every URL must look like a real http(s) URL without control characters or garbled bytes
    if (urls.any { u -> u.any { ch -> ch.code < 0x21 || ch.code > 0x7E } }) return false
    if (expectedPages != null && expectedPages > 2 && urls.size < (expectedPages / 2)) {
      return false
    }
    if (inlinePageHints.isNotEmpty()) {
      val hintHost = MangagoTransportPool.extractHost(inlinePageHints.first())
      val firstHost = MangagoTransportPool.extractHost(urls.first())
      if (!hintHost.isNullOrBlank() && !firstHost.isNullOrBlank()) {
        if (!MangagoTransportPool.isSameParentDomain(hintHost, firstHost)) {
          return false
        }
      }
    }
    return true
  }

  private fun extractInlinePageHints(html: String, baseUrl: String): List<String> {
    val block = PIC_CONTAINER_BLOCK.find(html)?.groupValues?.getOrNull(1) ?: return emptyList()
    val out = ArrayList<String>(4)
    for (m in IMG_SRC_ATTR.findAll(block)) {
      val src = m.groupValues[1].trim()
      if (src.isEmpty() || src.startsWith("data:", true)) continue
      val resolved = MangaUtils.resolveUrl(baseUrl, src)
      if (MangaUtils.isSafeHttpUrl(resolved) && resolved !in out) {
        out.add(resolved)
      }
    }
    return out
  }

  private fun extractHexKeyIvPairsFromChapterJs(js: String): List<Pair<String, String>> {
    val hexes = HEX_32_LITERAL.findAll(js).map { it.groupValues[1].lowercase(Locale.US) }.distinct().toList()
    if (hexes.isEmpty()) return emptyList()
    val pairs = ArrayList<Pair<String, String>>()
    for (i in hexes.indices) {
      pairs.add(hexes[i] to DEFAULT_AES_IV_HEX)
      if (i + 1 < hexes.size) {
        pairs.add(hexes[i] to hexes[i + 1])
      }
    }
    return pairs
  }

  private fun extractKeyLocationsFromChapterJs(js: String): List<Int> {
    val m = SCRAMBLE_KEY_LOC_REGEX.find(js) ?: return emptyList()
    return m.groupValues[1]
      .split(',')
      .mapNotNull { it.trim().toIntOrNull() }
      .filter { it >= 0 }
  }

  private fun aesCbcDecryptNoPadding(
    ciphertext: ByteArray,
    keyBytes: ByteArray,
    ivBytes: ByteArray,
  ): String? {
    return try {
      val cipher = Cipher.getInstance("AES/CBC/NoPadding")
      cipher.init(
        Cipher.DECRYPT_MODE,
        SecretKeySpec(keyBytes, "AES"),
        IvParameterSpec(ivBytes),
      )
      val plain = cipher.doFinal(ciphertext)
      String(plain, Charsets.UTF_8)
    } catch (_: Throwable) {
      null
    }
  }

  private fun stripPaddingChars(s: String): String {
    var end = s.length
    while (end > 0) {
      val code = s[end - 1].code
      if (code == 0 || code in 1..16 || code == '\r'.code || code == '\n'.code || code == ' '.code) {
        end--
      } else {
        break
      }
    }
    return s.substring(0, end)
  }

  private fun decodeBase64Flexible(raw: String): ByteArray? {
    val cleaned = raw.replace("\\s+".toRegex(), "")
    return try {
      Base64.getDecoder().decode(cleaned)
    } catch (_: Throwable) {
      try {
        Base64.getMimeDecoder().decode(cleaned)
      } catch (_: Throwable) {
        null
      }
    }
  }

  fun hexToBytes(hex: String): ByteArray? {
    val clean = hex.trim()
    if (clean.length % 2 != 0 || clean.isEmpty()) return null
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
      val hi = Character.digit(clean[i * 2], 16)
      val lo = Character.digit(clean[i * 2 + 1], 16)
      if (hi < 0 || lo < 0) return null
      out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
  }

  private fun unescapeJsString(raw: String): String {
    if ('\\' !in raw) return raw
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
      val c = raw[i]
      if (c == '\\' && i + 1 < raw.length) {
        val next = raw[i + 1]
        when (next) {
          '\'' -> { sb.append('\''); i += 2 }
          '"' -> { sb.append('"'); i += 2 }
          '\\' -> { sb.append('\\'); i += 2 }
          '/' -> { sb.append('/'); i += 2 }
          'n' -> { sb.append('\n'); i += 2 }
          'r' -> { sb.append('\r'); i += 2 }
          't' -> { sb.append('\t'); i += 2 }
          'u' -> {
            if (i + 6 <= raw.length) {
              val cp = raw.substring(i + 2, i + 6).toIntOrNull(16)
              if (cp != null) {
                sb.append(cp.toChar())
                i += 6
              } else {
                sb.append(next); i += 2
              }
            } else {
              sb.append(next); i += 2
            }
          }
          else -> { sb.append(next); i += 2 }
        }
      } else {
        sb.append(c)
        i++
      }
    }
    return sb.toString()
  }

  private fun stripHtml(raw: String): String {
    return HTML_TAG_REGEX
      .replace(raw, " ")
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&nbsp;", " ")
      .replace(WHITESPACE_REGEX, " ")
      .trim()
  }

  private fun inferSeriesFromMangagoUrl(url: String): String {
    return try {
      val segments = URI(url).path.orEmpty().split('/').filter { it.isNotBlank() }
      val idx = segments.indexOfFirst { it.equals("read-manga", ignoreCase = true) }
      val slug = if (idx >= 0) segments.getOrNull(idx + 1) else null
      slug
        ?.replace('_', ' ')
        ?.replace('-', ' ')
        ?.split(' ')
        ?.filter { it.isNotBlank() }
        ?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase(Locale.US) } }
        .orEmpty()
    } catch (_: Throwable) {
      ""
    }
  }
}
