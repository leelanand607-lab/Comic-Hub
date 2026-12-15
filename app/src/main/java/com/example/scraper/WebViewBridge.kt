package com.example.scraper

import android.os.Build
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import com.example.data.AppDiagnostics
import com.example.model.SeriesMetadata
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

data class ImageInfo(
  val urls: List<String> = emptyList(),
  val placeholders: Int = 0,
  val loading: Int = 0,
  val total: Int = 0,
)

data class PanelNode(
  val kind: String, // "img" or "canvas"
  val src: String,
  val canvasId: String,
  val width: Int,
  val height: Int,
  val ready: Boolean,
) {
  val uniqueKey: String
    get() = if (kind == "canvas") "canvas:$canvasId" else "img:$src"
}

data class PanelSnapshot(
  val panels: List<PanelNode> = emptyList(),
  val placeholders: Int = 0,
  val unloaded: Int = 0,
  val totalSlots: Int = 0,
  val scrollHeight: Int = 0,
  val viewportHeight: Int = 800,
  val scrollY: Int = 0,
  val canvasCount: Int = 0,
)

class WebViewBridge {

  private val webViewRef = AtomicReference<WebView?>(null)
  private val helperWebViewRef = AtomicReference<WebView?>(null)
  private val currentUrlRef = AtomicReference("")
  private val currentTitleRef = AtomicReference("")
  private val pageLoadingFlag = AtomicBoolean(false)
  private val pendingFetches = ConcurrentHashMap<String, CompletableDeferred<String?>>()
  private val helperMutex = Mutex()
  private val helperPageLoadedRef = AtomicReference<CompletableDeferred<Boolean>?>(null)

  inner class JsBridgeInterface {
    @JavascriptInterface
    fun onFetchResult(requestId: String, base64Data: String?) {
      val deferred = pendingFetches.remove(requestId) ?: return
      if (base64Data != null && base64Data.length > MAX_BRIDGE_BASE64_LEN) {
        AppDiagnostics.record("WARNING", "Rejected oversized JS bridge payload (${base64Data.length} chars)")
        deferred.complete(null)
        return
      }
      deferred.complete(base64Data)
    }
  }

  fun attach(webView: WebView) {
    webViewRef.set(webView)
  }

  fun attachAndSync(webView: WebView, url: String?, title: String?, isLoading: Boolean) {
    webViewRef.set(webView)
    updateNavigationState(url, title, isLoading)
  }

  fun detach(webView: WebView) {
    webViewRef.compareAndSet(webView, null)
  }

  fun attachHelper(webView: WebView) {
    helperWebViewRef.set(webView)
  }

  fun detachHelper(webView: WebView) {
    helperWebViewRef.compareAndSet(webView, null)
  }

  fun onHelperPageFinished(success: Boolean) {
    helperPageLoadedRef.getAndSet(null)?.complete(success)
  }

  fun updateNavigationState(url: String?, title: String?, isLoading: Boolean) {
    if (!url.isNullOrBlank()) currentUrlRef.set(url)
    if (title != null) currentTitleRef.set(title)
    pageLoadingFlag.set(isLoading)
  }

  fun hasWebView(): Boolean = webViewRef.get() != null

  fun getCurrentUrl(): String = currentUrlRef.get()

  fun getPageTitle(): String = currentTitleRef.get()

  fun isPageLoading(): Boolean = pageLoadingFlag.get()

  suspend fun getLiveUrl(): String =
    withContext(Dispatchers.Main) { webViewRef.get()?.url ?: currentUrlRef.get() }

  suspend fun getLiveTitle(): String =
    withContext(Dispatchers.Main) { webViewRef.get()?.title ?: currentTitleRef.get() }

  suspend fun getUserAgent(): String =
    withContext(Dispatchers.Main) { webViewRef.get()?.settings?.userAgentString ?: "" }

  fun getCookiesForUrl(url: String): String {
    return try {
      CookieManager.getInstance().getCookie(url) ?: ""
    } catch (_: Exception) {
      ""
    }
  }

  suspend fun loadUrl(url: String) =
    withContext(Dispatchers.Main) {
      if (!MangaUtils.isSafeHttpUrl(url)) {
        AppDiagnostics.record("WARNING", "Blocked unsafe WebView URL scheme: ${url.take(80)}")
        return@withContext
      }
      try {
        pageLoadingFlag.set(true)
        webViewRef.get()?.loadUrl(url)
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "WebView loadUrl failed for $url", t)
      }
    }

  suspend fun reload() =
    withContext(Dispatchers.Main) {
      try {
        pageLoadingFlag.set(true)
        webViewRef.get()?.reload()
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "WebView reload failed", t)
      }
    }

  suspend fun goBack() =
    withContext(Dispatchers.Main) {
      try {
        webViewRef.get()?.goBack()
      } catch (_: Throwable) {
      }
    }

  suspend fun goForward() =
    withContext(Dispatchers.Main) {
      try {
        webViewRef.get()?.goForward()
      } catch (_: Throwable) {
      }
    }

  suspend fun setDesktopMode(desktop: Boolean, userAgent: String) =
    withContext(Dispatchers.Main) {
      try {
        val wv = webViewRef.get() ?: return@withContext
        wv.settings.userAgentString = userAgent
        wv.settings.useWideViewPort = desktop
        wv.settings.loadWithOverviewMode = desktop
        wv.reload()
        helperWebViewRef.get()?.settings?.userAgentString = userAgent
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "WebView setDesktopMode failed", t)
      }
    }

  suspend fun setHelperDesktopMode(userAgent: String) =
    withContext(Dispatchers.Main) {
      try {
        helperWebViewRef.get()?.settings?.userAgentString = userAgent
      } catch (_: Throwable) {
      }
    }

  suspend fun waitForDomLoaded(timeoutMs: Long = 35_000L) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      val state = evaluateRaw("document.readyState")
      if (state == "interactive" || state == "complete") {
        if (!pageLoadingFlag.get() || state == "complete") {
          return
        }
      }
      delay(120)
    }
  }

  /**
   * Returns as soon as the page reaches `complete` OR `interactive` once manga panels are in the DOM
   * (avoiding multi-second stalls waiting on third-party ads or WebView image decoding).
   */
  suspend fun waitForDomInteractiveOrImages(timeoutMs: Long = 25_000L) {
    val deadline = System.currentTimeMillis() + timeoutMs
    var interactiveAt = 0L
    while (System.currentTimeMillis() < deadline) {
      val status =
        evaluateRaw(
          "(() => document.readyState + '|' + (document.querySelectorAll('#pic_container img, .pic_container img, #_imageList img, .reading-content img, #readerarea img, .chapter-content img, img.manga_pic, img.wp-manga-chapter-img, canvas').length) + '|' + (document.querySelector('a.next_page, a[rel=\"next\"], a.pg_next, a.next_chap, a.next-chap, a.btn-next') ? 1 : 0))()"
        )
      if (status != null) {
        val parts = status.split('|')
        val ready = parts.getOrNull(0) ?: ""
        val panelCount = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val hasNext = parts.getOrNull(2) == "1"
        if (ready == "complete" || (!pageLoadingFlag.get() && ready == "interactive")) {
          return
        }
        if (ready == "interactive") {
          if (panelCount > 0 || hasNext) return
          val now = System.currentTimeMillis()
          if (interactiveAt == 0L) interactiveAt = now
          if (now - interactiveAt >= 250L) return
        }
      }
      delay(25)
    }
  }

  suspend fun readPanelSnapshot(): PanelSnapshot {
    val raw = evaluateRaw(MangaUtils.JS_PANEL_SNAPSHOT) ?: return PanelSnapshot()
    return try {
      val obj = JSONObject(raw)
      val arr = obj.optJSONArray("panels")
      val panels =
        buildList {
          if (arr != null) {
            for (i in 0 until arr.length()) {
              val item = arr.optJSONObject(i) ?: continue
              val kind = item.optString("kind", "img")
              val src = item.optString("src", "").trim()
              val canvasId = item.optString("canvasId", "").trim()
              if (kind == "img" && src.isEmpty()) continue
              if (kind == "canvas" && canvasId.isEmpty()) continue
              add(
                PanelNode(
                  kind = kind,
                  src = src,
                  canvasId = canvasId,
                  width = item.optInt("width", 0),
                  height = item.optInt("height", 0),
                  ready = item.optBoolean("ready", true),
                )
              )
            }
          }
        }
      PanelSnapshot(
        panels = panels,
        placeholders = obj.optInt("placeholders", 0),
        unloaded = obj.optInt("unloaded", 0),
        totalSlots = obj.optInt("totalSlots", panels.size),
        scrollHeight = obj.optInt("scrollHeight", 0),
        viewportHeight = obj.optInt("viewportHeight", 800).coerceAtLeast(240),
        scrollY = obj.optInt("scrollY", 0),
        canvasCount = obj.optInt("canvasCount", 0),
      )
    } catch (_: Exception) {
      PanelSnapshot()
    }
  }

  suspend fun readImageInfo(): ImageInfo {
    val raw = evaluateRaw(MangaUtils.JS_IMAGE_INFO) ?: return ImageInfo()
    return try {
      val obj = JSONObject(raw)
      val arr = obj.optJSONArray("urls")
      val urls =
        buildList {
          if (arr != null) {
            for (i in 0 until arr.length()) {
              val item = arr.optString(i)
              if (item.isNotBlank()) add(item)
            }
          }
        }
      ImageInfo(
        urls = urls,
        placeholders = obj.optInt("placeholders", 0),
        loading = obj.optInt("loading", 0),
        total = obj.optInt("total", 0),
      )
    } catch (_: Exception) {
      ImageInfo()
    }
  }

  suspend fun readPageMeta(): Pair<String, String> {
    val raw = evaluateRaw(MangaUtils.JS_PAGE_META)
    if (raw.isNullOrBlank()) return "Unknown_Series" to "Unknown_Chapter"
    return try {
      val obj = JSONObject(raw)
      val rawSeries = obj.optString("series", "").trim()
      val rawChapter = obj.optString("chapter", "").trim()
      val series =
        if (rawSeries.isNotEmpty()) MangaUtils.sanitizeFilename(rawSeries) else "Unknown_Series"
      val chapter =
        if (rawChapter.isNotEmpty()) MangaUtils.sanitizeFilename(rawChapter) else "Unknown_Chapter"
      series to chapter
    } catch (_: Exception) {
      "Unknown_Series" to "Unknown_Chapter"
    }
  }

  suspend fun readSeriesSourceUrl(): String? {
    val liveUrl = getLiveUrl()
    val raw = evaluateRaw(MangaUtils.JS_SERIES_SOURCE_URL)?.trim().orEmpty()
    val resolved =
      when {
        raw.isNotBlank() -> MangaUtils.resolveUrl(liveUrl, raw)
        liveUrl.isNotBlank() -> liveUrl
        else -> ""
      }
    return resolved.takeIf { MangaUtils.isSafeHttpUrl(it) }
  }

  suspend fun readSeriesDetails(): SeriesMetadata? {
    val raw = evaluateRaw(MangaUtils.JS_SERIES_DETAILS) ?: return null
    val liveUrl = getLiveUrl()
    val seriesHref = readSeriesSourceUrl()
    return try {
      val obj = JSONObject(raw)
      val rawTitle = obj.optString("title", "").trim()
      if (rawTitle.isBlank()) return null
      val safeTitle = MangaUtils.sanitizeFilename(rawTitle)
      val rawCover = obj.optString("coverUrl", "").trim()
      val coverUrl = if (rawCover.isNotBlank()) MangaUtils.resolveUrl(liveUrl, rawCover) else null
      val author = obj.optString("author", "").trim()
      val status = obj.optString("status", "").trim()
      val synopsis = obj.optString("synopsis", "").trim()
      val arr = obj.optJSONArray("genres")
      val genres =
        buildList {
          if (arr != null) {
            for (i in 0 until arr.length()) {
              val g = arr.optString(i).trim()
              if (g.isNotEmpty()) add(g)
            }
          }
        }
      val sourceUrl = if (!seriesHref.isNullOrBlank()) seriesHref else liveUrl
      SeriesMetadata(
        seriesName = safeTitle,
        coverUrl = coverUrl,
        author = author,
        status = status,
        genres = genres,
        synopsis = synopsis,
        sourceUrl = sourceUrl,
      )
    } catch (_: Exception) {
      null
    }
  }

  suspend fun readPageTipText(): String? {
    return evaluateRaw(MangaUtils.JS_PAGE_TIP)
  }

  suspend fun nudge(step: Int) {
    evaluateRaw(MangaUtils.jsNudge(step))
  }

  suspend fun sweepTo(frac: Double) {
    withContext(Dispatchers.Main) {
      val wv = webViewRef.get()
      if (wv != null) {
        val maxScroll = (wv.contentHeight * wv.scale - wv.height).toInt().coerceAtLeast(0)
        wv.scrollTo(0, (maxScroll * frac).toInt())
      }
    }
    evaluateRaw(MangaUtils.jsSweepTo(frac))
  }

  suspend fun scrollToY(yPx: Int) {
    evaluateRaw(MangaUtils.jsScrollToY(yPx.coerceAtLeast(0)))
  }

  suspend fun scrollCanvasIntoView(canvasId: String) {
    evaluateRaw(MangaUtils.jsScrollCanvasIntoView(canvasId))
  }

  suspend fun clearWebViewCaches() =
    withContext(Dispatchers.Main) {
      try {
        webViewRef.get()?.clearCache(true)
      } catch (_: Throwable) {
      }
      try {
        helperWebViewRef.get()?.clearCache(true)
      } catch (_: Throwable) {
      }
    }

  /**
   * Elevates the scraping WebView renderer priority to IMPORTANT while background downloads are
   * running so Android's low-memory killer (lmkd) does not terminate the Chromium renderer after
   * ~15 chapters, and keeps Chromium JS timers alive while backgrounded.
   */
  suspend fun setScrapingPriority(active: Boolean) =
    withContext(Dispatchers.Main) {
      val priority =
        if (active) WebView.RENDERER_PRIORITY_IMPORTANT else WebView.RENDERER_PRIORITY_BOUND
      val waiveWhenNotVisible = !active
      try {
        webViewRef.get()?.let { wv ->
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.setRendererPriorityPolicy(priority, waiveWhenNotVisible)
          }
          if (active) {
            wv.onResume()
            wv.resumeTimers()
          }
        }
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "setScrapingPriority($active) failed on primary WebView", t)
      }
      try {
        helperWebViewRef.get()?.let { helper ->
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            helper.setRendererPriorityPolicy(priority, waiveWhenNotVisible)
          }
          if (active) {
            helper.onResume()
            helper.resumeTimers()
          }
        }
      } catch (_: Throwable) {
      }
    }

  /**
   * Ensures Chromium JS timers and rendering callbacks stay unthrottled when the app is in the
   * background or the screen is off.
   */
  suspend fun ensureTimersRunning() =
    withContext(Dispatchers.Main) {
      try {
        webViewRef.get()?.let { wv ->
          wv.onResume()
          wv.resumeTimers()
        }
      } catch (_: Throwable) {
      }
    }

  /**
   * Trims only the in-memory WebView resource cache (preserving cookies and disk storage)
   * between chapters to prevent Chromium renderer RAM bloat across long 50-200+ chapter runs.
   */
  suspend fun trimScrapingWebViewMemory() =
    withContext(Dispatchers.Main) {
      try {
        webViewRef.get()?.clearCache(false)
      } catch (_: Throwable) {
      }
      try {
        helperWebViewRef.get()?.clearCache(false)
      } catch (_: Throwable) {
      }
    }

  suspend fun scrollToTop() {
    withContext(Dispatchers.Main) {
      webViewRef.get()?.scrollTo(0, 0)
    }
    evaluateRaw("window.scrollTo(0, 0)")
  }

  suspend fun clickNext(): Boolean {
    val raw = evaluateRaw(MangaUtils.JS_CLICK_NEXT)
    return raw == "true"
  }

  suspend fun readNextChapterHref(): String? {
    val raw = evaluateRaw(MangaUtils.JS_NEXT_CHAPTER_HREF)?.trim()
    if (raw.isNullOrBlank()) return null
    val resolved = MangaUtils.resolveUrl(getLiveUrl(), raw)
    return resolved.takeIf { MangaUtils.isSafeHttpUrl(it) }
  }

  suspend fun hasNextButton(): Boolean = evaluateRaw(MangaUtils.JS_HAS_NEXT_BUTTON) == "true"

  suspend fun readEmbeddedImgsrcs(): List<String> {
    val raw = evaluateRaw(MangaUtils.JS_EMBEDDED_IMGSRCS) ?: return emptyList()
    val baseUrl = getLiveUrl()
    return try {
      val arr = org.json.JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val item = arr.optString(i).trim()
          if (item.isNotEmpty()) {
            val resolved = MangaUtils.resolveUrl(baseUrl, item)
            if (MangaUtils.isSafeHttpUrl(resolved)) add(resolved)
          }
        }
      }
    } catch (_: Throwable) {
      emptyList()
    }
  }

  suspend fun findFirstChapterUrl(): String? {
    val raw = evaluateRaw(MangaUtils.JS_FIND_FIRST_CHAPTER_URL)?.trim()
    if (raw.isNullOrBlank()) return null
    val resolved = MangaUtils.resolveUrl(getLiveUrl(), raw)
    return resolved.takeIf { MangaUtils.isSafeHttpUrl(it) }
  }

  suspend fun autofillLogin(email: String, password: String): Boolean {
    val liveUrl = getLiveUrl()
    if (!MangaUtils.isHttpsUrl(liveUrl)) {
      AppDiagnostics.record("WARNING", "Refused credential autofill on non-HTTPS URL: ${liveUrl.take(80)}")
      return false
    }
    val raw = evaluateRaw(MangaUtils.jsAutofillLogin(email, password))
    return raw == "true"
  }

  suspend fun captureCanvasBase64(canvasId: String): ByteArray? {
    val wv = webViewRef.get() ?: return null
    val requestId = UUID.randomUUID().toString()
    val deferred = CompletableDeferred<String?>()
    pendingFetches[requestId] = deferred

    val dispatched =
      withContext(Dispatchers.Main) {
        try {
          wv.evaluateJavascript(MangaUtils.jsCaptureCanvasById(requestId, canvasId), null)
          true
        } catch (t: Throwable) {
          AppDiagnostics.record("WARNING", "captureCanvasBase64 evaluateJavascript failed", t)
          false
        }
      }
    if (!dispatched) {
      pendingFetches.remove(requestId)
      return null
    }

    val b64 = withTimeoutOrNull(20_000L) { deferred.await() }
    pendingFetches.remove(requestId)
    if (b64.isNullOrBlank()) return null

    return try {
      Base64.decode(b64, Base64.DEFAULT)
    } catch (_: Exception) {
      null
    }
  }

  suspend fun fetchImageBase64(url: String): ByteArray? {
    val wv = webViewRef.get() ?: return null
    val requestId = UUID.randomUUID().toString()
    val deferred = CompletableDeferred<String?>()
    pendingFetches[requestId] = deferred

    val dispatched =
      withContext(Dispatchers.Main) {
        try {
          wv.evaluateJavascript(MangaUtils.jsFetchBase64(requestId, url), null)
          true
        } catch (t: Throwable) {
          AppDiagnostics.record("WARNING", "fetchImageBase64 evaluateJavascript failed", t)
          false
        }
      }
    if (!dispatched) {
      pendingFetches.remove(requestId)
      return null
    }

    val b64 = withTimeoutOrNull(25_000L) { deferred.await() }
    pendingFetches.remove(requestId)
    if (b64.isNullOrBlank()) return null

    return try {
      Base64.decode(b64, Base64.DEFAULT)
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Loads an image directly as the top-level document in a hidden same-origin helper WebView
   * with the exact Referer header, bypassing CORS and using Chromium's own TLS/Cloudflare stack.
   * Uses LOAD_NO_CACHE and cache: 'no-store' to prevent stale/corrupt cached image payloads.
   */
  suspend fun captureImageViaHelperWebView(url: String, referer: String): ByteArray? =
    helperMutex.withLock {
      if (!MangaUtils.isSafeHttpUrl(url)) return@withLock null
      val helper = helperWebViewRef.get() ?: return null
      val pageReady = CompletableDeferred<Boolean>()
      helperPageLoadedRef.getAndSet(pageReady)?.cancel()

      withContext(Dispatchers.Main) {
        helper.onResume()
        helper.resumeTimers()
        helper.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        val headers =
          if (referer.isNotBlank() && MangaUtils.isSafeHttpUrl(referer)) {
            mapOf("Referer" to referer, "Cache-Control" to "no-cache")
          } else {
            mapOf("Cache-Control" to "no-cache")
          }
        helper.loadUrl(url, headers)
      }

      val loaded = withTimeoutOrNull(20_000L) { pageReady.await() } ?: false
      if (!loaded) return null

      val requestId = UUID.randomUUID().toString()
      val fetchDeferred = CompletableDeferred<String?>()
      pendingFetches[requestId] = fetchDeferred

      val script =
        """
        (async () => {
          const reqId = ${JSONObject.quote(requestId)};
          const toB64 = (buf) => {
            let bin = '';
            const chunk = 0x8000;
            for (let i = 0; i < buf.length; i += chunk) {
              bin += String.fromCharCode.apply(null, buf.subarray(i, i + chunk));
            }
            return btoa(bin);
          };
          try {
            const img = document.querySelector('img');
            if (img) {
              if (!img.complete) {
                await new Promise((res) => {
                  const done = () => res();
                  img.addEventListener('load', done, { once: true });
                  img.addEventListener('error', done, { once: true });
                  setTimeout(done, 4000);
                });
              }
              if (img.decode) {
                try { await img.decode(); } catch (_) {}
              }
              if (img.naturalWidth >= 32 && img.naturalHeight >= 32) {
                const cv = document.createElement('canvas');
                cv.width = img.naturalWidth;
                cv.height = img.naturalHeight;
                cv.getContext('2d').drawImage(img, 0, 0, img.naturalWidth, img.naturalHeight);
                let d = '';
                if (cv.width <= 16383 && cv.height <= 16383) {
                  d = cv.toDataURL('image/webp', 0.97);
                  if (!d || !d.startsWith('data:image/webp')) {
                    d = cv.toDataURL('image/png');
                  }
                } else {
                  d = cv.toDataURL('image/jpeg', 0.96);
                }
                const idx = d ? d.indexOf(',') : -1;
                if (idx > 0) {
                  window.PanelRipBridge.onFetchResult(reqId, d.substring(idx + 1));
                  return;
                }
              }
            }
          } catch (_) {}
          try {
            const r = await fetch(window.location.href, { credentials: 'include', cache: 'force-cache' });
            if (r.ok) {
              const buf = new Uint8Array(await r.arrayBuffer());
              window.PanelRipBridge.onFetchResult(reqId, toB64(buf));
              return;
            }
          } catch (_) {}
          window.PanelRipBridge.onFetchResult(reqId, null);
        })();
        """.trimIndent()

      val dispatched =
        withContext(Dispatchers.Main) {
          try {
            helper.evaluateJavascript(script, null)
            true
          } catch (t: Throwable) {
            AppDiagnostics.record("WARNING", "helper evaluateJavascript failed", t)
            false
          }
        }
      if (!dispatched) {
        pendingFetches.remove(requestId)
        return@withLock null
      }

      val b64 = withTimeoutOrNull(15_000L) { fetchDeferred.await() }
      pendingFetches.remove(requestId)
      if (b64.isNullOrBlank()) return null

      return try {
        Base64.decode(b64, Base64.DEFAULT)
      } catch (_: Exception) {
        null
      }
    }

  /**
   * Loads an HTML page in the hidden helper WebView using active Cloudflare/session cookies
   * and returns the rendered `document.documentElement.outerHTML`.
   */
  suspend fun fetchPageHtmlViaHelperWebView(
    url: String,
    referer: String = "https://www.mangago.me/",
  ): String? =
    helperMutex.withLock {
      if (!MangaUtils.isSafeHttpUrl(url)) return@withLock null
      val helper = helperWebViewRef.get() ?: return null
      val pageReady = CompletableDeferred<Boolean>()
      helperPageLoadedRef.getAndSet(pageReady)?.cancel()

      withContext(Dispatchers.Main) {
        val headers =
          if (referer.isNotBlank() && MangaUtils.isSafeHttpUrl(referer)) mapOf("Referer" to referer)
          else emptyMap()
        helper.loadUrl(url, headers)
      }

      val loaded = withTimeoutOrNull(18_000L) { pageReady.await() } ?: false
      if (!loaded) return null

      // Wait briefly if a fast Cloudflare JS check or redirect is settling
      repeat(6) { attempt ->
        val html =
          withContext(Dispatchers.Main) {
            withTimeoutOrNull(8_000L) {
              suspendCancellableCoroutine<String?> { cont ->
                try {
                  helper.evaluateJavascript("document.documentElement ? document.documentElement.outerHTML : ''") { res ->
                    val decoded = decodeEvaluateResult(res)
                    if (cont.isActive) cont.resume(decoded)
                  }
                } catch (_: Throwable) {
                  if (cont.isActive) cont.resume(null)
                }
              }
            }
          }
        if (!html.isNullOrBlank()) {
          val isChallenge =
            "Just a moment" in html || "Checking your browser" in html || "cf-browser-verification" in html
          if (!isChallenge || attempt == 5) {
            return@withLock if (isChallenge) null else html
          }
        }
        delay(500)
      }
      null
    }

  private suspend fun evaluateRaw(script: String): String? =
    withContext(Dispatchers.Main) {
      val wv = webViewRef.get() ?: return@withContext null
      withTimeoutOrNull(12_000L) {
        suspendCancellableCoroutine { cont ->
          try {
            wv.evaluateJavascript(script) { result ->
              val decoded = decodeEvaluateResult(result)
              if (cont.isActive) cont.resume(decoded)
            }
          } catch (t: Throwable) {
            AppDiagnostics.record("WARNING", "WebView evaluateRaw failed", t)
            if (cont.isActive) cont.resume(null)
          }
        }
      }
    }

  private fun decodeEvaluateResult(raw: String?): String? {
    if (raw == null || raw == "null" || raw == "undefined") return null
    return try {
      val parsed = JSONTokener(raw).nextValue()
      when (parsed) {
        null, JSONObject.NULL -> null
        else -> parsed.toString()
      }
    } catch (_: Exception) {
      raw
    }
  }

  companion object {
    private const val MAX_BRIDGE_BASE64_LEN = 48 * 1024 * 1024
  }
}
