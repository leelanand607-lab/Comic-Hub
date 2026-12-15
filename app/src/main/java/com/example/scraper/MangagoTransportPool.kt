package com.example.scraper

import com.example.model.MangaConstants
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/**
 * Dedicated HTTP/2 transport pool for Mangago HTML manifests and `mangapicgallery.com` CDN panels.
 *
 * Key properties:
 * - Shared [ConnectionPool] (32 idle sockets, 120s keep-alive) and [Dispatcher] (24 global, 10/host)
 *   for sustained multi-MB/s HTTP/2 multiplexing across parallel chapters.
 * - Eliminates Android 10+ Conscrypt `IOException: Android internal error` (`Invalid input to
 *   toASCII`) and `SSLV3_ALERT_HANDSHAKE_FAILURE` on underscore CDN hosts (e.g.
 *   `iweb_7.mangapicgallery.com`, `iweb_12.mangapicgallery.com`) by routing requests through an
 *   RFC-valid synthetic SNI alias backed by a custom [Dns] resolver that maps back to the real
 *   underscore host's cached public IPs while preserving the exact `Host` header and strict TLS
 *   certificate verification against `*.mangapicgallery.com`.
 * - Integrates per-host AIMD concurrency control (`4..10/host`).
 */
class MangagoTransportPool(
  val aimd: HostAimdController =
    HostAimdController(
      minLimit = MangaConstants.HOST_AIMD_MIN,
      initialLimit = MangaConstants.HOST_AIMD_INITIAL,
      maxLimit = MangaConstants.HOST_AIMD_MAX,
      increaseAfterSuccesses = 8,
    ),
  private val dnsLookup: (String) -> List<InetAddress> = { host ->
    InetAddress.getAllByName(host).toList()
  },
) {

  data class AliasRoute(
    val originalHost: String,
    val transportUrl: String,
    val sniHost: String,
    val isAliased: Boolean,
  )

  private data class CachedDnsEntry(
    val addresses: List<InetAddress>,
    val expiresAtMs: Long,
  )

  private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()
  private val aliasToOriginalHost = ConcurrentHashMap<String, String>()
  private val preferParentSniHosts = ConcurrentHashMap.newKeySet<String>()
  private val parentSniClientCache = ConcurrentHashMap<String, OkHttpClient>()
  private val parentSniImageClientCache = ConcurrentHashMap<String, OkHttpClient>()

  private val defaultHostnameVerifier: HostnameVerifier =
    HttpsURLConnection.getDefaultHostnameVerifier()

  private val sharedPool = ConnectionPool(48, 120, TimeUnit.SECONDS)
  private val imagePool = ConnectionPool(48, 120, TimeUnit.SECONDS)

  private val sharedDispatcher =
    Dispatcher().apply {
      maxRequests = MangaConstants.MAX_WORKERS
      maxRequestsPerHost = MangaConstants.HOST_AIMD_MAX
    }

  private val imageDispatcher =
    Dispatcher().apply {
      maxRequests = MangaConstants.MAX_WORKERS
      maxRequestsPerHost = MangaConstants.HOST_AIMD_MAX
    }

  private val routingDns =
    object : Dns {
      override fun lookup(hostname: String): List<InetAddress> {
        val lower = hostname.lowercase(Locale.US)
        val realHost = aliasToOriginalHost[lower] ?: lower
        return resolvePublicAddresses(realHost)
          ?: throw IOException("No public IP addresses resolved for $realHost")
      }
    }

  private val aliasAwareHostnameVerifier =
    HostnameVerifier { hostname, session ->
      val lower = hostname.lowercase(Locale.US)
      if (defaultHostnameVerifier.verify(lower, session)) return@HostnameVerifier true
      val originalHost = aliasToOriginalHost[lower]
      if (originalHost != null && isSameParentDomain(originalHost, lower)) {
        val parent = parentDomainOf(originalHost)
        if (parent != null && defaultHostnameVerifier.verify(parent, session)) {
          return@HostnameVerifier true
        }
      }
      false
    }

  /**
   * HTTP/2 + HTTP/1.1 client for Mangago HTML manifests and `chapter.js`.
   */
  val client: OkHttpClient =
    OkHttpClient.Builder()
      .connectionPool(sharedPool)
      .dispatcher(sharedDispatcher)
      .dns(routingDns)
      .hostnameVerifier(aliasAwareHostnameVerifier)
      .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
      .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
      .connectTimeout(8, TimeUnit.SECONDS)
      .readTimeout(18, TimeUnit.SECONDS)
      .callTimeout(28, TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .followRedirects(false)
      .followSslRedirects(false)
      .build()

  /**
   * Dedicated CDN image client using persistent parallel HTTP/1.1 Keep-Alive sockets.
   *
   * On real mobile networks (Wi-Fi / 4G / 5G with 80–250ms RTT), HTTP/2 multiplexes all image
   * streams onto a single TCP socket where TCP congestion control throttles throughput below
   * 1 MB/s. Opening up to 12–16 warm Keep-Alive HTTP/1.1 sockets per CDN host saturates full
   * mobile downlink bandwidth cleanly.
   */
  val imageClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectionPool(imagePool)
      .dispatcher(imageDispatcher)
      .dns(routingDns)
      .hostnameVerifier(aliasAwareHostnameVerifier)
      .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
      .protocols(listOf(Protocol.HTTP_1_1))
      .connectTimeout(8, TimeUnit.SECONDS)
      .readTimeout(18, TimeUnit.SECONDS)
      .callTimeout(28, TimeUnit.SECONDS)
      .retryOnConnectionFailure(true)
      .followRedirects(false)
      .followSslRedirects(false)
      .build()

  /**
   * Computes the RFC-safe transport route for [url].
   *
   * - RFC-valid hosts (`www.mangago.me`, `iweb9.mangapicgallery.com`) pass through untouched.
   * - Underscore hosts (`iweb_7.mangapicgallery.com`) are rewritten to an RFC-safe alias under the
   *   same parent domain (`iweb-7.mangapicgallery.com`, or parent `mangapicgallery.com` when
   *   [useParentSni] is true) so Android 10+ Conscrypt accepts SNI and OkHttp keeps full
   *   connection pooling.
   */
  fun resolveRoute(url: String, useParentSni: Boolean = false): AliasRoute {
    val parsedHost = extractHost(url)
    if (parsedHost.isNullOrBlank() || '_' !in parsedHost) {
      return AliasRoute(
        originalHost = parsedHost.orEmpty(),
        transportUrl = url,
        sniHost = parsedHost.orEmpty(),
        isAliased = false,
      )
    }

    val lowerHost = parsedHost.lowercase(Locale.US)
    val sniHost =
      if (useParentSni) {
        parentDomainOf(lowerHost) ?: toRfcSafeAliasHost(lowerHost)
      } else {
        toRfcSafeAliasHost(lowerHost)
      }

    val rewritten = replaceUrlHost(url, parsedHost, sniHost)
    if (!useParentSni) {
      aliasToOriginalHost[sniHost] = lowerHost
    }
    return AliasRoute(
      originalHost = lowerHost,
      transportUrl = rewritten,
      sniHost = sniHost,
      isAliased = true,
    )
  }

  /**
   * Executes [executeGet] and safely follows up to [maxRedirects] HTTP 301/302/303/307/308
   * redirects, preserving cookies only across same-site redirects and returning the final
   * `(resolvedUrl, Response)`.
   */
  fun executeGetFollowingRedirects(
    url: String,
    referer: String,
    userAgent: String,
    cookies: String = "",
    accept: String = ACCEPT_IMAGE,
    desktopClientHints: Boolean = false,
    useParallelImagePool: Boolean = false,
    maxRedirects: Int = 5,
  ): Pair<String, Response> {
    var currentUrl = url
    var activeCookies = cookies
    repeat(maxRedirects + 1) { hop ->
      val response =
        executeGet(
          url = currentUrl,
          referer = referer,
          userAgent = userAgent,
          cookies = activeCookies,
          accept = accept,
          desktopClientHints = desktopClientHints,
          useParallelImagePool = useParallelImagePool,
        )
      val code = response.code
      if (code in listOf(301, 302, 303, 307, 308) && hop < maxRedirects) {
        val location = response.header("Location")?.trim().orEmpty()
        val nextUrl =
          if (location.isNotEmpty()) MangaUtils.resolveUrl(currentUrl, location) else ""
        if (nextUrl.isNotEmpty() && MangaUtils.isSafeHttpUrl(nextUrl) && nextUrl != currentUrl) {
          if (!MangaUtils.shouldForwardCookiesOnRedirect(currentUrl, nextUrl)) {
            activeCookies = ""
          }
          response.close()
          currentUrl = nextUrl
          return@repeat
        }
      }
      return currentUrl to response
    }
    throw IOException("Too many redirects for $url")
  }

  /**
   * Executes an HTTP GET for [url], automatically applying RFC-safe host aliasing + custom DNS +
   * exact `Host` header for underscore CDN subdomains and falling back to parent-domain SNI on
   * TLS ClientHello / HTTP 421 mismatch.
   */
  fun executeGet(
    url: String,
    referer: String,
    userAgent: String,
    cookies: String = "",
    accept: String = ACCEPT_IMAGE,
    desktopClientHints: Boolean = false,
    useParallelImagePool: Boolean = false,
  ): Response {
    val baseClient = if (useParallelImagePool) imageClient else client
    val originalHost = extractHost(url)?.lowercase(Locale.US).orEmpty()
    val isUnderscoreHost = '_' in originalHost

    if (!isUnderscoreHost) {
      val req =
        buildRequest(
          transportUrl = url,
          hostHeader = null,
          referer = referer,
          userAgent = userAgent,
          cookies = cookies,
          accept = accept,
          desktopClientHints = desktopClientHints,
        )
      return baseClient.newCall(req).execute()
    }

    val startWithParent = originalHost in preferParentSniHosts
    val primaryRoute = resolveRoute(url, useParentSni = startWithParent)
    val primaryClient =
      if (startWithParent) {
        parentSniClientFor(originalHost, primaryRoute.sniHost, useParallelImagePool)
      } else {
        baseClient
      }
    val primaryReq =
      buildRequest(
        transportUrl = primaryRoute.transportUrl,
        hostHeader = primaryRoute.originalHost,
        referer = referer,
        userAgent = userAgent,
        cookies = cookies,
        accept = accept,
        desktopClientHints = desktopClientHints,
      )

    try {
      val response = primaryClient.newCall(primaryReq).execute()
      if (!startWithParent && (response.code == 421 || response.code == 400)) {
        response.close()
        preferParentSniHosts.add(originalHost)
        val fallbackRoute = resolveRoute(url, useParentSni = true)
        val fallbackReq =
          buildRequest(
            transportUrl = fallbackRoute.transportUrl,
            hostHeader = fallbackRoute.originalHost,
            referer = referer,
            userAgent = userAgent,
            cookies = cookies,
            accept = accept,
            desktopClientHints = desktopClientHints,
          )
        return parentSniClientFor(originalHost, fallbackRoute.sniHost, useParallelImagePool)
          .newCall(fallbackReq)
          .execute()
      }
      return response
    } catch (ssl: SSLException) {
      if (startWithParent) throw ssl
      preferParentSniHosts.add(originalHost)
      val fallbackRoute = resolveRoute(url, useParentSni = true)
      val fallbackReq =
        buildRequest(
          transportUrl = fallbackRoute.transportUrl,
          hostHeader = fallbackRoute.originalHost,
          referer = referer,
          userAgent = userAgent,
          cookies = cookies,
          accept = accept,
          desktopClientHints = desktopClientHints,
        )
      return parentSniClientFor(originalHost, fallbackRoute.sniHost, useParallelImagePool)
        .newCall(fallbackReq)
        .execute()
    } catch (io: IOException) {
      val msg = io.message.orEmpty()
      if (startWithParent || ("internal error" !in msg.lowercase(Locale.US) && "handshake" !in msg.lowercase(Locale.US))) {
        throw io
      }
      preferParentSniHosts.add(originalHost)
      val fallbackRoute = resolveRoute(url, useParentSni = true)
      val fallbackReq =
        buildRequest(
          transportUrl = fallbackRoute.transportUrl,
          hostHeader = fallbackRoute.originalHost,
          referer = referer,
          userAgent = userAgent,
          cookies = cookies,
          accept = accept,
          desktopClientHints = desktopClientHints,
        )
      return parentSniClientFor(originalHost, fallbackRoute.sniHost, useParallelImagePool)
        .newCall(fallbackReq)
        .execute()
    }
  }

  private fun parentSniClientFor(
    originalHost: String,
    parentSniHost: String,
    useParallelImagePool: Boolean,
  ): OkHttpClient {
    val cache = if (useParallelImagePool) parentSniImageClientCache else parentSniClientCache
    val base = if (useParallelImagePool) imageClient else client
    return cache.computeIfAbsent(originalHost) {
      val fixedDns =
        object : Dns {
          override fun lookup(hostname: String): List<InetAddress> {
            return resolvePublicAddresses(originalHost)
              ?: throw IOException("No public IP addresses resolved for $originalHost")
          }
        }
      val parentVerifier =
        HostnameVerifier { _, session ->
          defaultHostnameVerifier.verify(parentSniHost, session) ||
            defaultHostnameVerifier.verify(toRfcSafeAliasHost(originalHost), session)
        }
      base.newBuilder().dns(fixedDns).hostnameVerifier(parentVerifier).build()
    }
  }

  fun buildRequest(
    transportUrl: String,
    hostHeader: String?,
    referer: String,
    userAgent: String,
    cookies: String,
    accept: String,
    desktopClientHints: Boolean = false,
  ): Request {
    val parsedUrl =
      transportUrl.toHttpUrlOrNull() ?: throw IOException("Invalid URL: ${transportUrl.take(120)}")
    return Request.Builder()
      .url(parsedUrl)
      .apply {
        if (!hostHeader.isNullOrBlank()) {
          header("Host", hostHeader)
        }
        if (referer.isNotBlank() && MangaUtils.isSafeHttpUrl(referer)) {
          header("Referer", referer)
        }
        if (userAgent.isNotBlank()) {
          header("User-Agent", userAgent)
        }
        if (cookies.isNotBlank()) {
          header("Cookie", cookies)
        }
        header("Accept", accept)
        header("Accept-Language", "en-US,en;q=0.9")
        if (desktopClientHints) {
          header("Sec-CH-UA-Mobile", "?0")
          header("Sec-CH-UA-Platform", "\"Windows\"")
          header("Upgrade-Insecure-Requests", "1")
        }
      }
      .build()
  }

  fun resolvePublicAddresses(hostname: String): List<InetAddress>? {
    val key = hostname.trim().lowercase(Locale.US)
    if (key.isEmpty()) return null
    val now = System.currentTimeMillis()
    val cached = dnsCache[key]
    if (cached != null && now < cached.expiresAtMs) {
      return cached.addresses
    }
    val resolved =
      try {
        dnsLookup(key)
      } catch (_: Throwable) {
        return null
      }
    val publicAddrs = resolved.filterNot { MangaUtils.isDisallowedInetAddress(it) }
    if (publicAddrs.isEmpty()) return null
    // Prefer IPv4 addresses when available to avoid mobile ISP IPv6 blackhole stalls
    val ipv4Only = publicAddrs.filterIsInstance<Inet4Address>()
    val chosen = if (ipv4Only.isNotEmpty()) ipv4Only else publicAddrs
    dnsCache[key] = CachedDnsEntry(addresses = chosen, expiresAtMs = now + DNS_CACHE_TTL_MS)
    return chosen
  }

  fun trimCaches() {
    dnsCache.clear()
    try {
      sharedPool.evictAll()
      imagePool.evictAll()
    } catch (_: Throwable) {
    }
  }

  companion object {
    const val ACCEPT_HTML =
      "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
    const val ACCEPT_IMAGE = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
    const val ACCEPT_JS = "*/*"
    private const val DNS_CACHE_TTL_MS = 10L * 60L * 1000L

    private val HOST_EXTRACT_REGEX = Regex("^https?://([^/:?#]+)", RegexOption.IGNORE_CASE)
    private val RFC_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    fun extractHost(url: String): String? {
      val match = HOST_EXTRACT_REGEX.find(url.trim())
      if (match != null) return match.groupValues[1]
      return try {
        URI(url).host
      } catch (_: Throwable) {
        null
      }
    }

    /**
     * Converts an underscore hostname (`iweb_7.mangapicgallery.com`) into a deterministic,
     * RFC 1035/6066-valid hostname (`iweb-7.mangapicgallery.com`) under the exact same parent domain.
     */
    fun toRfcSafeAliasHost(host: String): String {
      val labels = host.trim().lowercase(Locale.US).split('.')
      return labels.joinToString(".") { label ->
        val cleaned =
          label
            .replace('_', '-')
            .replace(Regex("[^a-z0-9-]"), "-")
            .trim('-')
        cleaned.ifEmpty { "cdn" }
      }
    }

    fun parentDomainOf(host: String): String? {
      val parts = host.trim().lowercase(Locale.US).split('.').filter { it.isNotBlank() }
      if (parts.size < 3) return null
      return parts.drop(1).joinToString(".")
    }

    fun isValidRfcSniHost(host: String): Boolean {
      val trimmed = host.trim().lowercase(Locale.US)
      if (trimmed.isEmpty() || trimmed.length > 253 || !trimmed.contains('.')) return false
      if (trimmed.all { it.isDigit() || it == '.' } || ':' in trimmed) return false
      return trimmed.split('.').all { RFC_LABEL_REGEX.matches(it) }
    }

    fun isSameParentDomain(hostA: String, hostB: String): Boolean {
      val a = hostA.trim().lowercase(Locale.US).split('.').filter { it.isNotBlank() }
      val b = hostB.trim().lowercase(Locale.US).split('.').filter { it.isNotBlank() }
      if (a.size < 2 || b.size < 2) return false
      return a.takeLast(2) == b.takeLast(2)
    }

    fun replaceUrlHost(url: String, oldHost: String, newHost: String): String {
      val schemeEnd = url.indexOf("://")
      if (schemeEnd < 0) return url
      val authorityStart = schemeEnd + 3
      val hostIdx = url.indexOf(oldHost, startIndex = authorityStart, ignoreCase = true)
      if (hostIdx != authorityStart) return url
      return url.substring(0, authorityStart) + newHost + url.substring(authorityStart + oldHost.length)
    }
  }
}
