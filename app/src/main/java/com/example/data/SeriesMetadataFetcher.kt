package com.example.data

import android.webkit.CookieManager
import com.example.model.MetadataCandidate
import com.example.model.MetadataSourceOption
import com.example.model.SeriesMetadata
import com.example.scraper.MangaUtils
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

class SeriesMetadataFetcher(
  private val canUseWebViewCookies: () -> Boolean = { true },
  private val mangaGoHtmlFallback: (suspend (url: String) -> String?)? = null,
) {

  data class MangaGoSearchHit(
    val title: String,
    val detailUrl: String,
    val coverUrl: String? = null,
    val latestChapter: String = "",
    val genres: List<String> = emptyList(),
    val alternativeTitles: List<String> = emptyList(),
  )

  private val client: OkHttpClient =
    OkHttpClient.Builder()
      .connectionPool(ConnectionPool(8, 45, TimeUnit.SECONDS))
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .callTimeout(20, TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .followRedirects(false)
      .followSslRedirects(false)
      .build()

  fun trimNetworkCaches() {
    try {
      client.connectionPool.evictAll()
    } catch (_: Throwable) {
    }
  }

  private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
  private val browserUa =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
      "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

  suspend fun searchSeries(
    seriesName: String,
    queryOverride: String? = null,
    sourceOption: MetadataSourceOption = MetadataSourceOption.AUTO,
  ): SeriesMetadata? =
    withContext(Dispatchers.IO) {
      val query = cleanSearchQuery(queryOverride?.takeIf { it.isNotBlank() } ?: seriesName)
      if (query.isBlank() || query.equals("Unknown", ignoreCase = true)) {
        return@withContext null
      }

      AppDiagnostics.record("META", "Lookup '$seriesName' (query='$query', source=$sourceOption)")
      try {
        val result =
          when (sourceOption) {
            MetadataSourceOption.MANGAGO ->
              safeProviderSuspend("MangaGo") { searchMangaGoBest(seriesName, query)?.metadata }
            MetadataSourceOption.MANGAUPDATES ->
              safeProviderSuspend("MangaUpdates") { searchMangaUpdatesWithAliasFallback(seriesName, query) }
            MetadataSourceOption.ANIME_PLANET ->
              safeProvider("Anime-Planet") { searchAnimePlanet(seriesName, query) }
            MetadataSourceOption.ANILIST ->
              safeProvider("AniList") { searchAniListCandidates(seriesName, query, limit = 8).firstOrNull()?.metadata }
            MetadataSourceOption.MYANIMELIST ->
              safeProvider("MyAnimeList") { searchJikanCandidates(seriesName, query, limit = 8).firstOrNull()?.metadata }
            MetadataSourceOption.MANGADEX ->
              safeProvider("MangaDex") { searchMangaDexCandidates(seriesName, query, limit = 8).firstOrNull()?.metadata }
            MetadataSourceOption.AUTO -> searchAllAndMerge(seriesName, query)
          }
        AppDiagnostics.record(
          "META",
          if (result != null) "Lookup '$seriesName' matched via ${result.metadataSource}"
          else "Lookup '$seriesName' returned no match",
        )
        result
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "Unexpected metadata lookup crash for '$seriesName'", t)
        null
      }
    }

  /**
   * Returns ranked search candidates across one or all sources so the user can pick the exact
   * match when a manhwa has multiple alternative names.
   */
  suspend fun searchCandidates(
    seriesName: String,
    queryOverride: String? = null,
    sourceOption: MetadataSourceOption = MetadataSourceOption.AUTO,
  ): List<MetadataCandidate> =
    withContext(Dispatchers.IO) {
      val query = cleanSearchQuery(queryOverride?.takeIf { it.isNotBlank() } ?: seriesName)
      if (query.isBlank() || query.equals("Unknown", ignoreCase = true)) {
        return@withContext emptyList()
      }

      AppDiagnostics.record("META", "Candidate search '$query' (source=$sourceOption)")
      val out = mutableListOf<MetadataCandidate>()
      when (sourceOption) {
        MetadataSourceOption.MANGAGO ->
          safeProviderSuspend("MangaGo") { out.addAll(searchMangaGoCandidates(seriesName, query, limit = 5)) }
        MetadataSourceOption.MANGAUPDATES -> {
          safeProviderSuspend("MangaUpdates") {
            val direct = searchMangaUpdatesCandidates(seriesName, query, limit = 5)
            out.addAll(direct)
            if ((direct.maxOfOrNull { it.matchScore } ?: 0.0) < 0.72) {
              val mgHit = searchMangaGoCandidates(seriesName, query, limit = 2).firstOrNull()
              val aliases =
                if (mgHit != null) {
                  (listOf(mgHit.canonicalTitle) + mgHit.alternativeTitles)
                    .map { cleanSearchQuery(it) }
                    .filter { it.length >= 2 && !it.equals(query, ignoreCase = true) }
                    .distinct()
                    .take(2)
                } else emptyList()
              aliases.forEach { alias ->
                searchMangaUpdatesCandidates(seriesName, alias, limit = 3).forEach { cand ->
                  out.add(cand.copy(matchScore = maxOf(cand.matchScore, scoreCandidateAliases(query, cand) + 0.15)))
                }
              }
            }
          }
        }
        MetadataSourceOption.ANIME_PLANET ->
          safeProvider("Anime-Planet") {
            searchAnimePlanet(seriesName, query)?.let {
              out.add(MetadataCandidate(canonicalTitle = query, matchScore = 0.75, metadata = it))
            }
          }
        MetadataSourceOption.ANILIST ->
          safeProvider("AniList") { out.addAll(searchAniListCandidates(seriesName, query, limit = 5)) }
        MetadataSourceOption.MYANIMELIST ->
          safeProvider("MyAnimeList") { out.addAll(searchJikanCandidates(seriesName, query, limit = 5)) }
        MetadataSourceOption.MANGADEX ->
          safeProvider("MangaDex") { out.addAll(searchMangaDexCandidates(seriesName, query, limit = 5)) }
        MetadataSourceOption.AUTO -> {
          val muDirect =
            safeProviderSuspend("MangaUpdates") { searchMangaUpdatesCandidates(seriesName, query, limit = 5) }
              ?: emptyList()
          out.addAll(muDirect)

          val mgList =
            safeProviderSuspend("MangaGo") { searchMangaGoCandidates(seriesName, query, limit = 4) }
              ?: emptyList()
          out.addAll(mgList)

          // Bridge MangaGo canonical/alternative titles -> MangaUpdates if direct MU search didn't hit cleanly
          val bestMuScore = muDirect.maxOfOrNull { it.matchScore } ?: 0.0
          if (bestMuScore < 0.72 && mgList.isNotEmpty()) {
            val mgTop = mgList.first()
            val bridgeQueries =
              (listOf(mgTop.canonicalTitle) + mgTop.alternativeTitles)
                .map { cleanSearchQuery(it) }
                .filter { it.length >= 2 && !it.equals(query, ignoreCase = true) }
                .distinct()
                .sortedByDescending { candidateTitleLatinScore(it) }
                .take(2)
            bridgeQueries.forEach { alias ->
              safeProviderSuspend("MangaUpdatesAlias") {
                searchMangaUpdatesCandidates(seriesName, alias, limit = 3)
              }?.forEach { muAliasCand ->
                val boosted = maxOf(muAliasCand.matchScore, mgTop.matchScore * 0.96)
                out.add(muAliasCand.copy(matchScore = boosted))
              }
            }
          }

          safeProvider("AniList") { out.addAll(searchAniListCandidates(seriesName, query, limit = 3)) }
          safeProvider("Anime-Planet") {
            searchAnimePlanet(seriesName, query)?.let {
              out.add(MetadataCandidate(canonicalTitle = query, matchScore = 0.72, metadata = it))
            }
          }
          safeProvider("MyAnimeList") { out.addAll(searchJikanCandidates(seriesName, query, limit = 3)) }
          safeProvider("MangaDex") { out.addAll(searchMangaDexCandidates(seriesName, query, limit = 3)) }
        }
      }

      val seenKeys = HashSet<String>()
      out
        .filter { cand ->
          val key =
            "${cand.metadata.metadataSource}::${cand.metadata.sourceUrl.ifBlank { cand.canonicalTitle }}"
              .lowercase(Locale.US)
          seenKeys.add(key)
        }
        .sortedWith(
          compareByDescending<MetadataCandidate> { it.matchScore }
            .thenByDescending { it.metadata.metadataSource == "MangaUpdates" }
            .thenByDescending { it.metadata.metadataSource == "MangaGo" }
            .thenByDescending { completenessScore(it.metadata) }
        )
        .take(10)
    }

  suspend fun fetchCoverBytes(url: String?): ByteArray? =
    withContext(Dispatchers.IO) {
      val target = url?.trim()?.takeIf { MangaUtils.isSafeHttpUrl(it) } ?: return@withContext null
      try {
        val referer =
          when {
            MangaUtils.isSameOrSubdomainHost(target, "mangago.me") ||
              MangaUtils.isSameOrSubdomainHost(target, "mangapicgallery.com") -> "https://www.mangago.me/"
            MangaUtils.isSameOrSubdomainHost(target, "mangaupdates.com") -> "https://www.mangaupdates.com/"
            MangaUtils.isSameOrSubdomainHost(target, "anime-planet.com") -> "https://www.anime-planet.com/"
            MangaUtils.isSameOrSubdomainHost(target, "mangadex.org") -> "https://mangadex.org/"
            MangaUtils.isSameOrSubdomainHost(target, "anilist.co") -> "https://anilist.co/"
            else -> target
          }
        val cookieForOrigin =
          if (MangaUtils.isSameOrSubdomainHost(target, "mangago.me") ||
            MangaUtils.isSameOrSubdomainHost(target, "mangapicgallery.com")
          ) {
            readCookiesSafe("https://www.mangago.me")
          } else null
        executeWithSafeRedirects(target, referer, cookieForOrigin, "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")?.use { resp ->
          if (!resp.isSuccessful) {
            AppDiagnostics.record("WARNING", "Cover HTTP ${resp.code} for $target")
            return@withContext null
          }
          val bytes = readBoundedBytes(resp, MAX_COVER_BYTES) ?: return@withContext null
          if (bytes.size < 256) return@withContext null
          bytes
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Cover download failed for $target", t)
        null
      }
    }

  private inline fun <T> safeProvider(name: String, block: () -> T?): T? {
    return try {
      block()
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Metadata provider '$name' failed safely", t)
      null
    }
  }

  private suspend inline fun <T> safeProviderSuspend(name: String, block: suspend () -> T?): T? {
    return try {
      block()
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Metadata provider '$name' failed safely", t)
      null
    }
  }

  private suspend fun searchAllAndMerge(seriesName: String, query: String): SeriesMetadata? {
    val mgCand = safeProviderSuspend("MangaGo") { searchMangaGoBest(seriesName, query) }
    var muCand = safeProviderSuspend("MangaUpdates") { searchMangaUpdatesCandidates(seriesName, query, limit = 6).firstOrNull() }

    // Bridge MangaGo's alternative names -> MangaUpdates so manhwas with multiple titles still get real MangaUpdates data
    if ((muCand == null || muCand.matchScore < 0.72) && mgCand != null) {
      val bridgeQueries =
        (listOf(mgCand.canonicalTitle) + mgCand.alternativeTitles)
          .map { cleanSearchQuery(it) }
          .filter { it.length >= 2 && !it.equals(query, ignoreCase = true) }
          .distinct()
          .sortedByDescending { candidateTitleLatinScore(it) }
          .take(3)
      for (alias in bridgeQueries) {
        val hit =
          safeProviderSuspend("MangaUpdatesAlias") {
            searchMangaUpdatesCandidates(seriesName, alias, limit = 4).firstOrNull()
          }
        if (hit != null && hit.matchScore >= 0.65) {
          muCand =
            hit.copy(
              matchScore = maxOf(hit.matchScore, mgCand.matchScore),
              metadata = hit.metadata.copy(metadataSource = "MangaUpdates (via MangaGo)"),
            )
          AppDiagnostics.record("META", "Bridged '$query' -> MangaGo '${mgCand.canonicalTitle}' -> MangaUpdates '${hit.canonicalTitle}'")
          break
        }
      }
    }

    var best: SeriesMetadata? =
      when {
        muCand != null && mgCand != null -> {
          if (muCand.matchScore >= 0.55 || mgCand.matchScore < 0.65) {
            mergeMetadata(muCand.metadata, mgCand.metadata)
          } else {
            mergeMetadata(mgCand.metadata, muCand.metadata)
          }
        }
        muCand != null -> muCand.metadata
        mgCand != null -> mgCand.metadata
        else -> null
      }

    if (best != null && isCompleteEnough(best)) {
      return best
    }

    val fallbackProviders: List<Pair<String, () -> SeriesMetadata?>> =
      listOf(
        "AniList" to { searchAniListCandidates(seriesName, query, limit = 6).firstOrNull()?.metadata },
        "Anime-Planet" to { searchAnimePlanet(seriesName, query) },
        "MyAnimeList" to { searchJikanCandidates(seriesName, query, limit = 6).firstOrNull()?.metadata },
        "MangaDex" to { searchMangaDexCandidates(seriesName, query, limit = 6).firstOrNull()?.metadata },
      )

    for ((name, provider) in fallbackProviders) {
      val candidate = safeProvider(name, provider) ?: continue
      best = if (best == null) candidate else mergeMetadata(best, candidate)
      if (isCompleteEnough(best)) break
    }
    return best
  }

  private fun isCompleteEnough(meta: SeriesMetadata): Boolean {
    return !meta.coverUrl.isNullOrBlank() &&
      meta.totalChapters.isNotBlank() &&
      meta.releaseDate.isNotBlank() &&
      meta.mainGenre.isNotBlank() &&
      meta.synopsis.isNotBlank()
  }

  private fun completenessScore(meta: SeriesMetadata): Int {
    var score = 0
    if (!meta.coverUrl.isNullOrBlank()) score += 2
    if (meta.totalChapters.isNotBlank()) score += 1
    if (meta.releaseDate.isNotBlank()) score += 1
    if (meta.mainGenre.isNotBlank()) score += 1
    if (meta.synopsis.isNotBlank()) score += 1
    if (meta.author.isNotBlank()) score += 1
    return score
  }

  private fun mergeMetadata(primary: SeriesMetadata, secondary: SeriesMetadata): SeriesMetadata {
    val mergedGenres =
      if (primary.genres.isNotEmpty()) primary.genres else secondary.genres
    val resolvedMainGenre =
      primary.mainGenre.ifBlank { secondary.mainGenre.ifBlank { mergedGenres.firstOrNull() ?: "" } }
    val mergedSource =
      when {
        primary.metadataSource.isBlank() -> secondary.metadataSource
        else -> primary.metadataSource
      }
    return primary.copy(
      coverUrl = primary.coverUrl?.takeIf { it.isNotBlank() } ?: secondary.coverUrl,
      author = primary.author.ifBlank { secondary.author },
      status = primary.status.ifBlank { secondary.status },
      totalChapters = primary.totalChapters.ifBlank { secondary.totalChapters },
      releaseDate = primary.releaseDate.ifBlank { secondary.releaseDate },
      mainGenre = resolvedMainGenre,
      genres = mergedGenres,
      synopsis = primary.synopsis.ifBlank { secondary.synopsis },
      sourceUrl = primary.sourceUrl.ifBlank { secondary.sourceUrl },
      metadataSource = mergedSource,
    )
  }

  // ---------------- 0. MangaGo Search & Series Detail ----------------

  private suspend fun searchMangaGoBest(seriesName: String, query: String): MetadataCandidate? {
    return searchMangaGoCandidates(seriesName, query, limit = 3).firstOrNull()
  }

  private suspend fun searchMangaGoCandidates(
    seriesName: String,
    query: String,
    limit: Int,
  ): List<MetadataCandidate> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val searchUrl = "https://www.mangago.me/r/l_search/?name=$encoded"
    val searchHtml = fetchMangaGoHtml(searchUrl) ?: return emptyList()

    // Direct redirect to a single manga detail page?
    if ("#chapter_table" in searchHtml || "manga_info" in searchHtml) {
      val canonicalUrl = extractMetaContent(searchHtml, "og:url")?.takeIf { "/read-manga/" in it } ?: searchUrl
      val parsed = parseMangaGoDetailHtml(searchHtml, canonicalUrl, seriesName) ?: return emptyList()
      val score = scoreTitleAndAliases(query, parsed.canonicalTitle, parsed.alternativeTitles)
      return listOf(parsed.copy(matchScore = score))
    }

    val hits = parseMangaGoSearchResults(searchHtml, "https://www.mangago.me/")
    if (hits.isEmpty()) return emptyList()

    val rankedHits =
      hits
        .map { hit ->
          val s = scoreTitleAndAliases(query, hit.title, hit.alternativeTitles)
          hit to s
        }
        .sortedByDescending { it.second }
        .take(limit)

    val out = mutableListOf<MetadataCandidate>()
    for ((hit, baseScore) in rankedHits) {
      val detailHtml = fetchMangaGoHtml(hit.detailUrl)
      val detailed =
        if (!detailHtml.isNullOrBlank()) {
          parseMangaGoDetailHtml(detailHtml, hit.detailUrl, seriesName)
        } else {
          null
        }
      if (detailed != null) {
        val mergedMeta =
          detailed.metadata.copy(
            coverUrl = detailed.metadata.coverUrl?.takeIf { it.isNotBlank() } ?: hit.coverUrl,
            totalChapters = detailed.metadata.totalChapters.ifBlank { hit.latestChapter },
            genres = detailed.metadata.genres.ifEmpty { hit.genres },
            mainGenre =
              detailed.metadata.mainGenre.ifBlank {
                detailed.metadata.genres.firstOrNull() ?: hit.genres.firstOrNull() ?: ""
              },
          )
        val combinedAliases = (detailed.alternativeTitles + hit.alternativeTitles).distinct()
        val finalScore = scoreTitleAndAliases(query, detailed.canonicalTitle, combinedAliases)
        out.add(
          detailed.copy(
            alternativeTitles = combinedAliases,
            matchScore = maxOf(baseScore, finalScore),
            metadata = mergedMeta,
          )
        )
      } else {
        out.add(
          MetadataCandidate(
            canonicalTitle = hit.title,
            alternativeTitles = hit.alternativeTitles,
            matchScore = baseScore,
            metadata =
              SeriesMetadata(
                seriesName = seriesName,
                coverUrl = hit.coverUrl,
                totalChapters = hit.latestChapter,
                mainGenre = hit.genres.firstOrNull() ?: "",
                genres = hit.genres,
                sourceUrl = hit.detailUrl,
                metadataSource = "MangaGo",
              ),
          )
        )
      }
    }
    return out.sortedByDescending { it.matchScore }
  }

  private suspend fun fetchMangaGoHtml(url: String): String? {
    try {
      val reqBuilder =
        Request.Builder()
          .url(url)
          .header("User-Agent", browserUa)
          .header("Referer", "https://www.mangago.me/")
          .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
          .header("Accept-Language", "en-US,en;q=0.9")
      readCookiesSafe("https://www.mangago.me")?.let { cookie ->
        reqBuilder.header("Cookie", cookie)
      }
      client.newCall(reqBuilder.build()).execute().use { resp ->
        if (resp.isSuccessful) {
          val text = readBoundedText(resp, MAX_HTML_BYTES)
          if (!text.isNullOrBlank() && !isCloudflareBlock(text)) {
            return text
          }
        } else {
          AppDiagnostics.record("WARNING", "MangaGo HTTP ${resp.code} for $url — trying helper WebView")
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "MangaGo OkHttp fetch failed for $url — trying helper WebView", t)
    }

    return try {
      mangaGoHtmlFallback?.invoke(url)?.takeIf { it.isNotBlank() && !isCloudflareBlock(it) }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "MangaGo helper WebView fetch failed for $url", t)
      null
    }
  }

  private fun readCookiesSafe(url: String): String? {
    if (!canUseWebViewCookies()) return null
    return try {
      CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
      null
    }
  }

  // ---------------- 1. MangaUpdates API v1 (with Multi-Alias Matching) ----------------

  private suspend fun searchMangaUpdatesWithAliasFallback(seriesName: String, query: String): SeriesMetadata? {
    val direct = searchMangaUpdatesCandidates(seriesName, query, limit = 6)
    val best = direct.firstOrNull()
    if (best != null && best.matchScore >= 0.72) {
      return best.metadata
    }

    // Manhwas have many names; check MangaGo's alternative names and retry MangaUpdates
    val mgHit = searchMangaGoBest(seriesName, query)
    if (mgHit != null) {
      val aliases =
        (listOf(mgHit.canonicalTitle) + mgHit.alternativeTitles)
          .map { cleanSearchQuery(it) }
          .filter { it.length >= 2 && !it.equals(query, ignoreCase = true) }
          .distinct()
          .sortedByDescending { candidateTitleLatinScore(it) }
          .take(3)
      for (alias in aliases) {
        val aliasHit = searchMangaUpdatesCandidates(seriesName, alias, limit = 4).firstOrNull()
        if (aliasHit != null && aliasHit.matchScore >= 0.65) {
          AppDiagnostics.record(
            "META",
            "MangaUpdates alias match via MangaGo: '$query' -> '$alias' -> '${aliasHit.canonicalTitle}'",
          )
          return aliasHit.metadata.copy(metadataSource = "MangaUpdates (via MangaGo)")
        }
      }
    }
    return best?.metadata
  }

  private fun searchMangaUpdatesCandidates(
    seriesName: String,
    query: String,
    limit: Int,
  ): List<MetadataCandidate> {
    val payload =
      JSONObject()
        .put("search", query)
        .put("perpage", 10)
        .toString()
        .toRequestBody(jsonMediaType)

    val req =
      Request.Builder()
        .url("https://api.mangaupdates.com/v1/series/search")
        .post(payload)
        .header("User-Agent", browserUa)
        .header("Accept", "application/json")
        .build()

    val root =
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          AppDiagnostics.record("WARNING", "MangaUpdates HTTP ${resp.code}")
          return emptyList()
        }
        parseJsonObjectSafe(readBoundedText(resp), "MangaUpdates") ?: return emptyList()
      }

    val results = root.optJSONArray("results") ?: return emptyList()
    if (results.length() == 0) return emptyList()

    val initialList = mutableListOf<Pair<JSONObject, Double>>()
    for (i in 0 until results.length()) {
      val rec = results.optJSONObject(i)?.optJSONObject("record") ?: continue
      val title = cleanHtmlText(rec.optString("title", ""))
      val type = rec.optString("type", "")
      var score = scoreTitleMatch(query, title)
      if (type.equals("Manhwa", ignoreCase = true)) score += 0.12
      initialList.add(rec to score)
    }

    // MangaUpdates search order already reflects alias/associated hits even when the primary title differs.
    // Always fetch details for the top ranked hits AND top title-scored hits so associated titles are scored!
    val topByRank = initialList.take(minOf(4, initialList.size))
    val topByTitle = initialList.sortedByDescending { it.second }.take(minOf(4, initialList.size))
    val candidateRecords =
      (topByTitle + topByRank)
        .distinctBy { it.first.optLong("series_id", 0L) }
        .take(maxOf(limit, 4))

    val out = mutableListOf<MetadataCandidate>()
    for ((rec, baseScore) in candidateRecords) {
      val seriesId = rec.optLong("series_id", 0L)
      val detailObj = if (seriesId > 0L) fetchMangaUpdatesDetail(seriesId) else null
      val active = detailObj ?: rec

      val canonicalTitle = cleanHtmlText(active.optString("title", rec.optString("title", ""))).ifBlank { query }
      val associatedTitles = mutableListOf<String>()
      val assocArr = active.optJSONArray("associated") ?: rec.optJSONArray("associated")
      if (assocArr != null) {
        for (i in 0 until assocArr.length()) {
          val t = cleanHtmlText(assocArr.optJSONObject(i)?.optString("title", "") ?: "")
          if (t.isNotEmpty() && !t.equals(canonicalTitle, ignoreCase = true) && t !in associatedTitles) {
            associatedTitles.add(t)
          }
        }
      }

      val genres = mutableListOf<String>()
      val genresArr = active.optJSONArray("genres") ?: rec.optJSONArray("genres")
      if (genresArr != null) {
        for (i in 0 until genresArr.length()) {
          val g = genresArr.optJSONObject(i)?.optString("genre", "")?.trim() ?: ""
          if (g.isNotEmpty() && g !in genres) genres.add(g)
        }
      }

      val authors = mutableListOf<String>()
      val authorsArr = active.optJSONArray("authors")
      if (authorsArr != null) {
        for (i in 0 until authorsArr.length()) {
          val a = cleanHtmlText(authorsArr.optJSONObject(i)?.optString("name", "") ?: "")
          if (a.isNotEmpty() && a !in authors) authors.add(a)
        }
      }

      val coverUrl =
        active.optJSONObject("image")?.optJSONObject("url")?.optString("original", "")
          ?.takeIf { it.isNotBlank() }
          ?: rec.optJSONObject("image")?.optJSONObject("url")?.optString("original", "")
            ?.takeIf { it.isNotBlank() }

      val latestChapter = active.optInt("latest_chapter", rec.optInt("latest_chapter", 0))
      val statusRaw = active.optString("status", "")
      val parsedChaptersFromStatus =
        Regex("(\\d+)\\s+Chapters?", RegexOption.IGNORE_CASE).find(statusRaw)?.groupValues?.getOrNull(1)
      val chaptersStr =
        when {
          !parsedChaptersFromStatus.isNullOrBlank() -> parsedChaptersFromStatus
          latestChapter > 0 -> latestChapter.toString()
          else -> ""
        }

      val pubStatus =
        when {
          statusRaw.contains("Complete", ignoreCase = true) -> "Completed"
          statusRaw.contains("Hiatus", ignoreCase = true) -> "Hiatus"
          statusRaw.contains("Ongoing", ignoreCase = true) -> "Ongoing"
          active.optBoolean("completed", false) -> "Completed"
          else -> ""
        }

      val year = active.optString("year", rec.optString("year", "")).trim()
      val description = cleanHtmlText(active.optString("description", rec.optString("description", "")))
      val sourceUrl = active.optString("url", rec.optString("url", ""))

      val type = active.optString("type", rec.optString("type", ""))
      var finalScore = scoreTitleAndAliases(query, canonicalTitle, associatedTitles)
      if (type.equals("Manhwa", ignoreCase = true)) finalScore += 0.1
      finalScore = maxOf(finalScore, baseScore)

      val meta =
        SeriesMetadata(
          seriesName = seriesName,
          coverUrl = coverUrl,
          author = authors.take(3).joinToString(", "),
          status = pubStatus,
          totalChapters = chaptersStr,
          releaseDate = year,
          mainGenre = genres.firstOrNull() ?: "",
          genres = genres,
          synopsis = description,
          sourceUrl = sourceUrl,
          metadataSource = "MangaUpdates",
        )
      out.add(
        MetadataCandidate(
          canonicalTitle = canonicalTitle,
          alternativeTitles = associatedTitles.take(6),
          matchScore = finalScore,
          metadata = meta,
        )
      )
    }

    return out.sortedByDescending { it.matchScore }.take(limit)
  }

  private fun fetchMangaUpdatesDetail(seriesId: Long): JSONObject? {
    return try {
      val req =
        Request.Builder()
          .url("https://api.mangaupdates.com/v1/series/$seriesId")
          .header("User-Agent", browserUa)
          .header("Accept", "application/json")
          .build()
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        parseJsonObjectSafe(readBoundedText(resp), "MangaUpdatesDetail")
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "MangaUpdates detail failed for $seriesId", t)
      null
    }
  }

  // ---------------- 2. AniList GraphQL API ----------------

  private fun searchAniListCandidates(
    seriesName: String,
    query: String,
    limit: Int,
  ): List<MetadataCandidate> {
    val gql =
      """
      query (${'$'}search: String) {
        Page(perPage: 8) {
          media(search: ${'$'}search, type: MANGA, sort: SEARCH_MATCH) {
            id
            siteUrl
            countryOfOrigin
            title { english romaji native }
            synonyms
            coverImage { extraLarge large }
            chapters
            status
            startDate { year month day }
            genres
            description(asHtml: false)
            staff(perPage: 4) {
              edges {
                role
                node { name { full } }
              }
            }
          }
        }
      }
      """.trimIndent()

    val bodyObj =
      JSONObject()
        .put("query", gql)
        .put("variables", JSONObject().put("search", query))

    val req =
      Request.Builder()
        .url("https://graphql.anilist.co")
        .post(bodyObj.toString().toRequestBody(jsonMediaType))
        .header("User-Agent", browserUa)
        .header("Accept", "application/json")
        .build()

    val root =
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          AppDiagnostics.record("WARNING", "AniList HTTP ${resp.code}")
          return emptyList()
        }
        parseJsonObjectSafe(readBoundedText(resp), "AniList") ?: return emptyList()
      }

    val items =
      root.optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media") ?: return emptyList()
    if (items.length() == 0) return emptyList()

    val out = mutableListOf<MetadataCandidate>()
    for (i in 0 until items.length()) {
      val media = items.optJSONObject(i) ?: continue
      val tObj = media.optJSONObject("title")
      val english = tObj?.optString("english", "")?.trim() ?: ""
      val romaji = tObj?.optString("romaji", "")?.trim() ?: ""
      val native = tObj?.optString("native", "")?.trim() ?: ""
      val synList = mutableListOf<String>()
      val synArr = media.optJSONArray("synonyms")
      if (synArr != null) {
        for (j in 0 until synArr.length()) {
          val s = synArr.optString(j, "").trim()
          if (s.isNotEmpty()) synList.add(s)
        }
      }
      val primaryTitle = english.ifBlank { romaji.ifBlank { native.ifBlank { query } } }
      val aliases = (listOf(english, romaji, native) + synList).filter { it.isNotBlank() && it != primaryTitle }.distinct()
      var score = scoreTitleAndAliases(query, primaryTitle, aliases)
      if (media.optString("countryOfOrigin") == "KR") score += 0.1

      val genres = mutableListOf<String>()
      val gArr = media.optJSONArray("genres")
      if (gArr != null) {
        for (j in 0 until gArr.length()) {
          val g = gArr.optString(j, "").trim()
          if (g.isNotEmpty() && g !in genres) genres.add(g)
        }
      }

      val authors = mutableListOf<String>()
      val staffEdges = media.optJSONObject("staff")?.optJSONArray("edges")
      if (staffEdges != null) {
        for (j in 0 until staffEdges.length()) {
          val name =
            staffEdges.optJSONObject(j)?.optJSONObject("node")?.optJSONObject("name")
              ?.optString("full", "")?.trim() ?: ""
          if (name.isNotEmpty() && name !in authors) authors.add(name)
        }
      }

      val startObj = media.optJSONObject("startDate")
      val year = startObj?.optInt("year", 0) ?: 0
      val month = startObj?.optInt("month", 0) ?: 0
      val dateStr = formatDate(year, month)

      val chapters = if (media.isNull("chapters")) "" else media.optInt("chapters", 0).takeIf { it > 0 }?.toString() ?: ""
      val status =
        when (media.optString("status", "")) {
          "RELEASING" -> "Ongoing"
          "FINISHED" -> "Completed"
          "HIATUS" -> "Hiatus"
          "CANCELLED" -> "Cancelled"
          else -> ""
        }

      val coverUrl =
        media.optJSONObject("coverImage")?.optString("extraLarge", "")?.takeIf { it.isNotBlank() }
          ?: media.optJSONObject("coverImage")?.optString("large", "")?.takeIf { it.isNotBlank() }

      val meta =
        SeriesMetadata(
          seriesName = seriesName,
          coverUrl = coverUrl,
          author = authors.take(3).joinToString(", "),
          status = status,
          totalChapters = chapters,
          releaseDate = dateStr,
          mainGenre = genres.firstOrNull() ?: "",
          genres = genres,
          synopsis = cleanHtmlText(media.optString("description", "")),
          sourceUrl = media.optString("siteUrl", ""),
          metadataSource = "AniList",
        )
      out.add(
        MetadataCandidate(
          canonicalTitle = primaryTitle,
          alternativeTitles = aliases.take(5),
          matchScore = score,
          metadata = meta,
        )
      )
    }
    return out.sortedByDescending { it.matchScore }.take(limit)
  }

  // ---------------- 3. Anime-Planet HTML Search ----------------

  private fun searchAnimePlanet(seriesName: String, query: String): SeriesMetadata? {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val searchUrl = "https://www.anime-planet.com/manga/all?name=$encoded"
    val searchHtml = fetchHtml(searchUrl) ?: return null
    if (isCloudflareBlock(searchHtml)) return null

    val detailUrl: String
    val detailHtml: String
    if ("og:type\" content=\"book" in searchHtml || "iconYear" in searchHtml) {
      detailUrl = searchUrl
      detailHtml = searchHtml
    } else {
      val cardHrefRegex =
        Regex("<li[^>]*class=\"[^\"]*card[^\"]*\"[^>]*>\\s*<a[^>]*href=\"(/manga/[^\"?#]+)\"", RegexOption.IGNORE_CASE)
      val fallbackHrefRegex =
        Regex("href=\"(/manga/[a-z0-9-]+)\"", RegexOption.IGNORE_CASE)
      val match =
        cardHrefRegex.find(searchHtml)?.groupValues?.getOrNull(1)
          ?: fallbackHrefRegex.findAll(searchHtml)
            .map { it.groupValues[1] }
            .firstOrNull { path ->
              !path.startsWith("/manga/all") &&
                !path.startsWith("/manga/top") &&
                !path.startsWith("/manga/tags") &&
                !path.startsWith("/manga/recommendations")
            }
          ?: return null
      detailUrl = "https://www.anime-planet.com$match"
      detailHtml = fetchHtml(detailUrl) ?: return null
      if (isCloudflareBlock(detailHtml)) return null
    }

    val coverUrl = extractMetaContent(detailHtml, "og:image")
    val synopsis = cleanHtmlText(extractMetaContent(detailHtml, "og:description"))

    val yearMatch =
      Regex("<span[^>]*class=\"[^\"]*iconYear[^\"]*\"[^>]*>\\s*([0-9]{4})", RegexOption.IGNORE_CASE)
        .find(detailHtml)?.groupValues?.getOrNull(1) ?: ""

    val chMatch =
      Regex("Ch:\\s*([0-9]+\\+?)", RegexOption.IGNORE_CASE)
        .find(detailHtml)?.groupValues?.getOrNull(1) ?: ""

    val tagsSection = extractTagsDivWithoutBacktracking(detailHtml)
    val genres =
      Regex("<a[^>]{0,200}>([^<]{1,60})</a>", RegexOption.IGNORE_CASE)
        .findAll(tagsSection)
        .map { cleanHtmlText(it.groupValues[1]) }
        .filter { it.isNotBlank() }
        .distinct()
        .take(15)
        .toList()

    val status =
      when {
        Regex("\\bCompleted\\b", RegexOption.IGNORE_CASE).containsMatchIn(detailHtml) -> "Completed"
        Regex("\\bOngoing\\b", RegexOption.IGNORE_CASE).containsMatchIn(detailHtml) -> "Ongoing"
        else -> ""
      }

    if (coverUrl.isNullOrBlank() && synopsis.isBlank() && genres.isEmpty() && yearMatch.isBlank()) {
      return null
    }

    return SeriesMetadata(
      seriesName = seriesName,
      coverUrl = coverUrl,
      status = status,
      totalChapters = chMatch,
      releaseDate = yearMatch,
      mainGenre = genres.firstOrNull() ?: "",
      genres = genres,
      synopsis = synopsis,
      sourceUrl = detailUrl,
      metadataSource = "Anime-Planet",
    )
  }

  // ---------------- 4. Jikan (MyAnimeList) API v4 ----------------

  private fun searchJikanCandidates(
    seriesName: String,
    query: String,
    limit: Int,
  ): List<MetadataCandidate> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val req =
      Request.Builder()
        .url("https://api.jikan.moe/v4/manga?q=$encoded&limit=8")
        .header("User-Agent", browserUa)
        .header("Accept", "application/json")
        .build()

    val root =
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          AppDiagnostics.record("WARNING", "Jikan HTTP ${resp.code}")
          return emptyList()
        }
        parseJsonObjectSafe(readBoundedText(resp), "MyAnimeList") ?: return emptyList()
      }

    val data = root.optJSONArray("data") ?: return emptyList()
    if (data.length() == 0) return emptyList()

    val out = mutableListOf<MetadataCandidate>()
    for (i in 0 until data.length()) {
      val item = data.optJSONObject(i) ?: continue
      val title = item.optString("title", "").trim()
      val titleEn = item.optString("title_english", "").trim()
      val titleJp = item.optString("title_japanese", "").trim()
      val allTitles = mutableListOf<String>()
      val titlesArr = item.optJSONArray("titles")
      if (titlesArr != null) {
        for (j in 0 until titlesArr.length()) {
          val t = titlesArr.optJSONObject(j)?.optString("title", "")?.trim() ?: ""
          if (t.isNotEmpty() && t !in allTitles) allTitles.add(t)
        }
      }
      val primaryTitle = titleEn.ifBlank { title.ifBlank { titleJp.ifBlank { query } } }
      val aliases = (listOf(title, titleEn, titleJp) + allTitles).filter { it.isNotBlank() && it != primaryTitle }.distinct()
      var score = scoreTitleAndAliases(query, primaryTitle, aliases)
      if (item.optString("type", "").equals("Manhwa", ignoreCase = true)) score += 0.12

      val genres = mutableListOf<String>()
      val gArr = item.optJSONArray("genres")
      if (gArr != null) {
        for (j in 0 until gArr.length()) {
          val g = gArr.optJSONObject(j)?.optString("name", "")?.trim() ?: ""
          if (g.isNotEmpty() && g !in genres) genres.add(g)
        }
      }
      val thArr = item.optJSONArray("themes")
      if (thArr != null) {
        for (j in 0 until thArr.length()) {
          val g = thArr.optJSONObject(j)?.optString("name", "")?.trim() ?: ""
          if (g.isNotEmpty() && g !in genres) genres.add(g)
        }
      }

      val authors = mutableListOf<String>()
      val aArr = item.optJSONArray("authors")
      if (aArr != null) {
        for (j in 0 until aArr.length()) {
          val a = aArr.optJSONObject(j)?.optString("name", "")?.trim() ?: ""
          if (a.isNotEmpty() && a !in authors) authors.add(a)
        }
      }

      val images = item.optJSONObject("images")
      val coverUrl =
        images?.optJSONObject("jpg")?.optString("large_image_url", "")?.takeIf { it.isNotBlank() }
          ?: images?.optJSONObject("jpg")?.optString("image_url", "")?.takeIf { it.isNotBlank() }

      val chapters = if (item.isNull("chapters")) "" else item.optInt("chapters", 0).takeIf { it > 0 }?.toString() ?: ""
      val published = item.optJSONObject("published")
      val fromObj = published?.optJSONObject("prop")?.optJSONObject("from")
      val year = fromObj?.optInt("year", 0) ?: 0
      val month = fromObj?.optInt("month", 0) ?: 0
      val dateStr =
        formatDate(year, month).ifBlank {
          published?.optString("string", "")?.substringBefore(" to ")?.trim() ?: ""
        }

      val statusRaw = item.optString("status", "")
      val pubStatus =
        when {
          "Finished" in statusRaw -> "Completed"
          "Publishing" in statusRaw -> "Ongoing"
          "Hiatus" in statusRaw -> "Hiatus"
          else -> statusRaw
        }

      val meta =
        SeriesMetadata(
          seriesName = seriesName,
          coverUrl = coverUrl,
          author = authors.take(3).joinToString(", "),
          status = pubStatus,
          totalChapters = chapters,
          releaseDate = dateStr,
          mainGenre = genres.firstOrNull() ?: "",
          genres = genres,
          synopsis = cleanHtmlText(item.optString("synopsis", "")),
          sourceUrl = item.optString("url", ""),
          metadataSource = "MyAnimeList",
        )
      out.add(
        MetadataCandidate(
          canonicalTitle = primaryTitle,
          alternativeTitles = aliases.take(5),
          matchScore = score,
          metadata = meta,
        )
      )
    }
    return out.sortedByDescending { it.matchScore }.take(limit)
  }

  // ---------------- 5. MangaDex Public API ----------------

  private fun searchMangaDexCandidates(
    seriesName: String,
    query: String,
    limit: Int,
  ): List<MetadataCandidate> {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val url =
      "https://api.mangadex.org/manga?title=$encoded&limit=8&includes[]=cover_art&includes[]=author"
    val req =
      Request.Builder()
        .url(url)
        .header("User-Agent", browserUa)
        .header("Accept", "application/json")
        .build()

    val root =
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          AppDiagnostics.record("WARNING", "MangaDex HTTP ${resp.code}")
          return emptyList()
        }
        parseJsonObjectSafe(readBoundedText(resp), "MangaDex") ?: return emptyList()
      }

    val data = root.optJSONArray("data") ?: return emptyList()
    if (data.length() == 0) return emptyList()

    val out = mutableListOf<MetadataCandidate>()
    for (i in 0 until data.length()) {
      val manga = data.optJSONObject(i) ?: continue
      val mangaId = manga.optString("id", "")
      val attrs = manga.optJSONObject("attributes") ?: continue
      val titleObj = attrs.optJSONObject("title")
      val primaryTitle =
        titleObj?.optString("en", "")?.ifBlank {
          titleObj.keys().asSequence().firstOrNull()?.let { titleObj.optString(it, "") } ?: ""
        }?.trim() ?: query

      val altTitles = mutableListOf<String>()
      val altArr = attrs.optJSONArray("altTitles")
      if (altArr != null) {
        for (j in 0 until altArr.length()) {
          val obj = altArr.optJSONObject(j) ?: continue
          obj.keys().asSequence().forEach { lang ->
            val v = obj.optString(lang, "").trim()
            if (v.isNotEmpty() && !v.equals(primaryTitle, ignoreCase = true) && v !in altTitles) {
              altTitles.add(v)
            }
          }
        }
      }

      var score = scoreTitleAndAliases(query, primaryTitle, altTitles)
      if (attrs.optString("originalLanguage") == "ko") score += 0.1

      val genres = mutableListOf<String>()
      val tags = attrs.optJSONArray("tags")
      if (tags != null) {
        for (j in 0 until tags.length()) {
          val tObj = tags.optJSONObject(j)?.optJSONObject("attributes") ?: continue
          val group = tObj.optString("group", "")
          val name = tObj.optJSONObject("name")?.optString("en", "")?.trim() ?: ""
          if (name.isNotEmpty() && (group == "genre" || group == "theme") && name !in genres) {
            genres.add(name)
          }
        }
      }

      var coverFileName = ""
      val authors = mutableListOf<String>()
      val rels = manga.optJSONArray("relationships")
      if (rels != null) {
        for (j in 0 until rels.length()) {
          val rel = rels.optJSONObject(j) ?: continue
          when (rel.optString("type")) {
            "cover_art" -> {
              coverFileName = rel.optJSONObject("attributes")?.optString("fileName", "") ?: ""
            }
            "author" -> {
              val aName = rel.optJSONObject("attributes")?.optString("name", "")?.trim() ?: ""
              if (aName.isNotEmpty() && aName !in authors) authors.add(aName)
            }
          }
        }
      }

      val coverUrl =
        if (mangaId.isNotBlank() && coverFileName.isNotBlank()) {
          "https://uploads.mangadex.org/covers/$mangaId/$coverFileName.512.jpg"
        } else null

      val descObj = attrs.optJSONObject("description")
      val synopsis = cleanHtmlText(descObj?.optString("en", "") ?: "")
      val year = if (attrs.isNull("year")) "" else attrs.optInt("year", 0).takeIf { it > 0 }?.toString() ?: ""
      val lastChapter = attrs.optString("lastChapter", "").takeIf { it.isNotBlank() && it != "null" } ?: ""
      val status =
        when (attrs.optString("status", "").lowercase(Locale.US)) {
          "ongoing" -> "Ongoing"
          "completed" -> "Completed"
          "hiatus" -> "Hiatus"
          "cancelled" -> "Cancelled"
          else -> ""
        }

      val meta =
        SeriesMetadata(
          seriesName = seriesName,
          coverUrl = coverUrl,
          author = authors.take(3).joinToString(", "),
          status = status,
          totalChapters = lastChapter,
          releaseDate = year,
          mainGenre = genres.firstOrNull() ?: "",
          genres = genres,
          synopsis = synopsis,
          sourceUrl = if (mangaId.isNotBlank()) "https://mangadex.org/title/$mangaId" else "",
          metadataSource = "MangaDex",
        )
      out.add(
        MetadataCandidate(
          canonicalTitle = primaryTitle,
          alternativeTitles = altTitles.take(6),
          matchScore = score,
          metadata = meta,
        )
      )
    }
    return out.sortedByDescending { it.matchScore }.take(limit)
  }

  // ---------------- Helpers ----------------

  private fun scoreCandidateAliases(query: String, candidate: MetadataCandidate): Double =
    scoreTitleAndAliases(query, candidate.canonicalTitle, candidate.alternativeTitles)

  private fun candidateTitleLatinScore(title: String): Int {
    val latinChars = title.count { it in 'a'..'z' || it in 'A'..'Z' }
    return if (latinChars >= 2) latinChars else -title.length
  }

  private fun readBoundedText(resp: Response, maxBytes: Int = MAX_TEXT_BYTES): String? {
    val bytes = readBoundedBytes(resp, maxBytes) ?: return null
    return String(bytes, Charsets.UTF_8)
  }

  private fun readBoundedBytes(resp: Response, maxBytes: Int): ByteArray? {
    val body = resp.body ?: return null
    val len = body.contentLength()
    if (len > maxBytes) {
      AppDiagnostics.record("WARNING", "Response exceeded max size ($len B > $maxBytes B)")
      return null
    }
    val stream = body.byteStream()
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
      val read = stream.read(buf)
      if (read == -1) break
      total += read
      if (total > maxBytes) {
        AppDiagnostics.record("WARNING", "Streamed response exceeded max size ($maxBytes B)")
        return null
      }
      out.write(buf, 0, read)
    }
    return out.toByteArray()
  }

  private fun parseJsonObjectSafe(raw: String?, provider: String): JSONObject? {
    val trimmed = raw?.trimStart() ?: return null
    if (!trimmed.startsWith("{")) {
      AppDiagnostics.record("WARNING", "$provider returned non-JSON body: ${trimmed.take(80)}")
      return null
    }
    return try {
      JSONObject(trimmed)
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "$provider JSON parse error", t)
      null
    }
  }

  private fun executeWithSafeRedirects(
    initialUrl: String,
    initialReferer: String,
    originCookies: String?,
    acceptHeader: String,
  ): Response? {
    var currentUrl = initialUrl
    var currentReferer = initialReferer
    for (hop in 0 until 5) {
      if (!MangaUtils.isSafeHttpUrl(currentUrl)) return null
      val host = MangaUtils.extractHost(currentUrl)
      val resolved = java.net.InetAddress.getAllByName(host)
      if (resolved.any { MangaUtils.isDisallowedInetAddress(it) }) {
        AppDiagnostics.record("WARNING", "Blocked non-public address for $host")
        return null
      }
      val reqBuilder =
        Request.Builder()
          .url(currentUrl)
          .header("User-Agent", browserUa)
          .header("Referer", currentReferer)
          .header("Accept", acceptHeader)
      if (!originCookies.isNullOrBlank() &&
        MangaUtils.shouldForwardCookiesOnRedirect(initialUrl, currentUrl)
      ) {
        reqBuilder.header("Cookie", originCookies)
      }
      val resp = client.newCall(reqBuilder.build()).execute()
      if (resp.code in 300..399) {
        val loc = resp.header("Location")
        resp.close()
        if (loc.isNullOrBlank()) return null
        currentReferer = currentUrl
        currentUrl = MangaUtils.resolveUrl(currentUrl, loc)
        continue
      }
      return resp
    }
    return null
  }

  private fun fetchHtml(url: String): String? {
    if (!MangaUtils.isSafeHttpUrl(url)) return null
    return try {
      executeWithSafeRedirects(
        initialUrl = url,
        initialReferer = url,
        originCookies = null,
        acceptHeader = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
      )?.use { resp ->
        if (!resp.isSuccessful) {
          AppDiagnostics.record("WARNING", "HTML fetch HTTP ${resp.code} for $url")
          return null
        }
        readBoundedText(resp, MAX_HTML_BYTES)
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "HTML fetch failed for $url", t)
      null
    }
  }

  companion object {
    private const val MAX_TEXT_BYTES = 512 * 1024
    private const val MAX_HTML_BYTES = 1024 * 1024
    private const val MAX_COVER_BYTES = 8 * 1024 * 1024

    fun isCloudflareBlock(html: String): Boolean =
      "Just a moment" in html ||
        "Attention Required" in html ||
        "cf-browser-verification" in html

    fun scoreTitleAndAliases(
      query: String,
      canonicalTitle: String,
      aliases: Collection<String>,
    ): Double {
      var best = scoreTitleMatch(query, canonicalTitle)
      for (alias in aliases) {
        val s = scoreTitleMatch(query, alias)
        if (s > best) best = s
      }
      return best
    }

    fun parseMangaGoSearchResults(html: String, baseUrl: String): List<MangaGoSearchHit> {
      val hits = mutableListOf<MangaGoSearchHit>()
      val seenUrls = HashSet<String>()

      // Extract search list container if present, otherwise search full HTML safely
      val listSection =
        sliceBetweenMarkers(html, "id=\"search_list\"", "id=\"page\"")
          ?: sliceBetweenMarkers(html, "class=\"updateslist", "<div class=\"page")
          ?: html

      // Match individual <li> cards or fallback to series anchor links
      val liRegex = Regex("<li\\b[^>]{0,160}>([\\s\\S]{10,4500}?)</li>", RegexOption.IGNORE_CASE)
      val seriesAnchorRegex =
        Regex("<a\\b[^>]{0,240}href=[\"'](https?://[^\"']*?/read-manga/[^/\"?#]+/?|/read-manga/[^/\"?#]+/?)[\"'][^>]*>", RegexOption.IGNORE_CASE)

      for (liMatch in liRegex.findAll(listSection)) {
        val block = liMatch.groupValues[1]
        val hrefMatch = seriesAnchorRegex.find(block) ?: continue
        val rawHref = hrefMatch.groupValues[1]
        val detailUrl = MangaUtils.resolveUrl(baseUrl, rawHref)
        if (!seenUrls.add(detailUrl)) continue

        val titleAttr =
          Regex("title=[\"']([^\"']{1,200})[\"']", RegexOption.IGNORE_CASE)
            .find(hrefMatch.value)?.groupValues?.getOrNull(1)
        val anchorInner =
          Regex("<a\\b[^>]*href=[\"']${Regex.escape(rawHref)}[\"'][^>]*>([\\s\\S]{1,400}?)</a>", RegexOption.IGNORE_CASE)
            .findAll(block)
            .map { cleanHtmlText(it.groupValues[1]) }
            .firstOrNull { it.isNotBlank() }
        val headingTitle =
          Regex("<h[1-4][^>]*>([\\s\\S]{1,300}?)</h[1-4]>", RegexOption.IGNORE_CASE)
            .find(block)?.groupValues?.getOrNull(1)?.let { cleanHtmlText(it) }

        val title = cleanHtmlText(titleAttr ?: headingTitle ?: anchorInner ?: "").trim()
        if (title.isBlank() || title.equals("Read Now", ignoreCase = true)) continue

        val imgRaw =
          Regex("<img\\b[^>]{0,300}(?:data-src|src)=[\"']([^\"']{5,500})[\"']", RegexOption.IGNORE_CASE)
            .find(block)?.groupValues?.getOrNull(1)
        val coverUrl = imgRaw?.let { MangaUtils.resolveUrl(baseUrl, it) }

        val chStr =
          Regex("(?:Ch\\.?|Chapter|Ep\\.?|Episode)\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
            .find(cleanHtmlText(block))?.groupValues?.getOrNull(1) ?: ""

        val genres =
          Regex("<a\\b[^>]{0,160}href=[\"'][^\"']*/genre/[^\"']*[\"'][^>]*>([^<]{1,50})</a>", RegexOption.IGNORE_CASE)
            .findAll(block)
            .map { cleanHtmlText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()

        val altRaw =
          Regex("Alternative(?:\\s+Name)?s?\\s*:?\\s*([^<\\n]{2,300})", RegexOption.IGNORE_CASE)
            .find(cleanHtmlText(block))?.groupValues?.getOrNull(1)
        val alts = parseAlternativeNamesList(altRaw)

        hits.add(
          MangaGoSearchHit(
            title = title,
            detailUrl = detailUrl,
            coverUrl = coverUrl,
            latestChapter = chStr,
            genres = genres,
            alternativeTitles = alts,
          )
        )
        if (hits.size >= 15) break
      }

      if (hits.isEmpty()) {
        val anchorWithText =
          Regex(
            "<a\\b[^>]{0,200}href=[\"'](/read-manga/[^/\"?#]+/?|https?://[^\"']*?/read-manga/[^/\"?#]+/?)[\"']([^>]*)>([\\s\\S]{1,220}?)</a>",
            RegexOption.IGNORE_CASE,
          )
        for (m in anchorWithText.findAll(listSection)) {
          val detailUrl = MangaUtils.resolveUrl(baseUrl, m.groupValues[1])
          val attrs = m.groupValues[2]
          val titleAttr =
            Regex("title=[\"']([^\"']{1,200})[\"']", RegexOption.IGNORE_CASE)
              .find(attrs)?.groupValues?.getOrNull(1)
          val title = cleanHtmlText(titleAttr ?: m.groupValues[3])
          if (title.isBlank() || title.startsWith("http", ignoreCase = true) || !seenUrls.add(detailUrl)) continue
          hits.add(MangaGoSearchHit(title = title, detailUrl = detailUrl))
          if (hits.size >= 12) break
        }
      }
      return hits
    }

    fun parseMangaGoDetailHtml(
      html: String,
      detailUrl: String,
      localSeriesName: String,
    ): MetadataCandidate? {
      val titleFromH1 =
        Regex("<h1[^>]*>([\\s\\S]{1,300}?)</h1>", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)?.let { cleanHtmlText(it) }
      val ogTitle =
        cleanHtmlText(extractMetaContent(html, "og:title"))
          .replace(Regex("\\s*(?:Manga|Manhwa)\\s*-\\s*Mangago.*$", RegexOption.IGNORE_CASE), "")
          .replace(Regex("\\s*-\\s*Mangago.*$", RegexOption.IGNORE_CASE), "")
          .trim()
      val canonicalTitle = (titleFromH1?.takeIf { it.isNotBlank() } ?: ogTitle).trim()
      if (canonicalTitle.isBlank()) return null

      val infoSection =
        sliceBetweenMarkers(html, "class=\"manga_info", "class=\"manga_summary")
          ?: sliceBetweenMarkers(html, "id=\"information", "id=\"chapter_table")
          ?: html.take(minOf(html.length, 40_000))

      var altRaw = ""
      var author = ""
      var status = ""
      var releaseDate = ""

      val rowRegex = Regex("<tr\\b[^>]*>([\\s\\S]{5,1500}?)</tr>", RegexOption.IGNORE_CASE)
      for (rowMatch in rowRegex.findAll(infoSection)) {
        val rowText = cleanHtmlText(rowMatch.groupValues[1])
        val lower = rowText.lowercase(Locale.US)
        when {
          altRaw.isBlank() && ("alternative" in lower || "synonym" in lower || "other name" in lower) -> {
            altRaw = rowText.replace(Regex("^(?:Alternative(?:\\s+Name)?s?|Synonyms?|Other\\s+Names?)\\s*:?\\s*", RegexOption.IGNORE_CASE), "")
          }
          author.isBlank() && ("author" in lower || "artist" in lower) -> {
            author = rowText.replace(Regex("^(?:Author|Artist)\\(?s?\\)?\\s*:?\\s*", RegexOption.IGNORE_CASE), "").trim()
          }
          status.isBlank() && "status" in lower -> {
            status =
              when {
                "completed" in lower -> "Completed"
                "ongoing" in lower -> "Ongoing"
                "hiatus" in lower -> "Hiatus"
                else -> ""
              }
          }
          releaseDate.isBlank() && ("release" in lower || "year" in lower || "published" in lower) -> {
            releaseDate = Regex("((?:19|20)\\d{2})").find(rowText)?.groupValues?.getOrNull(1) ?: ""
          }
        }
      }

      if (author.isBlank()) {
        author =
          Regex("<a\\b[^>]{0,160}href=[\"'][^\"']*/author/[^\"']*[\"'][^>]*>([^<]{1,80})</a>", RegexOption.IGNORE_CASE)
            .findAll(infoSection)
            .map { cleanHtmlText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
            .joinToString(", ")
      }

      val genres =
        Regex("<a\\b[^>]{0,180}href=[\"'][^\"']*/genre/[^\"']*[\"'][^>]*>([^<]{1,60})</a>", RegexOption.IGNORE_CASE)
          .findAll(infoSection)
          .map { cleanHtmlText(it.groupValues[1]) }
          .filter { it.isNotBlank() }
          .distinct()
          .take(12)
          .toList()

      val coverRaw =
        Regex("<div[^>]*class=\"[^\"]*(?:left|cover|manga_pic)[^\"]*\"[^>]*>[\\s\\S]{0,400}?<img[^>]{0,240}(?:src|data-src)=[\"']([^\"']{5,500})[\"']", RegexOption.IGNORE_CASE)
          .find(infoSection)?.groupValues?.getOrNull(1)
          ?: extractMetaContent(html, "og:image")
      val coverUrl = coverRaw?.takeIf { it.isNotBlank() }?.let { MangaUtils.resolveUrl(detailUrl, it) }

      val chapterTableSection =
        sliceBetweenMarkers(html, "id=\"chapter_table", "</table>")
          ?: html
      val chapterRows =
        Regex("<tr\\b[^>]*>[\\s\\S]{0,1200}?<a\\b[^>]*href=[\"'][^\"']*/read-manga/[^\"']+[\"'][^>]*>([\\s\\S]{1,200}?)</a>([\\s\\S]{0,600}?)</tr>", RegexOption.IGNORE_CASE)
          .findAll(chapterTableSection)
          .toList()

      val parsedChapterNums =
        chapterRows.mapNotNull { m ->
          val chLabel = cleanHtmlText(m.groupValues[1])
          Regex("(?:Ch\\.?|Chapter|Ep\\.?|Episode)\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
            .find(chLabel)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        }
      val totalChapters =
        when {
          parsedChapterNums.isNotEmpty() -> {
            val maxNum = parsedChapterNums.max()
            if (maxNum % 1.0 == 0.0) maxNum.toInt().toString() else maxNum.toString()
          }
          chapterRows.isNotEmpty() -> chapterRows.size.toString()
          else -> ""
        }

      if (releaseDate.isBlank() && chapterRows.isNotEmpty()) {
        // MangaGo lists newest chapter first, oldest chapter last -> grab the oldest upload year
        val lastRowText = cleanHtmlText(chapterRows.last().groupValues[2])
        releaseDate = Regex("((?:19|20)\\d{2})").find(lastRowText)?.groupValues?.getOrNull(1) ?: ""
      }

      val summarySection =
        (sliceBetweenMarkers(html, "class=\"manga_summary", "</div>")
          ?: sliceBetweenMarkers(html, "id=\"summary", "</div>"))
          ?.substringAfter('>', missingDelimiterValue = "")
      val rawSummary =
        cleanHtmlText(summarySection)
          .ifBlank { cleanHtmlText(extractMetaContent(html, "og:description")) }
          .replace(Regex("^Summary\\s*:?\\s*", RegexOption.IGNORE_CASE), "")
          .trim()

      val altNames = parseAlternativeNamesList(altRaw)
        .filter { !it.equals(canonicalTitle, ignoreCase = true) }

      val meta =
        SeriesMetadata(
          seriesName = localSeriesName,
          coverUrl = coverUrl,
          author = author,
          status = status,
          totalChapters = totalChapters,
          releaseDate = releaseDate,
          mainGenre = genres.firstOrNull() ?: "",
          genres = genres,
          synopsis = rawSummary,
          sourceUrl = detailUrl,
          metadataSource = "MangaGo",
        )
      return MetadataCandidate(
        canonicalTitle = canonicalTitle,
        alternativeTitles = altNames,
        matchScore = 0.0,
        metadata = meta,
      )
    }

    fun parseAlternativeNamesList(raw: String?): List<String> {
      if (raw.isNullOrBlank()) return emptyList()
      return raw
        .split(';', '/', '|', '\n')
        .flatMap { part ->
          // Also split commas when clearly separating multiple titles (avoid breaking "One Shot, Three Birds")
          if (part.count { it == ',' } >= 2) part.split(',') else listOf(part)
        }
        .map { it.trim().trim('"', '\'', ' ') }
        .filter { it.length >= 2 && !it.equals("None", ignoreCase = true) && !it.equals("N/A", ignoreCase = true) }
        .distinct()
    }

    private fun sliceBetweenMarkers(html: String, startMarker: String, endMarker: String): String? {
      val sIdx = html.indexOf(startMarker, ignoreCase = true)
      if (sIdx < 0) return null
      val eIdx = html.indexOf(endMarker, startIndex = sIdx + startMarker.length, ignoreCase = true)
      val boundedEnd =
        if (eIdx > sIdx) minOf(eIdx + endMarker.length, sIdx + 180_000)
        else minOf(html.length, sIdx + 120_000)
      return html.substring(sIdx, boundedEnd)
    }

    private fun extractTagsDivWithoutBacktracking(html: String): String {
      val markerIdx =
        html.indexOf("class=\"tags", ignoreCase = true)
          .takeIf { it >= 0 }
          ?: html.indexOf("class='tags", ignoreCase = true)
      if (markerIdx < 0) return ""
      val openEnd = html.indexOf('>', startIndex = markerIdx)
      if (openEnd < 0) return ""
      val closeIdx = html.indexOf("</div>", startIndex = openEnd + 1, ignoreCase = true)
      val endIdx = if (closeIdx > openEnd) minOf(closeIdx, openEnd + 12_000) else minOf(html.length, openEnd + 8_000)
      return html.substring(openEnd + 1, endIdx)
    }

    private fun extractMetaContent(html: String, propertyName: String): String? {
      val headEnd =
        html.indexOf("</head>", ignoreCase = true).let {
          if (it > 0) minOf(it + 7, html.length) else minOf(html.length, 48_000)
        }
      val slice = html.substring(0, headEnd)
      val p1 =
        Regex(
          "<meta[^>]{0,240}(?:property|name)=[\"']${Regex.escape(propertyName)}[\"'][^>]{0,240}content=[\"']([^\"']{1,2000})[\"']",
          RegexOption.IGNORE_CASE,
        ).find(slice)?.groupValues?.getOrNull(1)
      if (!p1.isNullOrBlank()) return p1.trim()
      val p2 =
        Regex(
          "<meta[^>]{0,240}content=[\"']([^\"']{1,2000})[\"'][^>]{0,240}(?:property|name)=[\"']${Regex.escape(propertyName)}[\"']",
          RegexOption.IGNORE_CASE,
        ).find(slice)?.groupValues?.getOrNull(1)
      return p2?.trim()
    }

    fun cleanSearchQuery(raw: String): String {
      return raw
        .replace(Regex("\\[[^\\]]*\\]"), " ")
        .replace(Regex("\\((official|uncensored|colored|webtoon|manhwa|manga)\\)", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("[-:_]\\s*ch\\.?\\s*\\d+.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    }

    fun scoreTitleMatch(query: String, candidate: String): Double {
      val q = query.lowercase(Locale.US).replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
      val c = candidate.lowercase(Locale.US).replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
      if (q.isEmpty() || c.isEmpty()) return 0.0
      if (q == c) return 1.0
      if (c.contains(q) || q.contains(c)) return 0.85
      val qTokens = q.split(' ').filter { it.isNotEmpty() }.toSet()
      val cTokens = c.split(' ').filter { it.isNotEmpty() }.toSet()
      if (qTokens.isEmpty() || cTokens.isEmpty()) return 0.0
      val overlap = qTokens.intersect(cTokens).size.toDouble()
      return (overlap / maxOf(qTokens.size, cTokens.size)) * 0.8
    }

    fun formatDate(year: Int, month: Int): String {
      if (year <= 0) return ""
      if (month !in 1..12) return year.toString()
      val months = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
      return "${months[month - 1]} $year"
    }

    fun cleanHtmlText(raw: String?): String {
      if (raw.isNullOrBlank()) return ""
      return raw
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
    }
  }
}
