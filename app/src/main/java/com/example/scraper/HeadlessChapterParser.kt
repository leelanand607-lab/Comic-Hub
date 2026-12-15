package com.example.scraper

import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class HeadlessChapterParseResult(
  val pageUrl: String,
  val series: String,
  val chapter: String,
  val chapterName: String,
  val chapterNumber: Double?,
  val seriesSourceUrl: String?,
  val panelUrls: List<String>,
  val nextButtonHref: String?,
  val nextChapterUrl: String?,
  val hasNextButton: Boolean,
  val expectedPanels: Int?,
  val pageTip: String?,
  val panelDescrambleSpecs: Map<Int, TileDescrambleSpec> = emptyMap(),
  val requiresWebViewFallback: Boolean = false,
  val fallbackReason: String? = null,
  val detectedCanvasOrScramble: Boolean = false,
)

/**
 * Stage 1 Headless HTML/JS Manifest Parser for Mangago & generic manga reader pages.
 *
 * Extracts series/chapter metadata, next-button/next-chapter links, full panel image lists
 * (including Mangago's `imgsrcs`, inline JS arrays, and reader DOM `<img>` tags), and optional
 * tile-descramble specs directly from raw HTML without launching or rendering in Chromium.
 */
object HeadlessChapterParser {

  private val BAD_IMG_REGEX =
    Regex(
      "ajax-loader|blank\\.gif|spacer\\.|^data:image/gif|^data:image/svg\\+xml|loading\\.|spinner|placeholder|avatar|favicon|logo|1x1\\.|pixel\\.|transparent\\.",
      RegexOption.IGNORE_CASE,
    )
  private val LOW_RES_HINT_REGEX =
    Regex("/thumb[_/-]|blur_|placeholder|loading|mini_|preview_", RegexOption.IGNORE_CASE)

  private val TITLE_TAG_REGEX = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val SERIES_EL_REGEX =
    Regex(
      "<(?:a|h1|h2|div|span)[^>]*(?:id\\s*=\\s*[\"']series[\"']|class\\s*=\\s*[\"'][^\"']*(?:series-title|entry-title|manga-title|subj)[^\"']*[\"'])[^>]*>(.*?)</(?:a|h1|h2|div|span)>",
      setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
  private val CHAPTER_EL_REGEX =
    Regex(
      "<(?:a|h1|h2|div|span|button)[^>]*(?:id\\s*=\\s*[\"']dropdown-chapter-page[\"']|class\\s*=\\s*[\"'][^\"']*(?:chapter-title|subj_num)[^\"']*[\"'])[^>]*>(.*?)</(?:a|h1|h2|div|span|button)>",
      setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
  private val JS_CHAPTER_NAME_REGEX =
    Regex("(?:var|let|const)?\\s*chapter_name\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
  private val JS_MANGA_NAME_REGEX =
    Regex("(?:var|let|const)?\\s*(?:manga_name|series_name)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
  private val PAGE_TIP_REGEX =
    Regex("class\\s*=\\s*[\"'][^\"']*multi_pg_tip[^\"']*[\"'][^>]*>(.*?)</", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val TOTAL_PAGES_JS_REGEX =
    Regex("(?:var|let|const)?\\s*total_pages\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)

  // Mangago & common JS image array / imgsrcs patterns
  private val IMGSRCS_QUOTED_REGEX =
    Regex("(?:var|let|const)?\\s*imgsrcs\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
  private val IMGSRCS_ARRAY_REGEX =
    Regex("(?:var|let|const)?\\s*(?:imgsrcs|chapterImages|pages|image_list)\\s*=\\s*\\[(.*?)]", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val QUOTED_URL_REGEX =
    Regex("[\"']((?:https?:)?//[^\"'\\s<>]+\\.(?:jpg|jpeg|png|webp|gif|avif|bmp)(?:\\?[^\"'\\s<>]*)?)[\"']", RegexOption.IGNORE_CASE)

  // Mangago next-chapter JS vars (allow skipping multi-page sub-pages when full imgsrcs is available)
  private val JS_NEXT_CHAPTER_URL_REGEX =
    Regex("(?:var|let|const)?\\s*(?:next_c_url|next_chapter_url|nextChapterUrl)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

  // Anchor & button tag matchers for next button detection
  private val ANCHOR_TAG_REGEX =
    Regex("<a\\b([^>]*)>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val BUTTON_TAG_REGEX =
    Regex("<button\\b([^>]*)>(.*?)</button>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val IMG_TAG_REGEX =
    Regex("<img\\b([^>]*)/?>", RegexOption.IGNORE_CASE)
  private val ATTR_REGEX =
    Regex("([a-zA-Z0-9_:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))")
  private val STRIP_HTML_REGEX = Regex("<[^>]+>")

  // Container extraction patterns
  private val CONTAINER_PATTERNS =
    listOf(
      Regex("<div[^>]*id\\s*=\\s*[\"']pic_container[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
      Regex("<div[^>]*class\\s*=\\s*[\"'][^\"']*pic_container[^\"']*[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
      Regex("<div[^>]*id\\s*=\\s*[\"']_imageList[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
      Regex("<div[^>]*class\\s*=\\s*[\"'][^\"']*reading-content[^\"']*[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
      Regex("<div[^>]*id\\s*=\\s*[\"']readerarea[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
      Regex("<div[^>]*class\\s*=\\s*[\"'][^\"']*chapter-content[^\"']*[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
    )

  // Optional inline CryptoJS AES hex key/iv extraction (when embedded directly in HTML)
  private val CRYPTO_KEY_HEX_REGEX =
    Regex("CryptoJS\\.enc\\.Hex\\.parse\\(\\s*[\"']([0-9a-fA-F]{32,64})[\"']\\s*\\)", RegexOption.IGNORE_CASE)

  // Explicit tile grid / scramble spec patterns
  private val SCRAMBLE_MARKER_REGEX =
    Regex("(?:deshuffle|descramble|chapter\\.js|cspiclink|<canvas\\b[^>]*id\\s*=\\s*[\"']?page)", RegexOption.IGNORE_CASE)
  private val EXPLICIT_TILE_ORDER_REGEX =
    Regex("(?:tile_order|tileOrder|scramble_order|deshuffle_order)\\s*[:=]\\s*\\[([0-9,\\s]+)]", RegexOption.IGNORE_CASE)
  private val EXPLICIT_COLS_REGEX =
    Regex("(?:tile_cols|tileCols|grid_cols|cols)\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE)
  private val EXPLICIT_ROWS_REGEX =
    Regex("(?:tile_rows|tileRows|grid_rows|rows)\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE)

  private val SERIES_LINK_REGEX =
    Regex(
      "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']*(?:/read-manga/|/manga/|/series/|/comic/|/title/)[^\"']*)[\"'][^>]*>",
      RegexOption.IGNORE_CASE,
    )
  private val CANONICAL_LINK_REGEX =
    Regex("<link\\b[^>]*rel\\s*=\\s*[\"']canonical[\"'][^>]*href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

  /**
   * Detects Cloudflare interstitial / bot-verification challenges from HTTP status, headers, and body.
   */
  fun isCloudflareChallenge(
    statusCode: Int,
    body: String?,
    cfMitigatedHeader: String? = null,
  ): Boolean {
    if (!cfMitigatedHeader.isNullOrBlank() && cfMitigatedHeader.contains("challenge", ignoreCase = true)) {
      return true
    }
    if (body.isNullOrBlank()) return false
    val snippet = if (body.length > 16_384) body.substring(0, 16_384) else body
    val lower = snippet.lowercase(Locale.US)
    val hasCfTitle =
      "<title>just a moment" in lower ||
        "attention required! | cloudflare" in lower ||
        "checking your browser" in lower
    val hasCfMarker =
      "cf-browser-verification" in lower ||
        "window._cf_chl_opt" in lower ||
        "/cdn-cgi/challenge-platform/" in lower ||
        "enable javascript and cookies to continue" in lower
    if (hasCfTitle || hasCfMarker) return true
    return (statusCode == 403 || statusCode == 503) && "cloudflare" in lower && "ray id" in lower
  }

  /**
   * Parses a fetched chapter HTML document into a self-contained [HeadlessChapterParseResult].
   * Pure Kotlin, thread-safe, zero Android WebView dependency.
   */
  fun parseChapterHtml(pageUrl: String, html: String): HeadlessChapterParseResult {
    val key = MangaUtils.chapterKey(pageUrl)
    val normPageUrl = MangaUtils.normalizePageUrl(pageUrl)

    // 1. Metadata (series, chapter, page tip, series source URL)
    val rawTitleTag = TITLE_TAG_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText).orEmpty()
    val rawSeries =
      JS_MANGA_NAME_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText)
        ?: SERIES_EL_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText)
        ?: rawTitleTag.substringBefore('|').substringBefore(" - ").trim()
    val series =
      if (rawSeries.isNotBlank()) MangaUtils.sanitizeFilename(rawSeries) else "Unknown_Series"

    val rawChapter =
      JS_CHAPTER_NAME_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText)
        ?: CHAPTER_EL_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText)
        ?: ""
    val chapter =
      if (rawChapter.isNotBlank()) MangaUtils.sanitizeFilename(rawChapter) else "Unknown_Chapter"
    val chapterName =
      MangaUtils.sanitizeFilename(if (chapter.startsWith("Unknown")) key else chapter)
    val chapterNumber = MangaUtils.extractChapterNumber(rawChapter.ifBlank { rawTitleTag }, pageUrl)

    val pageTip = PAGE_TIP_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::cleanText)?.takeIf { it.isNotBlank() }
    val (tipCur, tipTotal) = MangaUtils.parseTip(pageTip)
    val jsTotalPages = TOTAL_PAGES_JS_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
    val expectedPanels = tipTotal ?: jsTotalPages

    val seriesSourceUrl = extractSeriesSourceUrl(pageUrl, html)

    // 2. Next button & next-chapter URL (scanned FIRST to honor the next-button-first rule)
    val nextButtonInfo = extractNextButton(pageUrl, normPageUrl, html)
    val jsNextChapterRaw = JS_NEXT_CHAPTER_URL_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
    val jsNextChapterUrl =
      jsNextChapterRaw
        ?.takeIf { it.isNotEmpty() && !it.startsWith("javascript", ignoreCase = true) && it != "#" }
        ?.let { MangaUtils.resolveUrl(pageUrl, it) }
        ?.takeIf { MangaUtils.isSafeHttpUrl(it) && MangaUtils.chapterKey(it) != key }

    val directNextChapterHref =
      nextButtonInfo.href?.takeIf { MangaUtils.chapterKey(it) != key }
        ?: jsNextChapterUrl

    // 3. Panel URL extraction: prioritize `imgsrcs` / JS array, then reader DOM <img> elements
    val scrambleDetected = SCRAMBLE_MARKER_REGEX.containsMatchIn(html)
    val explicitSpec = parseExplicitTileSpec(html)
    val extractedPanels = LinkedHashSet<String>()
    var encryptedImgsrcsUnsupported = false

    val imgsrcsMatch = IMGSRCS_QUOTED_REGEX.find(html)
    if (imgsrcsMatch != null) {
      val rawPayload = imgsrcsMatch.groupValues[1].trim()
      val decodedList = decodeImgsrcsPayload(rawPayload, html, pageUrl)
      if (decodedList.isNotEmpty()) {
        extractedPanels.addAll(decodedList)
      } else if (rawPayload.length >= 24) {
        // Likely encrypted with an external chapter.js key; trigger WebView fallback cleanly
        encryptedImgsrcsUnsupported = true
      }
    }

    if (extractedPanels.isEmpty()) {
      val arrMatch = IMGSRCS_ARRAY_REGEX.find(html)
      if (arrMatch != null) {
        val body = arrMatch.groupValues[1]
        for (m in QUOTED_URL_REGEX.findAll(body)) {
          val resolved = MangaUtils.resolveUrl(pageUrl, unescapeJsUrl(m.groupValues[1]))
          if (isValidPanelUrl(resolved)) extractedPanels.add(resolved)
        }
      }
    }

    if (extractedPanels.isEmpty()) {
      extractedPanels.addAll(extractDomImgUrls(pageUrl, html))
    }

    val panelUrls = extractedPanels.toList()

    // 4. Determine whether native tile descrambling can handle scrambled panels or WebView fallback is required
    val hasCspiclink = panelUrls.any { "cspiclink" in it.lowercase(Locale.US) }
    val needsCanvasFallback =
      (scrambleDetected || hasCspiclink) && explicitSpec == null && (hasCspiclink || "<canvas" in html.lowercase(Locale.US))
    val panelDescrambleSpecs =
      if (explicitSpec != null && explicitSpec.isValid()) {
        panelUrls.indices.associateWith { explicitSpec }
      } else {
        emptyMap()
      }

    // Multi-page page where HTML only gave 1 page instead of full chapter (e.g. pg-1/25 without imgsrcs)
    val isIncompleteMultiPage =
      tipCur != null &&
        tipTotal != null &&
        tipCur < tipTotal &&
        panelUrls.size < tipTotal

    val requiresFallback: Boolean
    val fallbackReason: String?
    when {
      encryptedImgsrcsUnsupported -> {
        requiresFallback = true
        fallbackReason = "Encrypted imgsrcs requires JS execution"
      }
      needsCanvasFallback -> {
        requiresFallback = true
        fallbackReason = "Canvas/scrambled chapter without explicit tile map"
      }
      panelUrls.isEmpty() -> {
        requiresFallback = true
        fallbackReason = "No panel URLs found in static HTML"
      }
      isIncompleteMultiPage && directNextChapterHref == null -> {
        // Multi-page chapter where static HTML only has the current sub-page (we can still handle
        // multi-page via headless sub-page stepping if nextButtonHref is a valid same-chapter pg-2!)
        requiresFallback = nextButtonInfo.href == null
        fallbackReason = if (requiresFallback) "Multi-page chapter without static next-page link" else null
      }
      else -> {
        requiresFallback = false
        fallbackReason = null
      }
    }

    return HeadlessChapterParseResult(
      pageUrl = pageUrl,
      series = series,
      chapter = chapter,
      chapterName = chapterName,
      chapterNumber = chapterNumber,
      seriesSourceUrl = seriesSourceUrl,
      panelUrls = panelUrls,
      nextButtonHref = nextButtonInfo.href,
      nextChapterUrl = directNextChapterHref,
      hasNextButton = nextButtonInfo.hasNextButton || directNextChapterHref != null,
      expectedPanels = expectedPanels,
      pageTip = pageTip,
      panelDescrambleSpecs = panelDescrambleSpecs,
      requiresWebViewFallback = requiresFallback,
      fallbackReason = fallbackReason,
      detectedCanvasOrScramble = scrambleDetected || hasCspiclink,
    )
  }

  private fun decodeImgsrcsPayload(raw: String, fullHtml: String, baseUrl: String): List<String> {
    if (raw.isBlank()) return emptyList()

    // Case 1: Plain URL list separated by commas or whitespace
    if (raw.contains("http://", ignoreCase = true) || raw.contains("https://", ignoreCase = true) || raw.startsWith("//")) {
      return splitAndNormalizeUrls(raw, baseUrl)
    }

    // Case 2: Plain Base64-encoded comma-separated URLs
    val b64Decoded = decodeBase64Flexible(raw)
    if (b64Decoded != null) {
      val asText = String(b64Decoded, Charsets.UTF_8)
      if (asText.contains("http://", ignoreCase = true) || asText.contains("https://", ignoreCase = true) || asText.contains("//")) {
        val parsed = splitAndNormalizeUrls(asText, baseUrl)
        if (parsed.isNotEmpty()) return parsed
      }

      // Case 3: Inline CryptoJS AES-CBC decryption if hex key & iv are present right in the HTML
      val hexMatches = CRYPTO_KEY_HEX_REGEX.findAll(fullHtml).map { it.groupValues[1] }.toList()
      if (hexMatches.size >= 2) {
        val keyBytes = hexToBytes(hexMatches[0])
        val ivBytes = hexToBytes(hexMatches[1])
        if (keyBytes != null && ivBytes != null && (keyBytes.size == 16 || keyBytes.size == 24 || keyBytes.size == 32) && ivBytes.size == 16) {
          try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val plain = String(cipher.doFinal(b64Decoded), Charsets.UTF_8)
            val parsed = splitAndNormalizeUrls(plain, baseUrl)
            if (parsed.isNotEmpty()) return parsed
          } catch (_: Throwable) {
          }
        }
      }
    }
    return emptyList()
  }

  private fun splitAndNormalizeUrls(rawText: String, baseUrl: String): List<String> {
    val out = LinkedHashSet<String>()
    rawText.split(',', '\n', '\r').forEach { token ->
      val cleaned = unescapeJsUrl(token.trim().trim('"', '\''))
      if (cleaned.isNotEmpty()) {
        val resolved = MangaUtils.resolveUrl(baseUrl, cleaned)
        if (isValidPanelUrl(resolved)) {
          out.add(resolved)
        }
      }
    }
    return out.toList()
  }

  private fun extractDomImgUrls(pageUrl: String, html: String): List<String> {
    val out = LinkedHashSet<String>()
    var scopedHtml: String? = null
    for (pattern in CONTAINER_PATTERNS) {
      val m = pattern.find(html)
      if (m != null) {
        scopedHtml = m.groupValues[1]
        break
      }
    }

    val targetHtml = scopedHtml ?: html
    val requireChapterClass = scopedHtml == null

    for (match in IMG_TAG_REGEX.findAll(targetHtml)) {
      val attrs = parseAttributes(match.groupValues[1])
      val cls = (attrs["class"] ?: "").lowercase(Locale.US)
      if (Regex("avatar|icon|logo|emoji|badge|banner|thumb").containsMatchIn(cls)) continue
      if (requireChapterClass) {
        val looksLikeChapterImg =
          "manga_pic" in cls ||
            "wp-manga-chapter-img" in cls ||
            "chapter-img" in cls ||
            "comic-page" in cls ||
            attrs.containsKey("data-original") ||
            attrs.containsKey("data-lazy-src")
        if (!looksLikeChapterImg) continue
      }

      val candidate = pickBestImgAttr(attrs) ?: continue
      val resolved = MangaUtils.resolveUrl(pageUrl, decodeHtmlEntities(candidate))
      if (isValidPanelUrl(resolved)) {
        out.add(resolved)
      }
    }
    return out.toList()
  }

  private fun pickBestImgAttr(attrs: Map<String, String>): String? {
    val hdKeys =
      listOf(
        "data-full-src",
        "data-original",
        "data-hi-res-src",
        "data-raw-src",
        "data-src",
        "data-lazy-src",
        "data-url",
        "data-cfsrc",
        "data-echo",
        "data-img",
      )
    for (k in hdKeys) {
      val v = attrs[k]?.trim().orEmpty()
      if (v.isNotEmpty() && !BAD_IMG_REGEX.containsMatchIn(v)) return v
    }
    val srcset = attrs["data-srcset"] ?: attrs["srcset"]
    if (!srcset.isNullOrBlank()) {
      val best = pickBestSrcset(srcset)
      if (best.isNotEmpty()) return best
    }
    val src = attrs["src"]?.trim().orEmpty()
    if (src.isNotEmpty() && !BAD_IMG_REGEX.containsMatchIn(src) && !LOW_RES_HINT_REGEX.containsMatchIn(src)) {
      return src
    }
    return src.takeIf { it.isNotEmpty() && !BAD_IMG_REGEX.containsMatchIn(it) }
  }

  private fun pickBestSrcset(raw: String): String {
    var bestUrl = ""
    var bestScore = -1.0
    raw.split(',').forEach { part ->
      val tokens = part.trim().split(Regex("\\s+"))
      val url = tokens.getOrNull(0)?.trim().orEmpty()
      if (url.isEmpty() || BAD_IMG_REGEX.containsMatchIn(url)) return@forEach
      val desc = tokens.getOrNull(1)?.lowercase(Locale.US).orEmpty()
      val score =
        when {
          desc.endsWith("w") -> desc.dropLast(1).toDoubleOrNull() ?: 1.0
          desc.endsWith("x") -> (desc.dropLast(1).toDoubleOrNull() ?: 1.0) * 1000.0
          else -> 1.0
        }
      if (score > bestScore) {
        bestScore = score
        bestUrl = url
      }
    }
    return bestUrl
  }

  private data class NextButtonInfo(
    val hasNextButton: Boolean,
    val href: String?,
  )

  private fun extractNextButton(pageUrl: String, normPageUrl: String, html: String): NextButtonInfo {
    var fallbackHref: String? = null
    for (match in ANCHOR_TAG_REGEX.findAll(html)) {
      val attrs = parseAttributes(match.groupValues[1])
      val cls = (attrs["class"] ?: "").lowercase(Locale.US)
      val rel = (attrs["rel"] ?: "").lowercase(Locale.US)
      if ("disabled" in cls.split(Regex("\\s+")) || attrs.containsKey("disabled")) continue

      val rawHref = decodeHtmlEntities(attrs["href"]?.trim().orEmpty())
      if (rawHref.isEmpty() || rawHref == "#" || rawHref.startsWith("javascript", ignoreCase = true)) continue

      val resolved = MangaUtils.resolveUrl(pageUrl, rawHref)
      if (!MangaUtils.isSafeHttpUrl(resolved)) continue
      if (MangaUtils.normalizePageUrl(resolved) == normPageUrl) continue

      val isPrimarySelector =
        "next_page" in cls ||
          rel == "next" ||
          "pg_next" in cls ||
          "next_chap" in cls ||
          "next-chap" in cls ||
          "btn-next" in cls
      if (isPrimarySelector) {
        return NextButtonInfo(hasNextButton = true, href = resolved)
      }

      if (fallbackHref == null) {
        val text = cleanText(match.groupValues[2]).lowercase(Locale.US)
        if (text in NEXT_BUTTON_TEXTS) {
          fallbackHref = resolved
        }
      }
    }

    if (fallbackHref != null) {
      return NextButtonInfo(hasNextButton = true, href = fallbackHref)
    }

    for (match in BUTTON_TAG_REGEX.findAll(html)) {
      val attrs = parseAttributes(match.groupValues[1])
      val cls = (attrs["class"] ?: "").lowercase(Locale.US)
      if ("disabled" in cls.split(Regex("\\s+")) || attrs.containsKey("disabled")) continue
      val text = cleanText(match.groupValues[2]).lowercase(Locale.US)
      if (text in NEXT_BUTTON_TEXTS) {
        return NextButtonInfo(hasNextButton = true, href = null)
      }
    }

    return NextButtonInfo(hasNextButton = false, href = null)
  }

  private fun extractSeriesSourceUrl(pageUrl: String, html: String): String? {
    for (match in SERIES_LINK_REGEX.findAll(html)) {
      val raw = decodeHtmlEntities(match.groupValues[1].trim())
      if (raw.isEmpty() || raw == "#" || raw.startsWith("javascript", ignoreCase = true)) continue
      if (Regex("/(chapter|chap|ch|ep|episode)[-_./]?\\d+", RegexOption.IGNORE_CASE).containsMatchIn(raw)) continue
      if (Regex("/home/|/genre/|/search/|/tag/", RegexOption.IGNORE_CASE).containsMatchIn(raw)) continue
      val resolved = MangaUtils.resolveUrl(pageUrl, raw)
      if (MangaUtils.isSafeHttpUrl(resolved)) return resolved
    }
    val canonical = CANONICAL_LINK_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
    if (!canonical.isNullOrBlank()) {
      val resolved = MangaUtils.resolveUrl(pageUrl, decodeHtmlEntities(canonical))
      if (
        MangaUtils.isSafeHttpUrl(resolved) &&
          !Regex("/(chapter|chap|ch|ep|episode)[-_./]?\\d+", RegexOption.IGNORE_CASE).containsMatchIn(resolved)
      ) {
        return resolved
      }
    }
    return pageUrl.takeIf { MangaUtils.isSafeHttpUrl(it) }
  }

  private fun parseExplicitTileSpec(html: String): TileDescrambleSpec? {
    val orderMatch = EXPLICIT_TILE_ORDER_REGEX.find(html) ?: return null
    val nums =
      orderMatch.groupValues[1]
        .split(',')
        .mapNotNull { it.trim().toIntOrNull() }
    if (nums.size < 4) return null
    val explicitCols = EXPLICIT_COLS_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
    val explicitRows = EXPLICIT_ROWS_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
    val cols: Int
    val rows: Int
    if (explicitCols != null && explicitRows != null && explicitCols * explicitRows == nums.size) {
      cols = explicitCols
      rows = explicitRows
    } else {
      val side = kotlin.math.sqrt(nums.size.toDouble()).toInt()
      if (side * side != nums.size) return null
      cols = side
      rows = side
    }
    return NativeTileDescrambler.buildSpecFromOrder(cols, rows, nums, ScrambleMode.EXPLICIT_GRID)
  }

  private fun parseAttributes(rawAttrs: String): Map<String, String> {
    val map = HashMap<String, String>()
    for (m in ATTR_REGEX.findAll(rawAttrs)) {
      val name = m.groupValues[1].lowercase(Locale.US)
      val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
      map[name] = value
    }
    return map
  }

  private fun isValidPanelUrl(url: String): Boolean {
    if (url.isBlank()) return false
    if (BAD_IMG_REGEX.containsMatchIn(url)) return false
    return MangaUtils.isSafeHttpUrl(url) || url.startsWith("data:image/", ignoreCase = true)
  }

  private fun unescapeJsUrl(raw: String): String =
    raw.replace("\\/", "/").replace("\\u002F", "/").replace("\\u002f", "/")

  private fun cleanText(raw: String): String =
    decodeHtmlEntities(STRIP_HTML_REGEX.replace(raw, " ")).replace(Regex("\\s+"), " ").trim()

  private fun decodeHtmlEntities(input: String): String =
    input
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&#x27;", "'")
      .replace("&nbsp;", " ")
      .replace("&rsaquo;", "›")

  private fun decodeBase64Flexible(input: String): ByteArray? {
    val cleaned = input.trim().replace("\\s+".toRegex(), "")
    if (cleaned.length < 8) return null
    return try {
      java.util.Base64.getDecoder().decode(cleaned)
    } catch (_: Throwable) {
      try {
        android.util.Base64.decode(cleaned, android.util.Base64.DEFAULT)
      } catch (_: Throwable) {
        null
      }
    }
  }

  private fun hexToBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    return try {
      ByteArray(hex.length / 2) { idx ->
        hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
      }
    } catch (_: Throwable) {
      null
    }
  }

  private val NEXT_BUTTON_TEXTS =
    setOf("next", "next page", "next chapter", "next >", "next ›", "next ep")
}
