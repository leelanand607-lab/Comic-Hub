package com.example.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.AppDiagnostics
import com.example.model.BrowserBookmark
import com.example.model.BrowserHistoryEntry
import com.example.model.BrowserTabState
import com.example.model.MangaConstants
import com.example.model.ScraperUiState
import com.example.scraper.WebViewBridge
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicBrandGradient
import com.example.ui.theme.ComicError
import com.example.ui.theme.ComicGoldButtonGradient
import com.example.ui.theme.ComicInkDeep
import com.example.ui.theme.ComicSuccess
import com.example.ui.theme.ComicSuccessGradient
import com.example.ui.theme.ComicYellow
import com.example.ui.theme.MonoFontFamily

@SuppressLint("ViewConstructor")
class ObservableScrollWebView(context: Context) : WebView(context) {
  var onScrollHideChanged: ((Boolean) -> Unit)? = null
  var autoHideEnabled: Boolean = true
    set(value) {
      field = value
      if (!value) {
        scrollAccumulated = 0
        isBarsHiddenState = false
      }
    }
  var isBarsHiddenState: Boolean = false
  private var scrollAccumulated: Int = 0
  private var cooldownUntilUptimeMs: Long = 0L

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (h != oldh) {
      cooldownUntilUptimeMs = SystemClock.uptimeMillis() + 340L
      scrollAccumulated = 0
    }
  }

  override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
    super.onScrollChanged(l, t, oldl, oldt)
    if (!autoHideEnabled) {
      scrollAccumulated = 0
      return
    }
    val density = resources.displayMetrics.density.coerceAtLeast(1f)
    val now = SystemClock.uptimeMillis()
    val topSnapPx = (10f * density).toInt()
    if (t <= topSnapPx) {
      if (isBarsHiddenState && (t == 0 || now >= cooldownUntilUptimeMs)) {
        isBarsHiddenState = false
        cooldownUntilUptimeMs = now + 320L
        onScrollHideChanged?.invoke(false)
      }
      scrollAccumulated = 0
      return
    }
    if (now < cooldownUntilUptimeMs) {
      scrollAccumulated = 0
      return
    }

    val dy = t - oldt
    if (dy == 0) return
    if ((dy > 0 && scrollAccumulated < 0) || (dy < 0 && scrollAccumulated > 0)) {
      scrollAccumulated = 0
    }
    scrollAccumulated += dy

    val hideThreshold = (48f * density).toInt()
    val showThreshold = (32f * density).toInt()
    val minScrolledY = (44f * density).toInt()
    val minScrollableExtra = (220f * density).toInt()

    if (
      !isBarsHiddenState &&
        scrollAccumulated >= hideThreshold &&
        t > minScrolledY &&
        computeVerticalScrollRange() > height + minScrollableExtra
    ) {
      isBarsHiddenState = true
      cooldownUntilUptimeMs = now + 420L
      scrollAccumulated = 0
      onScrollHideChanged?.invoke(true)
    } else if (isBarsHiddenState && scrollAccumulated <= -showThreshold) {
      isBarsHiddenState = false
      cooldownUntilUptimeMs = now + 420L
      scrollAccumulated = 0
      onScrollHideChanged?.invoke(false)
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createConfiguredWebView(
  context: Context,
  tabId: String,
  desktopMode: Boolean,
  bridgeInterface: Any?,
  onScrollHideChanged: (Boolean) -> Unit,
  onLinkLongPressed: (String) -> Unit,
  onStateChanged: (tabId: String, url: String?, title: String?, canBack: Boolean, canForward: Boolean, loading: Boolean) -> Unit,
): ObservableScrollWebView {
  return ObservableScrollWebView(context).apply {
    layoutParams =
      ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      )
    this.onScrollHideChanged = onScrollHideChanged
    isLongClickable = true
    setOnLongClickListener { view ->
      val wv = view as? WebView ?: return@setOnLongClickListener false
      val hit = wv.hitTestResult ?: return@setOnLongClickListener false
      when (hit.type) {
        WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
          val link = hit.extra?.trim()
          if (!link.isNullOrBlank() && com.example.scraper.MangaUtils.isSafeHttpUrl(link)) {
            onLinkLongPressed(link)
            true
          } else {
            false
          }
        }
        WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
          val handler =
            Handler(Looper.getMainLooper()) { msg ->
              val link = msg.data?.getString("url")?.trim()
              if (!link.isNullOrBlank() && com.example.scraper.MangaUtils.isSafeHttpUrl(link)) {
                onLinkLongPressed(link)
              }
              true
            }
          val msg = handler.obtainMessage()
          wv.requestFocusNodeHref(msg)
          true
        }
        else -> false
      }
    }
    settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      databaseEnabled = true
      allowFileAccess = false
      allowContentAccess = false
      @Suppress("DEPRECATION")
      allowFileAccessFromFileURLs = false
      @Suppress("DEPRECATION")
      allowUniversalAccessFromFileURLs = false
      javaScriptCanOpenWindowsAutomatically = false
      loadsImagesAutomatically = true
      useWideViewPort = desktopMode
      loadWithOverviewMode = desktopMode
      builtInZoomControls = true
      displayZoomControls = false
      setSupportZoom(true)
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        safeBrowsingEnabled = true
      }
      userAgentString =
        if (desktopMode) MangaConstants.DESKTOP_USER_AGENT else MangaConstants.MOBILE_USER_AGENT
    }
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    cookieManager.setAcceptThirdPartyCookies(this, true)

    if (bridgeInterface != null) {
      addJavascriptInterface(bridgeInterface, "PanelRipBridge")
    }

    webViewClient =
      object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
          view: WebView?,
          request: WebResourceRequest?,
        ): Boolean {
          val scheme = request?.url?.scheme?.lowercase() ?: return true
          return scheme != "http" && scheme != "https"
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
          super.onPageStarted(view, url, favicon)
          onStateChanged(
            tabId,
            url,
            view?.title,
            view?.canGoBack() ?: false,
            view?.canGoForward() ?: false,
            true,
          )
        }

        override fun onPageFinished(view: WebView?, url: String?) {
          super.onPageFinished(view, url)
          CookieManager.getInstance().flush()
          onStateChanged(
            tabId,
            url,
            view?.title,
            view?.canGoBack() ?: false,
            view?.canGoForward() ?: false,
            false,
          )
        }

        override fun onReceivedError(
          view: WebView?,
          request: WebResourceRequest?,
          error: WebResourceError?,
        ) {
          super.onReceivedError(view, request, error)
          if (request?.isForMainFrame == true) {
            val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.description else "error"
            AppDiagnostics.record("WEBVIEW", "Tab $tabId error on ${request.url}: $desc")
          }
        }

        override fun onReceivedHttpError(
          view: WebView?,
          request: WebResourceRequest?,
          errorResponse: WebResourceResponse?,
        ) {
          super.onReceivedHttpError(view, request, errorResponse)
          if (request?.isForMainFrame == true) {
            AppDiagnostics.record("WEBVIEW", "Tab $tabId HTTP ${errorResponse?.statusCode} on ${request.url}")
          }
        }

        override fun onRenderProcessGone(
          view: WebView?,
          detail: RenderProcessGoneDetail?,
        ): Boolean {
          val crashed =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail?.didCrash() == true else true
          AppDiagnostics.record("ERROR", "WebView($tabId) render process gone (didCrash=$crashed)")
          return true
        }
      }

    webChromeClient =
      object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
          super.onProgressChanged(view, newProgress)
          onStateChanged(
            tabId,
            view?.url,
            view?.title,
            view?.canGoBack() ?: false,
            view?.canGoForward() ?: false,
            newProgress < 100,
          )
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
          super.onReceivedTitle(view, title)
          val stillLoading = (view?.progress ?: 100) < 100
          onStateChanged(
            tabId,
            view?.url,
            title,
            view?.canGoBack() ?: false,
            view?.canGoForward() ?: false,
            stillLoading,
          )
        }
      }
  }
}

@Composable
fun rememberMultiTabWebViews(
  webViewBridge: WebViewBridge,
  tabs: List<BrowserTabState>,
  desktopMode: Boolean,
  onRegisterTabWebView: (tabId: String, webView: WebView) -> Unit,
  onUnregisterTabWebView: (tabId: String, webView: WebView) -> Unit,
  onScrollHideChanged: (Boolean) -> Unit,
  onLinkLongPressed: (String) -> Unit = {},
  onStateChanged: (tabId: String, url: String?, title: String?, canBack: Boolean, canForward: Boolean, loading: Boolean) -> Unit,
): Map<String, ObservableScrollWebView> {
  val context = LocalContext.current
  val latestScrollCb by rememberUpdatedState(onScrollHideChanged)
  val latestLinkLongPressCb by rememberUpdatedState(onLinkLongPressed)
  val latestStateCb by rememberUpdatedState(onStateChanged)
  val webViews = remember { mutableStateMapOf<String, ObservableScrollWebView>() }

  // Synchronously ensure every open tab has its own WebView with JS bridge before AndroidView mounts,
  // preventing a newly created tab from ever falling back to Tab 1's WebView.
  tabs.forEach { tab ->
    if (tab.id !in webViews) {
      val wv =
        createConfiguredWebView(
          context = context,
          tabId = tab.id,
          desktopMode = tab.isDesktopMode,
          bridgeInterface = webViewBridge.JsBridgeInterface(),
          onScrollHideChanged = { hidden -> latestScrollCb(hidden) },
          onLinkLongPressed = { url -> latestLinkLongPressCb(url) },
          onStateChanged = { id, url, title, canBack, canForward, loading ->
            latestStateCb(id, url, title, canBack, canForward, loading)
          },
        )
      onRegisterTabWebView(tab.id, wv)
      wv.loadUrl(tab.url)
      webViews[tab.id] = wv
    }
  }

  LaunchedEffect(tabs) {
    val activeIds = tabs.map { it.id }.toSet()
    val removedIds = webViews.keys.filter { it !in activeIds }
    removedIds.forEach { oldId ->
      webViews.remove(oldId)?.let { oldWv ->
        webViewBridge.detach(oldWv)
        onUnregisterTabWebView(oldId, oldWv)
        (oldWv.parent as? ViewGroup)?.removeView(oldWv)
        oldWv.stopLoading()
        oldWv.destroy()
      }
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      webViews.forEach { (id, wv) ->
        webViewBridge.detach(wv)
        onUnregisterTabWebView(id, wv)
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.destroy()
      }
      webViews.clear()
    }
  }

  return webViews
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun rememberHelperWebView(
  webViewBridge: WebViewBridge,
  desktopMode: Boolean,
): WebView {
  val context = LocalContext.current
  val helper = remember {
    WebView(context).apply {
      layoutParams = ViewGroup.LayoutParams(1, 1)
      settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        javaScriptCanOpenWindowsAutomatically = false
        loadsImagesAutomatically = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          safeBrowsingEnabled = true
        }
        userAgentString =
          if (desktopMode) MangaConstants.DESKTOP_USER_AGENT else MangaConstants.MOBILE_USER_AGENT
      }
      val cookieManager = CookieManager.getInstance()
      cookieManager.setAcceptCookie(true)
      cookieManager.setAcceptThirdPartyCookies(this, true)
      addJavascriptInterface(webViewBridge.JsBridgeInterface(), "PanelRipBridge")
      webViewClient =
        object : WebViewClient() {
          override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?,
          ): Boolean {
            val scheme = request?.url?.scheme?.lowercase() ?: return true
            return scheme != "http" && scheme != "https"
          }

          override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            webViewBridge.onHelperPageFinished(true)
          }

          override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
          ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
              webViewBridge.onHelperPageFinished(false)
            }
          }

          override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
          ): Boolean {
            AppDiagnostics.record("WARNING", "Helper WebView render process gone")
            webViewBridge.onHelperPageFinished(false)
            return true
          }
        }
      webViewBridge.attachHelper(this)
    }
  }

  DisposableEffect(helper) {
    onDispose {
      webViewBridge.detachHelper(helper)
      helper.destroy()
    }
  }

  return helper
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(
  tabWebViews: Map<String, ObservableScrollWebView>,
  helperWebView: WebView,
  uiState: ScraperUiState,
  bookmarks: List<BrowserBookmark>,
  history: List<BrowserHistoryEntry>,
  isVisible: Boolean,
  onAddressBarChanged: (String) -> Unit,
  onNavigateToAddress: () -> Unit,
  onBack: () -> Unit,
  onForward: () -> Unit,
  onReload: () -> Unit,
  onHomeLogin: () -> Unit,
  onAutofill: () -> Unit,
  onToggleDesktopMode: () -> Unit,
  onToggleHideStatusBar: () -> Unit,
  onToggleAutoHideBrowserBars: () -> Unit,
  onSaveSeriesInfo: () -> Unit,
  onClearCookies: () -> Unit,
  onSelectBrowserTab: (String) -> Unit,
  onNewBrowserTab: () -> Unit,
  onCloseBrowserTab: (String) -> Unit,
  onOpenUrlInTab: (url: String, inNewTab: Boolean) -> Unit,
  onOpenUrlInBackgroundTab: (url: String) -> Unit = {},
  longPressedLinkUrl: String? = null,
  onDismissLinkContextMenu: () -> Unit = {},
  onLinkCopied: (String) -> Unit = {},
  onToggleBookmark: () -> Unit,
  onDeleteBookmark: (String) -> Unit,
  onDeleteHistoryEntry: (Long) -> Unit,
  onClearHistory: () -> Unit,
  onShowBrowserBars: () -> Unit,
  onStartScraping: () -> Unit,
  onTogglePause: () -> Unit,
  onStopScraping: () -> Unit,
  onOpenSettings: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val focusManager = LocalFocusManager.current
  val clipboardManager = LocalClipboardManager.current
  var menuExpanded by remember { mutableStateOf(false) }
  var showTabsDialog by remember { mutableStateOf(false) }
  var showBookmarksDialog by remember { mutableStateOf(false) }
  var showHistoryDialog by remember { mutableStateOf(false) }

  val activeTab =
    remember(uiState.browserTabs, uiState.activeBrowserTabId) {
      uiState.browserTabs.firstOrNull { it.id == uiState.activeBrowserTabId }
        ?: uiState.browserTabs.firstOrNull()
    }
  val activeWebView = activeTab?.let { tabWebViews[it.id] }
  val scrapingWebView = uiState.scrapingTabId?.let { tabWebViews[it] }
  val isActiveTabScraping = uiState.isRunning && uiState.scrapingTabId == activeTab?.id
  val isBookmarked =
    remember(bookmarks, uiState.browserUrl) {
      bookmarks.any { it.url == uiState.browserUrl }
    }

  val barsVisible = !uiState.isBrowserBarsHidden

  LaunchedEffect(activeWebView, scrapingWebView, uiState.isRunning) {
    activeWebView?.keepScreenOn = uiState.isRunning
    scrapingWebView?.keepScreenOn = uiState.isRunning
  }

  LaunchedEffect(activeWebView, uiState.isBrowserBarsHidden) {
    activeWebView?.autoHideEnabled = true
    activeWebView?.isBarsHiddenState = uiState.isBrowserBarsHidden
  }

  LaunchedEffect(isVisible, barsVisible, uiState.activeBrowserTabId, uiState.isRunning, uiState.scrapingTabId, uiState.browserTabs, activeWebView) {
    if (!isVisible || !barsVisible) {
      menuExpanded = false
    }
    if (!isVisible) {
      activeWebView?.clearFocus()
    }
    val tabById = uiState.browserTabs.associateBy { it.id }
    tabWebViews.forEach { (tabId, wv) ->
      val isCurrent = tabId == activeTab?.id
      val isScrapingThis = uiState.isRunning && uiState.scrapingTabId == tabId
      val isLoadingBackground = !isCurrent && (tabById[tabId]?.isLoading == true)
      val shouldRun = (isVisible && isCurrent) || isScrapingThis || isLoadingBackground
      if (shouldRun) {
        if (isCurrent || isScrapingThis) {
          if (wv.visibility != View.VISIBLE) wv.visibility = View.VISIBLE
        }
        wv.onResume()
        if (isScrapingThis) {
          wv.resumeTimers()
        }
      } else {
        wv.onPause()
        if (!isCurrent && wv.visibility != View.GONE) {
          wv.visibility = View.GONE
        }
      }
    }
  }

  BackHandler(enabled = isVisible && uiState.canGoBack) {
    onBack()
  }

  Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    Column(modifier = Modifier.fillMaxSize()) {
      AnimatedVisibility(
        visible = barsVisible,
        enter =
          slideInVertically(tween(240, easing = FastOutSlowInEasing)) { -it } +
            expandVertically(
              animationSpec = tween(240, easing = FastOutSlowInEasing),
              expandFrom = Alignment.Top,
            ) +
            fadeIn(tween(180, easing = FastOutSlowInEasing)),
        exit =
          slideOutVertically(tween(240, easing = FastOutSlowInEasing)) { -it } +
            shrinkVertically(
              animationSpec = tween(240, easing = FastOutSlowInEasing),
              shrinkTowards = Alignment.Top,
            ) +
            fadeOut(tween(160, easing = FastOutSlowInEasing)),
        modifier = Modifier.clipToBounds(),
      ) {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 2.dp,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              IconButton(
                onClick = onBack,
                enabled = uiState.canGoBack,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("browser_back_btn"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                  contentDescription = stringResource(R.string.cd_back),
                )
              }

              // Solid Material URL Field with inline Reload button
              Row(
                modifier =
                  Modifier.weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .border(
                      1.dp,
                      if (isActiveTabScraping) ComicSuccess.copy(alpha = 0.7f)
                      else MaterialTheme.colorScheme.outline,
                      RoundedCornerShape(4.dp),
                    )
                    .padding(start = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                if (isActiveTabScraping) {
                  Icon(
                    imageVector = Icons.Default.Downloading,
                    contentDescription = "Active scraping tab",
                    tint = ComicSuccess,
                    modifier = Modifier.size(14.dp),
                  )
                }
                BasicTextField(
                  value = uiState.addressBarText,
                  onValueChange = onAddressBarChanged,
                  singleLine = true,
                  textStyle =
                    TextStyle(
                      color = MaterialTheme.colorScheme.onSurface,
                      fontFamily = MonoFontFamily,
                      fontSize = 12.sp,
                    ),
                  cursorBrush = SolidColor(ComicYellow),
                  keyboardOptions =
                    KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                  keyboardActions =
                    KeyboardActions(
                      onGo = {
                        focusManager.clearFocus()
                        onNavigateToAddress()
                      }
                    ),
                  modifier = Modifier.weight(1f).testTag("browser_url_input"),
                )
                IconButton(
                  onClick = onReload,
                  modifier =
                    Modifier.size(36.dp)
                      .minimumInteractiveComponentSize()
                      .testTag("browser_reload_btn"),
                ) {
                  Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.cd_reload),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }

              // Tab Count Switcher Button (Tap = Tabs sheet, Long-press = New Tab)
              Box(
                modifier =
                  Modifier.minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(3.dp))
                    .combinedClickable(
                      onClick = { showTabsDialog = true },
                      onLongClick = onNewBrowserTab,
                    )
                    .testTag("browser_tabs_btn")
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
              ) {
                Box(
                  modifier =
                    Modifier.size(24.dp)
                      .clip(RoundedCornerShape(3.dp))
                      .border(1.5.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(3.dp)),
                  contentAlignment = Alignment.Center,
                ) {
                  Text(
                    text = uiState.browserTabs.size.toString(),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                }
              }

              Box {
                IconButton(
                  onClick = { menuExpanded = true },
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("browser_menu_btn"),
                ) {
                  Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "More browser options",
                  )
                }
                DropdownMenu(
                  expanded = menuExpanded,
                  onDismissRequest = { menuExpanded = false },
                ) {
                  DropdownMenuItem(
                    text = {
                      Text(
                        text = if (uiState.isRunning) "Download This Series..." else "Download Series",
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                      )
                    },
                    leadingIcon = {
                      Icon(
                        imageVector = Icons.Default.Downloading,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                      )
                    },
                    onClick = {
                      menuExpanded = false
                      onStartScraping()
                    },
                    modifier = Modifier.testTag("menu_scrape_series_item"),
                  )
                  if (uiState.isRunning) {
                    DropdownMenuItem(
                      text = { Text(if (uiState.isPaused) "Resume Download" else "Pause Download") },
                      leadingIcon = {
                        Icon(
                          imageVector = if (uiState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                          contentDescription = null,
                          tint = ComicAmber,
                        )
                      },
                      onClick = {
                        menuExpanded = false
                        onTogglePause()
                      },
                      modifier = Modifier.testTag("menu_pause_download_item"),
                    )
                    DropdownMenuItem(
                      text = { Text("Stop Download", color = ComicError) },
                      leadingIcon = {
                        Icon(
                          imageVector = Icons.Default.Stop,
                          contentDescription = null,
                          tint = ComicError,
                        )
                      },
                      onClick = {
                        menuExpanded = false
                        onStopScraping()
                      },
                      modifier = Modifier.testTag("menu_stop_download_item"),
                    )
                  }
                  DropdownMenuItem(
                    text = { Text("Autofill Login") },
                    leadingIcon = {
                      Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = ComicAmber,
                      )
                    },
                    onClick = {
                      menuExpanded = false
                      onAutofill()
                    },
                    modifier = Modifier.testTag("menu_autofill_login_item"),
                  )
                  HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                  )
                  DropdownMenuItem(
                    text = { Text("Forward") },
                    enabled = uiState.canGoForward,
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onForward()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("New Tab") },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onNewBrowserTab()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Open Start Page") },
                    leadingIcon = { Icon(Icons.Default.Home, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onHomeLogin()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text(if (isBookmarked) "Remove Bookmark" else "Bookmark Page") },
                    leadingIcon = {
                      Icon(
                        if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        contentDescription = null,
                        tint = if (isBookmarked) ComicYellow else MaterialTheme.colorScheme.onSurface,
                      )
                    },
                    onClick = {
                      menuExpanded = false
                      onToggleBookmark()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Bookmarks (${bookmarks.size})") },
                    leadingIcon = { Icon(Icons.Default.Bookmarks, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      showBookmarksDialog = true
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("History (${history.size})") },
                    leadingIcon = { Icon(Icons.Default.History, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      showHistoryDialog = true
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Save Series Info") },
                    leadingIcon = { Icon(Icons.Default.BookmarkAdd, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onSaveSeriesInfo()
                    },
                  )
                  val activeTabDesktopMode = activeTab?.isDesktopMode ?: uiState.desktopMode
                  DropdownMenuItem(
                    text = {
                      Text(if (activeTabDesktopMode) "Switch to Mobile Site" else "Switch to Desktop Site")
                    },
                    leadingIcon = {
                      Icon(
                        if (activeTabDesktopMode) Icons.Default.Smartphone else Icons.Default.Computer,
                        contentDescription = null,
                      )
                    },
                    onClick = {
                      menuExpanded = false
                      onToggleDesktopMode()
                    },
                    modifier = Modifier.testTag("menu_desktop_mode_item"),
                  )
                  DropdownMenuItem(
                    text = {
                      Text(if (uiState.hideStatusBar) "Show Status Bar" else "Hide Status Bar")
                    },
                    leadingIcon = {
                      Icon(
                        if (uiState.hideStatusBar) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = null,
                      )
                    },
                    onClick = {
                      menuExpanded = false
                      onToggleHideStatusBar()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Clear Cookies") },
                    leadingIcon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onClearCookies()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Settings") },
                    leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onOpenSettings()
                    },
                    modifier = Modifier.testTag("menu_open_settings_item"),
                  )
                }
              }
            }

            if (uiState.isPageLoading) {
              LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = ComicYellow,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
              )
            } else if (uiState.isRunning && uiState.progressTotal > 0) {
              val fraction =
                (uiState.progressCurrent.toFloat() / uiState.progressTotal.coerceAtLeast(1))
                  .coerceIn(0f, 1f)
              Box(
                modifier = Modifier.fillMaxWidth().height(2.5.dp).background(MaterialTheme.colorScheme.surfaceVariant)
              ) {
                Box(
                  modifier =
                    Modifier.fillMaxWidth(fraction)
                      .height(2.5.dp)
                      .background(if (fraction >= 1f) ComicSuccessGradient else ComicBrandGradient)
                )
              }
            } else {
              Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(ComicBrandGradient))
            }
          }
        }
      }

      AnimatedVisibility(visible = uiState.isCloudflareActive) {
        Surface(
          color = ComicAmber.copy(alpha = 0.22f),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Default.Security,
              contentDescription = null,
              tint = ComicAmber,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Cloudflare check detected — complete verification below.",
              style = MaterialTheme.typography.bodySmall,
              color = ComicAmber,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        AndroidView(
          factory = { helperWebView },
          modifier = Modifier.size(1.dp).alpha(0f),
        )
        if (activeWebView != null && activeTab != null) {
          key(activeTab.id, activeWebView) {
            AndroidView(
              factory = {
                (activeWebView.parent as? ViewGroup)?.removeView(activeWebView)
                val keepRunning = isVisible || (uiState.isRunning && uiState.scrapingTabId == activeTab.id)
                activeWebView.visibility = if (keepRunning) View.VISIBLE else View.GONE
                if (keepRunning) activeWebView.onResume() else activeWebView.onPause()
                activeWebView.autoHideEnabled = true
                activeWebView.isBarsHiddenState = uiState.isBrowserBarsHidden
                activeWebView
              },
              update = { wv ->
                val keepRunning = isVisible || (uiState.isRunning && uiState.scrapingTabId == activeTab.id)
                val targetVis = if (keepRunning) View.VISIBLE else View.GONE
                if (wv.visibility != targetVis) wv.visibility = targetVis
                wv.autoHideEnabled = true
                wv.isBarsHiddenState = uiState.isBrowserBarsHidden
              },
              onRelease = { wv ->
                wv.clearFocus()
                (wv.parent as? ViewGroup)?.removeView(wv)
              },
              modifier = Modifier.fillMaxSize(),
            )
          }
        }
      }

      // Bottom scrape & autofill dock moved into the three-dot overflow menu for a clean browsing viewport
    }
  }

  if (showTabsDialog) {
    BrowserTabsDialog(
      tabs = uiState.browserTabs,
      activeTabId = uiState.activeBrowserTabId,
      scrapingTabId = uiState.scrapingTabId,
      onSelectTab = onSelectBrowserTab,
      onNewTab = onNewBrowserTab,
      onCloseTab = onCloseBrowserTab,
      onDismiss = { showTabsDialog = false },
    )
  }

  if (showBookmarksDialog) {
    BrowserBookmarksDialog(
      bookmarks = bookmarks,
      currentUrl = uiState.browserUrl,
      onToggleCurrentBookmark = onToggleBookmark,
      onOpenBookmark = onOpenUrlInTab,
      onDeleteBookmark = onDeleteBookmark,
      onDismiss = { showBookmarksDialog = false },
    )
  }

  if (showHistoryDialog) {
    BrowserHistoryDialog(
      history = history,
      onOpenUrl = onOpenUrlInTab,
      onDeleteEntry = onDeleteHistoryEntry,
      onClearHistory = onClearHistory,
      onDismiss = { showHistoryDialog = false },
    )
  }

  if (!longPressedLinkUrl.isNullOrBlank()) {
    BrowserLinkContextDialog(
      url = longPressedLinkUrl,
      onOpenInNewTab = { onOpenUrlInTab(longPressedLinkUrl, true) },
      onOpenInBackgroundTab = { onOpenUrlInBackgroundTab(longPressedLinkUrl) },
      onCopyLink = {
        clipboardManager.setText(AnnotatedString(longPressedLinkUrl))
        onLinkCopied(longPressedLinkUrl)
      },
      onDismiss = onDismissLinkContextMenu,
    )
  }
}
