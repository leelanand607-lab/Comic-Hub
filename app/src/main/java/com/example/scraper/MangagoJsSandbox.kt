package com.example.scraper

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.data.AppDiagnostics
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Ultra-fast (~10–25ms), zero-network blank JavaScript sandbox used strictly as a fallback when
 * Mangago rotates its `chapter.js` obfuscation so pure-Kotlin AES decryption cannot decode
 * `var imgsrcs`.
 *
 * Unlike a page-rendering WebView:
 * - Loads a tiny `about:blank` DOM/jQuery stub with `https://www.mangago.me/` origin via
 *   `loadDataWithBaseURL`
 * - Sets `blockNetworkLoads = true`, `blockNetworkImage = true`, `loadsImagesAutomatically = false`
 *   and intercepts every subresource request with an empty response so ZERO network traffic, ads,
 *   or image decodes can ever occur
 * - Evaluates the cached `chapter.js` text directly in V8 and reads back the decrypted `imgsrcs`
 *   array
 */
class MangagoJsSandbox(
  private val appContext: Context,
  private val userAgent: String,
) {

  data class SandboxDecryptResult(
    val urls: List<String> = emptyList(),
    val elapsedMs: Long = 0L,
    val error: String? = null,
  )

  private val mutex = Mutex()
  private var webView: WebView? = null
  private var isClosed = false

  suspend fun decryptImgsrcs(
    rawImgsrcs: String,
    chapterJsSource: String,
    pageUrl: String,
    totalPages: Int?,
  ): SandboxDecryptResult =
    mutex.withLock {
      if (isClosed) return@withLock SandboxDecryptResult(error = "Sandbox closed")
      if (rawImgsrcs.isBlank() || chapterJsSource.isBlank()) {
        return@withLock SandboxDecryptResult(error = "Missing imgsrcs or chapter.js source")
      }
      val startedAt = System.currentTimeMillis()
      val wv = ensureWebView() ?: return@withLock SandboxDecryptResult(error = "WebView unavailable")

      // Reset blank stub cleanly for each execution so chapter.js top-level IIFE runs in a fresh scope
      val stubLoaded = loadCleanStub(wv, pageUrl)
      if (!stubLoaded) {
        return@withLock SandboxDecryptResult(
          elapsedMs = System.currentTimeMillis() - startedAt,
          error = "Failed to initialize blank JS stub",
        )
      }

      // Inject chapter variables + evaluate cached chapter.js + collect decrypted URLs
      val evalScript = buildDecryptHarnessScript(rawImgsrcs, chapterJsSource, pageUrl, totalPages ?: 1)
      val rawJson = evaluateJs(wv, evalScript, timeoutMs = 6_000L)
      val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
      if (rawJson.isNullOrBlank()) {
        return@withLock SandboxDecryptResult(
          elapsedMs = elapsed,
          error = "JS sandbox returned empty result",
        )
      }

      return@withLock parseSandboxResponse(rawJson, pageUrl, elapsed)
    }

  suspend fun close() =
    mutex.withLock {
      isClosed = true
      val wv = webView ?: return@withLock
      webView = null
      withContext(Dispatchers.Main) {
        try {
          wv.stopLoading()
          wv.loadUrl("about:blank")
          wv.destroy()
        } catch (_: Throwable) {
        }
      }
    }

  @SuppressLint("SetJavaScriptEnabled")
  private suspend fun ensureWebView(): WebView? {
    webView?.let { return it }
    return withContext(Dispatchers.Main) {
      try {
        val wv = WebView(appContext)
        wv.settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          loadsImagesAutomatically = false
          blockNetworkImage = true
          blockNetworkLoads = true
          cacheMode = WebSettings.LOAD_NO_CACHE
          if (userAgent.isNotBlank()) {
            userAgentString = userAgent
          }
        }
        webView = wv
        wv
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Failed to create MangagoJsSandbox WebView", t)
        null
      }
    }
  }

  private suspend fun loadCleanStub(wv: WebView, pageUrl: String): Boolean {
    val baseOrigin =
      if (MangagoParser.isMangagoUrl(pageUrl)) pageUrl else "https://www.mangago.me/"
    val ready = CompletableDeferred<Boolean>()
    withContext(Dispatchers.Main) {
      wv.webViewClient =
        object : WebViewClient() {
          override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
          ): WebResourceResponse {
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
          }

          override fun onPageFinished(view: WebView?, url: String?) {
            ready.complete(true)
          }
        }
      wv.loadDataWithBaseURL(baseOrigin, BLANK_STUB_HTML, "text/html", "UTF-8", null)
    }
    return withTimeoutOrNull(4_000L) { ready.await() } == true
  }

  private suspend fun evaluateJs(wv: WebView, script: String, timeoutMs: Long): String? =
    withContext(Dispatchers.Main) {
      withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
          try {
            wv.evaluateJavascript(script) { raw ->
              val decoded = decodeJsString(raw)
              if (cont.isActive) cont.resume(decoded)
            }
          } catch (t: Throwable) {
            AppDiagnostics.record("WARNING", "MangagoJsSandbox evaluateJavascript failed", t)
            if (cont.isActive) cont.resume(null)
          }
        }
      }
    }

  private fun parseSandboxResponse(
    rawJson: String,
    pageUrl: String,
    elapsedMs: Long,
  ): SandboxDecryptResult {
    return try {
      val obj = JSONObject(rawJson)
      val arr = obj.optJSONArray("urls")
      val urls = ArrayList<String>(arr?.length() ?: 0)
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val u = arr.optString(i, "").trim()
          if (u.isNotEmpty()) {
            val resolved = MangaUtils.resolveUrl(pageUrl, u)
            if (MangaUtils.isSafeHttpUrl(resolved)) {
              urls.add(resolved)
            }
          }
        }
      }
      val err = obj.optString("error", "").takeIf { it.isNotBlank() }
      SandboxDecryptResult(
        urls = urls,
        elapsedMs = elapsedMs,
        error = if (urls.isEmpty()) (err ?: "chapter.js did not produce decrypted URLs") else null,
      )
    } catch (t: Throwable) {
      SandboxDecryptResult(
        elapsedMs = elapsedMs,
        error = "Malformed JS sandbox output: ${t.message}",
      )
    }
  }

  private fun decodeJsString(raw: String?): String? {
    if (raw == null || raw == "null" || raw == "undefined") return null
    return try {
      val parsed = JSONTokener(raw).nextValue()
      when (parsed) {
        null, JSONObject.NULL -> null
        else -> parsed.toString()
      }
    } catch (_: Throwable) {
      raw
    }
  }

  private fun buildDecryptHarnessScript(
    rawImgsrcs: String,
    chapterJsSource: String,
    pageUrl: String,
    totalPages: Int,
  ): String {
    val quotedImgsrcs = JSONObject.quote(rawImgsrcs)
    val quotedUrl = JSONObject.quote(pageUrl)
    val quotedChapterJs = JSONObject.quote(chapterJsSource)
    return """
      (() => {
        try {
          window.imgsrcs = $quotedImgsrcs;
          window.total_pages = $totalPages;
          window.current_page = 1;
          window.pcurl = $quotedUrl;
          window.WEB_ROOT = 'https://www.mangago.me';
          window.AVATAR_ROOT = 'https://pic1.mangapicgallery.com';
          window._multimode = '';
          window.av = '';
          window.__capturedUrls = [];
          try {
            (0, eval)($quotedChapterJs);
          } catch (innerErr) {
            window.__sandboxErr = String(innerErr && innerErr.message ? innerErr.message : innerErr);
          }
          const out = [];
          const pushCandidates = (val) => {
            if (!val) return;
            if (Array.isArray(val)) {
              for (const item of val) {
                if (typeof item === 'string' && /^https?:\/\//i.test(item.trim())) {
                  out.push(item.trim());
                }
              }
            } else if (typeof val === 'string') {
              const s = val.trim();
              if (/https?:\/\//i.test(s)) {
                for (const part of s.split(',')) {
                  const p = part.trim().replace(/^['"]|['"]$/g, '');
                  if (/^https?:\/\//i.test(p)) out.push(p);
                }
              }
            }
          };
          pushCandidates(window.imgsrcs);
          if (out.length === 0 && typeof imgsrcs !== 'undefined') pushCandidates(imgsrcs);
          if (out.length === 0 && typeof imglist !== 'undefined') pushCandidates(imglist);
          if (out.length === 0 && typeof window.imglist !== 'undefined') pushCandidates(window.imglist);
          if (out.length === 0 && typeof window.pic_list !== 'undefined') pushCandidates(window.pic_list);
          if (out.length === 0 && window.__capturedUrls && window.__capturedUrls.length > 0) {
            pushCandidates(window.__capturedUrls);
          }
          if (out.length === 0) {
            const imgs = document.querySelectorAll('#pic_container img, img');
            for (const im of imgs) {
              const s = (im.getAttribute('src') || im.getAttribute('data-src') || '').trim();
              if (/^https?:\/\//i.test(s)) out.push(s);
            }
          }
          return JSON.stringify({ urls: out, error: window.__sandboxErr || '' });
        } catch (e) {
          return JSON.stringify({ urls: [], error: String(e && e.message ? e.message : e) });
        }
      })();
    """.trimIndent()
  }

  companion object {
    /**
     * Minimal zero-network HTML page with a chainable Proxy-backed jQuery mock so Mangago's
     * `chapter.js` decrypts `imgsrcs` cleanly without throwing on missing page chrome.
     */
    private val BLANK_STUB_HTML =
      """
      <!DOCTYPE html>
      <html>
      <head><meta charset="utf-8"><title>sandbox</title></head>
      <body id="body">
        <a id="pic_container" href="#"></a>
        <input type="hidden" id="curl" value="/uu/ch/pg-{page}/">
        <input type="hidden" id="av" value="">
        <script>
          (function() {
            const captureHtmlUrls = (html) => {
              if (typeof html !== 'string') return;
              const re = /https?:\/\/[^\s"'<>]+/gi;
              let m;
              while ((m = re.exec(html)) !== null) {
                if (/\.(jpe?g|png|webp|gif|avif)/i.test(m[0]) || /newpiclink|cspiclink/i.test(m[0])) {
                  if (!window.__capturedUrls) window.__capturedUrls = [];
                  window.__capturedUrls.push(m[0]);
                }
              }
            };
            const makeChain = () => {
              const obj = { length: 1, 0: document.getElementById('pic_container') };
              return new Proxy(obj, {
                get(target, prop) {
                  if (prop === 'length') return 1;
                  if (prop === '0') return target[0];
                  if (prop === 'val') return () => '/uu/ch/pg-{page}/';
                  if (prop === 'width' || prop === 'height') return () => 950;
                  if (prop === 'attr') return (k, v) => { if (k === 'src' && v) captureHtmlUrls(String(v)); return v === undefined ? '' : proxy; };
                  if (prop === 'html' || prop === 'append' || prop === 'prepend') {
                    return (v) => { if (v !== undefined) captureHtmlUrls(String(v)); return proxy; };
                  }
                  if (prop === 'ready') return (fn) => { if (typeof fn === 'function') { try { fn(); } catch (_) {} } return proxy; };
                  if (prop === 'each') return () => proxy;
                  return (...args) => proxy;
                }
              });
            };
            const proxy = makeChain();
            const jq = function(arg) {
              if (typeof arg === 'function') { try { arg(); } catch (_) {} }
              return proxy;
            };
            jq.cookie = () => '';
            jq.localStorage = () => null;
            jq.get = () => proxy;
            jq.post = () => proxy;
            jq.ajax = () => proxy;
            jq.extend = Object.assign;
            jq.fn = {};
            window.jQuery = jq;
            window.$ = jq;
          })();
        </script>
      </body>
      </html>
      """.trimIndent()
  }
}
