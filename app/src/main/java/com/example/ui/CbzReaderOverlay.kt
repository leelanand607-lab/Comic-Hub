package com.example.ui

import android.graphics.Rect
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.CbzReaderCache
import com.example.data.StorageManager
import com.example.model.DownloadedChapter
import com.example.ui.theme.ComicAmber
import com.example.ui.theme.ComicBrandGradient
import com.example.ui.theme.ComicCrimson
import com.example.ui.theme.ComicInkBg
import com.example.ui.theme.ComicInkSurface
import com.example.ui.theme.ComicPrimaryButtonGradient
import com.example.ui.theme.ComicReaderBottomScrim
import com.example.ui.theme.ComicReaderTopScrim
import com.example.ui.theme.ComicYellow
import com.example.ui.theme.MonoFontFamily
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private data class HighResZoomTile(
  val imageBitmap: ImageBitmap,
  val dstOffset: IntOffset,
  val dstSize: IntSize,
)

/**
 * Low-friction, buttery webtoon fling behavior tuned for tall continuous manhwa strips.
 * Default Android ViewConfiguration scroll friction feels abrupt and sticky on long-strip
 * comic panels; a lighter exponential decay lets gentle flicks glide smoothly across panels.
 */
@Composable
private fun rememberButteryWebtoonFlingBehavior(): FlingBehavior {
  val decaySpec: DecayAnimationSpec<Float> = remember {
    exponentialDecay(
      frictionMultiplier = 0.56f,
      absVelocityThreshold = 0.1f,
    )
  }
  return remember(decaySpec) {
    object : FlingBehavior {
      override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) <= 1f) return initialVelocity
        // Slight velocity glide boost on deliberate flicks for effortless panel-to-panel flow
        val boostedVelocity =
          if (abs(initialVelocity) > 450f) (initialVelocity * 1.12f).coerceIn(-16_000f, 16_000f)
          else initialVelocity
        var velocityLeft = boostedVelocity
        var lastValue = 0f
        val animationState = AnimationState(initialValue = 0f, initialVelocity = boostedVelocity)
        animationState.animateDecay(decaySpec) {
          val delta = value - lastValue
          val consumed = scrollBy(delta)
          lastValue = value
          velocityLeft = this.velocity
          if (abs(delta - consumed) > 1.5f) {
            cancelAnimation()
          }
        }
        return velocityLeft
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CbzReaderOverlay(
  chapter: DownloadedChapter,
  entries: List<String>,
  initialPage: Int,
  hasPrevChapter: Boolean,
  hasNextChapter: Boolean,
  hideStatusBar: Boolean,
  showPanelLabels: Boolean,
  onToggleHideStatusBar: () -> Unit,
  onToggleShowPanelLabels: () -> Unit,
  onPrevChapter: () -> Unit,
  onNextChapter: () -> Unit,
  onPageChanged: (page: Int, total: Int) -> Unit,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
  onClose: () -> Unit,
) {
  BackHandler { onClose() }

  // Keyed on chapter.id so Prev/Next chapter transitions always start with fresh scroll & zoom state
  key(chapter.id) {
    val coroutineScope = rememberCoroutineScope()
    val safeStartIdx =
      remember(chapter.id, entries.size) {
        (initialPage - 1).coerceIn(0, (entries.size - 1).coerceAtLeast(0))
      }
    val prefetchStrategy = remember(chapter.id) { LazyListPrefetchStrategy(nestedPrefetchItemCount = 3) }
    val listState =
      rememberLazyListState(
        initialFirstVisibleItemIndex = safeStartIdx,
        prefetchStrategy = prefetchStrategy,
      )
    var showChrome by remember { mutableStateOf(true) }
    var zoomScale by remember(chapter.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(chapter.id) { mutableStateOf(Offset.Zero) }
    var highResTile by remember(chapter.id) { mutableStateOf<HighResZoomTile?>(null) }

    val currentPageState =
      remember(listState, entries.size) {
        derivedStateOf {
          (listState.firstVisibleItemIndex + 1).coerceIn(1, entries.size.coerceAtLeast(1))
        }
      }

    val latestOnPageChanged by rememberUpdatedState(onPageChanged)

    DisposableEffect(chapter.id, entries.size) {
      onDispose {
        if (entries.isNotEmpty()) {
          latestOnPageChanged(currentPageState.value, entries.size)
        }
        cbzReaderCache.flushChapterAspectRatios(chapter.id)
      }
    }

    // Auto-hide reader HUD on scroll/fling so Slider & counters never recompose mid-transition
    LaunchedEffect(listState) {
      snapshotFlow { listState.isScrollInProgress }
        .distinctUntilChanged()
        .collect { scrolling ->
          if (scrolling && showChrome) {
            showChrome = false
          }
        }
    }

    // Save reading progress only after active scroll/fling settles so DB writes never contend with scroll frames
    LaunchedEffect(chapter.id, entries.size) {
      if (entries.isEmpty()) return@LaunchedEffect
      snapshotFlow { currentPageState.value to listState.isScrollInProgress }
        .distinctUntilChanged()
        .collectLatest { (page, scrolling) ->
          if (scrolling && page < entries.size) return@collectLatest
          if (page < entries.size) {
            delay(550)
          }
          latestOnPageChanged(page, entries.size)
        }
    }

    BoxWithConstraints(
      modifier = Modifier.fillMaxSize().background(Color.Black),
    ) {
      val density = LocalDensity.current
      val viewportW = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
      val viewportH = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
      val targetWidthPx =
        remember(maxWidth, density) {
          with(density) { maxWidth.roundToPx().coerceIn(720, 1080) }
        }

      fun clampPan(offset: Offset, scale: Float): Offset {
        if (scale <= 1.02f) return Offset.Zero
        val maxX = (viewportW * (scale - 1f)) * 0.5f
        val maxY = (viewportH * (scale - 1f)) * 0.5f
        return Offset(
          x = offset.x.coerceIn(-maxX, maxX),
          y = offset.y.coerceIn(-maxY, maxY),
        )
      }

      // Sliding-window prefetch biased by scroll direction — triggers ONLY when visible page indices change
      LaunchedEffect(chapter.id, entries, targetWidthPx) {
        cbzReaderCache.preindexChapterAspectRatios(
          chapterId = chapter.id,
          uriString = chapter.uriString,
          entries = entries,
          anchorIndex = safeStartIdx,
        )
        var prevFirst = -1
        var prevLast = -1
        var lastUp = false
        snapshotFlow {
          val visible = listState.layoutInfo.visibleItemsInfo
          val first = visible.firstOrNull()?.index ?: listState.firstVisibleItemIndex
          val last = visible.lastOrNull()?.index ?: first
          first to last
        }
          .distinctUntilChanged()
          .collect { (first, last) ->
            val dirUp =
              when {
                prevFirst < 0 -> false
                first < prevFirst -> true
                first > prevFirst -> false
                last < prevLast -> true
                last > prevLast -> false
                else -> lastUp
              }
            prevFirst = first
            prevLast = last
            lastUp = dirUp

            cbzReaderCache.updateViewportAndPrefetch(
              chapterId = chapter.id,
              uriString = chapter.uriString,
              entries = entries,
              firstVisibleIndex = first,
              lastVisibleIndex = last,
              targetWidthPx = targetWidthPx,
              storageManager = storageManager,
              preferUp = dirUp,
            )
          }
      }

      // High-res clipped region decoding ONLY when zoomed past 1.5x (never reads listState in root composition!)
      val isDeepZoomed by remember { derivedStateOf { zoomScale > 1.5f } }
      LaunchedEffect(chapter.id, entries, isDeepZoomed) {
        if (!isDeepZoomed || entries.isEmpty()) {
          highResTile = null
          return@LaunchedEffect
        }
        snapshotFlow {
          Triple(zoomScale, panOffset, listState.firstVisibleItemIndex)
        }
          .distinctUntilChanged()
          .collectLatest { (s, pan, _) ->
            highResTile = null
            if (s <= 1.5f) return@collectLatest
            delay(110)

            val visibleItems = listState.layoutInfo.visibleItemsInfo
            if (visibleItems.isEmpty()) return@collectLatest

            val tx = pan.x
            val ty = pan.y
            val listLeft = (-viewportW * 0.5f - tx) / s + viewportW * 0.5f
            val listRight = (viewportW * 0.5f - tx) / s + viewportW * 0.5f
            val listTop = (-viewportH * 0.5f - ty) / s + viewportH * 0.5f
            val listBottom = (viewportH * 0.5f - ty) / s + viewportH * 0.5f
            val listCenterY = (listTop + listBottom) * 0.5f

            val targetItem =
              visibleItems.minByOrNull { item ->
                val mid = item.offset + item.size * 0.5f
                kotlin.math.abs(mid - listCenterY)
              } ?: return@collectLatest

            if (targetItem.index !in entries.indices || targetItem.size <= 0) return@collectLatest

            val itemTop = targetItem.offset.toFloat()
            val itemBottom = (targetItem.offset + targetItem.size).toFloat()
            val cropLeft = max(0f, listLeft)
            val cropRight = min(viewportW, listRight)
            val cropTop = max(itemTop, listTop)
            val cropBottom = min(itemBottom, listBottom)
            if (cropRight <= cropLeft + 8f || cropBottom <= cropTop + 8f) return@collectLatest

            val normRect =
              RectF(
                (cropLeft / viewportW).coerceIn(0f, 1f),
                ((cropTop - itemTop) / targetItem.size.toFloat()).coerceIn(0f, 1f),
                (cropRight / viewportW).coerceIn(0f, 1f),
                ((cropBottom - itemTop) / targetItem.size.toFloat()).coerceIn(0f, 1f),
              )
            val dstLeftPx = ((cropLeft - viewportW * 0.5f) * s + viewportW * 0.5f + tx).roundToInt()
            val dstTopPx = ((cropTop - viewportH * 0.5f) * s + viewportH * 0.5f + ty).roundToInt()
            val dstRightPx = ((cropRight - viewportW * 0.5f) * s + viewportW * 0.5f + tx).roundToInt()
            val dstBottomPx = ((cropBottom - viewportH * 0.5f) * s + viewportH * 0.5f + ty).roundToInt()
            val dstW = (dstRightPx - dstLeftPx).coerceAtLeast(1)
            val dstH = (dstBottomPx - dstTopPx).coerceAtLeast(1)

            val tileBmp =
              cbzReaderCache.decodeZoomTile(
                chapterId = chapter.id,
                uriString = chapter.uriString,
                entryName = entries[targetItem.index],
                normalizedRect = normRect,
                targetTileWidthPx = dstW,
                targetTileHeightPx = dstH,
                storageManager = storageManager,
              )
            if (tileBmp != null && zoomScale > 1.5f) {
              highResTile =
                HighResZoomTile(
                  imageBitmap = tileBmp,
                  dstOffset = IntOffset(dstLeftPx, dstTopPx),
                  dstSize = IntSize(dstW, dstH),
                )
            }
          }
      }

      val flingBehavior = rememberButteryWebtoonFlingBehavior()

      Box(
        modifier =
          Modifier.fillMaxSize()
            .pointerInput(chapter.id) {
              detectTapGestures(
                onTap = { showChrome = !showChrome },
                onDoubleTap = { tap ->
                  highResTile = null
                  if (zoomScale > 1.15f) {
                    val startScale = zoomScale
                    val startPan = panOffset
                    coroutineScope.launch {
                      Animatable(0f).animateTo(1f, spring(stiffness = 520f, dampingRatio = 0.88f)) {
                        val t = value
                        zoomScale = startScale + (1f - startScale) * t
                        panOffset = Offset(startPan.x * (1f - t), startPan.y * (1f - t))
                      }
                      zoomScale = 1f
                      panOffset = Offset.Zero
                    }
                  } else {
                    val targetScale = 2.15f
                    val targetPan =
                      clampPan(
                        Offset(
                          x = (viewportW * 0.5f - tap.x) * (targetScale - 1f),
                          y = (viewportH * 0.5f - tap.y) * (targetScale - 1f),
                        ),
                        targetScale,
                      )
                    val startScale = zoomScale
                    val startPan = panOffset
                    coroutineScope.launch {
                      Animatable(0f).animateTo(1f, spring(stiffness = 520f, dampingRatio = 0.88f)) {
                        val t = value
                        zoomScale = startScale + (targetScale - startScale) * t
                        panOffset =
                          Offset(
                            startPan.x + (targetPan.x - startPan.x) * t,
                            startPan.y + (targetPan.y - startPan.y) * t,
                          )
                      }
                    }
                  }
                },
              )
            }
            .pointerInput(chapter.id) {
              awaitEachGesture {
                do {
                  val event = awaitPointerEvent()
                  val changes = event.changes
                  var pressedCount = 0
                  for (i in changes.indices) {
                    if (changes[i].pressed) pressedCount++
                  }
                  if (pressedCount >= 2) {
                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()
                    val newScale = (zoomScale * zoomChange).coerceIn(1f, 4f)
                    if (newScale != zoomScale || panChange != Offset.Zero) {
                      highResTile = null
                      zoomScale = newScale
                      panOffset = clampPan(panOffset + panChange, newScale)
                    }
                    for (i in changes.indices) changes[i].consume()
                  } else if (pressedCount == 1 && zoomScale > 1.02f) {
                    val panChange = event.calculatePan()
                    if (panChange != Offset.Zero) {
                      highResTile = null
                      val desired = panOffset + panChange
                      val clamped = clampPan(desired, zoomScale)
                      // Smoothly pass any remaining vertical drag past the zoomed viewport edge into the LazyColumn
                      val overflowY = desired.y - clamped.y
                      if (abs(overflowY) > 0.5f) {
                        listState.dispatchRawDelta(-overflowY / zoomScale)
                      }
                      panOffset = clamped
                      for (i in changes.indices) {
                        if (changes[i].positionChanged()) changes[i].consume()
                      }
                    }
                  }
                } while (pressedCount > 0)
              }
            },
      ) {
        ReaderPageList(
          chapter = chapter,
          entries = entries,
          listState = listState,
          flingBehavior = flingBehavior,
          targetWidthPx = targetWidthPx,
          showPanelLabels = showPanelLabels,
          userScrollEnabled = zoomScale <= 1.02f,
          hasPrevChapter = hasPrevChapter,
          hasNextChapter = hasNextChapter,
          onPrevChapter = onPrevChapter,
          onNextChapter = onNextChapter,
          onClose = onClose,
          storageManager = storageManager,
          cbzReaderCache = cbzReaderCache,
          modifier =
            Modifier.fillMaxSize().graphicsLayer {
              scaleX = zoomScale
              scaleY = zoomScale
              translationX = panOffset.x
              translationY = panOffset.y
            },
        )

        val activeTile = highResTile
        if (activeTile != null && zoomScale > 1.5f) {
          Canvas(modifier = Modifier.fillMaxSize()) {
            drawImage(
              image = activeTile.imageBitmap,
              dstOffset = activeTile.dstOffset,
              dstSize = activeTile.dstSize,
              filterQuality = FilterQuality.Medium,
            )
          }
        }
      }

      ReaderTopChrome(
        visible = showChrome,
        chapter = chapter,
        totalPages = entries.size,
        hideStatusBar = hideStatusBar,
        currentPageProvider = { currentPageState.value },
        onToggleHideStatusBar = onToggleHideStatusBar,
        onClose = onClose,
        modifier = Modifier.align(Alignment.TopCenter),
      )

      ReaderBottomChrome(
        visible = showChrome && entries.isNotEmpty(),
        totalPages = entries.size,
        hasPrevChapter = hasPrevChapter,
        hasNextChapter = hasNextChapter,
        showPanelLabels = showPanelLabels,
        onToggleShowPanelLabels = onToggleShowPanelLabels,
        currentPageProvider = { currentPageState.value },
        onSeekPage = { targetIdx ->
          zoomScale = 1f
          panOffset = Offset.Zero
          highResTile = null
          coroutineScope.launch { listState.scrollToItem(targetIdx) }
        },
        onPrevChapter = onPrevChapter,
        onNextChapter = onNextChapter,
        modifier = Modifier.align(Alignment.BottomCenter),
      )
    }
  }
}

@Composable
private fun ReaderPageList(
  chapter: DownloadedChapter,
  entries: List<String>,
  listState: LazyListState,
  flingBehavior: FlingBehavior,
  targetWidthPx: Int,
  showPanelLabels: Boolean,
  userScrollEnabled: Boolean,
  hasPrevChapter: Boolean,
  hasNextChapter: Boolean,
  onPrevChapter: () -> Unit,
  onNextChapter: () -> Unit,
  onClose: () -> Unit,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
  modifier: Modifier = Modifier,
) {
  LazyColumn(
    state = listState,
    flingBehavior = flingBehavior,
    userScrollEnabled = userScrollEnabled,
    modifier = modifier,
  ) {
    itemsIndexed(
      items = entries,
      key = { _, name -> "${chapter.id}::$name" },
      contentType = { _, _ -> "cbz_page" },
    ) { index, entryName ->
      CbzPageImage(
        chapterId = chapter.id,
        uriString = chapter.uriString,
        entryName = entryName,
        pageNumber = index + 1,
        totalPages = entries.size,
        targetWidthPx = targetWidthPx,
        showPanelLabels = showPanelLabels,
        storageManager = storageManager,
        cbzReaderCache = cbzReaderCache,
      )
    }

    item(key = "${chapter.id}_footer", contentType = "footer") {
      Surface(
        color = ComicInkSurface,
        modifier =
          Modifier.fillMaxWidth()
            .padding(20.dp)
            .border(
              1.dp,
              Brush.horizontalGradient(listOf(ComicCrimson.copy(alpha = 0.5f), ComicAmber.copy(alpha = 0.45f))),
              RoundedCornerShape(4.dp),
            ),
        shape = RoundedCornerShape(4.dp),
      ) {
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .background(
                Brush.verticalGradient(
                  listOf(ComicCrimson.copy(alpha = 0.14f), ComicInkBg.copy(alpha = 0.65f))
                )
              )
        ) {
          Box(modifier = Modifier.fillMaxWidth().height(3.dp).background(ComicBrandGradient))
          Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = "Finished ${chapter.chapterName}",
              style = MaterialTheme.typography.titleMedium,
              color = Color.White,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              if (hasPrevChapter) {
                OutlinedButton(
                  onClick = onPrevChapter,
                  modifier = Modifier.weight(1f).height(48.dp),
                ) {
                  Text("Prev Chapter")
                }
              }
              if (hasNextChapter) {
                Button(
                  onClick = onNextChapter,
                  colors =
                    ButtonDefaults.buttonColors(
                      containerColor = Color.Transparent,
                      contentColor = Color.White,
                    ),
                  contentPadding = PaddingValues(horizontal = 12.dp),
                  modifier =
                    Modifier.weight(1f)
                      .height(48.dp)
                      .clip(RoundedCornerShape(4.dp))
                      .background(ComicPrimaryButtonGradient)
                      .testTag("reader_next_chapter_btn"),
                ) {
                  Text("Next Chapter", fontWeight = FontWeight.Bold)
                  Spacer(modifier = Modifier.width(6.dp))
                  Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                }
              } else {
                OutlinedButton(
                  onClick = onClose,
                  modifier = Modifier.weight(1f).height(48.dp),
                ) {
                  Text("Back to Series")
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ReaderTopChrome(
  visible: Boolean,
  chapter: DownloadedChapter,
  totalPages: Int,
  hideStatusBar: Boolean,
  currentPageProvider: () -> Int,
  onToggleHideStatusBar: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier,
  ) {
    Surface(
      color = Color.Transparent,
      modifier = Modifier.fillMaxWidth().background(ComicReaderTopScrim),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        val topModifier =
          if (hideStatusBar) Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)
          else Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp)

        Row(
          modifier = topModifier,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onClose,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("reader_close_btn"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Close reader",
              tint = Color.White,
            )
          }
          Spacer(modifier = Modifier.width(6.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = chapter.seriesName,
              style = MaterialTheme.typography.labelSmall,
              color = ComicYellow,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = chapter.chapterName,
              style = MaterialTheme.typography.titleMedium,
              color = Color.White,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          ReaderPageCounterText(
            currentPageProvider = currentPageProvider,
            totalPages = totalPages,
          )
          IconButton(
            onClick = onToggleHideStatusBar,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("reader_statusbar_toggle"),
          ) {
            Icon(
              imageVector =
                if (hideStatusBar) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
              contentDescription =
                if (hideStatusBar) "Show system status bar" else "Hide system status bar",
              tint = if (hideStatusBar) ComicYellow else Color.White,
            )
          }
        }
        Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(ComicBrandGradient))
      }
    }
  }
}

@Composable
private fun ReaderPageCounterText(
  currentPageProvider: () -> Int,
  totalPages: Int,
) {
  Text(
    text = "${currentPageProvider()} / $totalPages",
    style = MaterialTheme.typography.labelSmall,
    fontFamily = MonoFontFamily,
    color = Color.White,
    modifier = Modifier.padding(horizontal = 8.dp),
  )
}

@Composable
private fun ReaderBottomChrome(
  visible: Boolean,
  totalPages: Int,
  hasPrevChapter: Boolean,
  hasNextChapter: Boolean,
  showPanelLabels: Boolean,
  onToggleShowPanelLabels: () -> Unit,
  currentPageProvider: () -> Int,
  onSeekPage: (Int) -> Unit,
  onPrevChapter: () -> Unit,
  onNextChapter: () -> Unit,
  modifier: Modifier = Modifier,
) {
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier,
  ) {
    Surface(
      color = Color.Transparent,
      modifier = Modifier.fillMaxWidth().background(ComicReaderBottomScrim),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(ComicBrandGradient))
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .navigationBarsPadding()
              .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable(role = Role.Checkbox, onClick = onToggleShowPanelLabels)
                .padding(horizontal = 4.dp)
                .testTag("reader_label_panels_checkbox"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(
                checked = showPanelLabels,
                onCheckedChange = null,
                colors =
                  CheckboxDefaults.colors(
                    checkedColor = ComicYellow,
                    checkmarkColor = Color.Black,
                    uncheckedColor = Color.White.copy(alpha = 0.72f),
                  ),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "Label panels",
                style = MaterialTheme.typography.labelLarge,
                color = if (showPanelLabels) ComicYellow else Color.White,
              )
            }
            ReaderPageCounterText(
              currentPageProvider = currentPageProvider,
              totalPages = totalPages,
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(
              onClick = onPrevChapter,
              enabled = hasPrevChapter,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("reader_prev_btn"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Previous chapter",
                tint = if (hasPrevChapter) Color.White else Color.Gray,
              )
            }

            ReaderPageSlider(
              totalPages = totalPages,
              currentPageProvider = currentPageProvider,
              onSeekPage = onSeekPage,
              modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            )

            IconButton(
              onClick = onNextChapter,
              enabled = hasNextChapter,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("reader_next_btn"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Next chapter",
                tint = if (hasNextChapter) Color.White else Color.Gray,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ReaderPageSlider(
  totalPages: Int,
  currentPageProvider: () -> Int,
  onSeekPage: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  Slider(
    value = currentPageProvider().toFloat(),
    onValueChange = { target ->
      val idx = (target.toInt() - 1).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
      onSeekPage(idx)
    },
    valueRange = 1f..totalPages.coerceAtLeast(1).toFloat(),
    colors =
      SliderDefaults.colors(
        thumbColor = ComicYellow,
        activeTrackColor = ComicCrimson,
        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
      ),
    modifier = modifier,
  )
}

@Composable
private fun CbzPageImage(
  chapterId: String,
  uriString: String,
  entryName: String,
  pageNumber: Int,
  totalPages: Int,
  targetWidthPx: Int,
  showPanelLabels: Boolean,
  storageManager: StorageManager,
  cbzReaderCache: CbzReaderCache,
) {
  DisposableEffect(chapterId, entryName) {
    cbzReaderCache.markPageAttached(chapterId, entryName)
    onDispose {
      cbzReaderCache.markPageDetached(chapterId, entryName)
    }
  }

  val initialPage =
    remember(chapterId, entryName) { cbzReaderCache.getCachedPage(chapterId, entryName) }
  var pageState by remember(chapterId, entryName) { mutableStateOf(initialPage) }
  var knownRatio by
    remember(chapterId, entryName) {
      mutableStateOf(
        cbzReaderCache.getCachedAspectRatio(chapterId, entryName) ?: initialPage?.aspectRatio
      )
    }

  val livePage = pageState?.takeUnless { it.isRecycled }
  val loadedFromCacheInitially = initialPage != null && !initialPage.isRecycled
  val clipRect = remember { Rect() }

  if (livePage == null) {
    LaunchedEffect(chapterId, entryName, targetWidthPx) {
      val loaded =
        cbzReaderCache.loadPage(
          chapterId = chapterId,
          uriString = uriString,
          entryName = entryName,
          targetWidthPx = targetWidthPx,
          storageManager = storageManager,
        )
      if (loaded != null) {
        knownRatio = loaded.aspectRatio
      }
      pageState = loaded
    }
  }

  if (knownRatio == null) {
    LaunchedEffect(chapterId, entryName) {
      cbzReaderCache.ratioVersion.first {
        val discovered = cbzReaderCache.getCachedAspectRatio(chapterId, entryName)
        if (discovered != null) {
          knownRatio = discovered
          true
        } else {
          false
        }
      }
    }
  }

  // Always prefer the actual decoded bitmap's aspect ratio over any cached estimate to guarantee zero stretching
  val lockedRatio = livePage?.aspectRatio ?: knownRatio
  val containerModifier =
    if (lockedRatio != null) {
      Modifier.fillMaxWidth().aspectRatio(lockedRatio)
    } else {
      Modifier.fillMaxWidth().aspectRatio(0.48f)
    }

  Box(
    modifier =
      containerModifier
        .background(ComicInkBg)
        .semantics { contentDescription = "Webtoon page $pageNumber" }
  ) {
    if (livePage == null) {
      DelayedPagePlaceholder(chapterId = chapterId, entryName = entryName)
    } else {
      // Zero-fade, clip-culled slice drawing: uploads ONLY slices intersecting the viewport (+320px margin)
      // so entering a tall 12,000px webtoon strip never triggers a multi-texture GPU upload hitch
      Box(
        modifier =
          Modifier.fillMaxSize().drawBehind {
            val targetW = size.width.roundToInt().coerceAtLeast(1)
            val targetTotalH = size.height.roundToInt().coerceAtLeast(1)
            val slices = livePage.slices
            if (slices.size == 1) {
              drawImage(
                image = slices[0].imageBitmap,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(targetW, targetTotalH),
                filterQuality = FilterQuality.Low,
              )
            } else {
              val hasClip = drawContext.canvas.nativeCanvas.getClipBounds(clipRect) && !clipRect.isEmpty
              val visTop = if (hasClip) clipRect.top - 320 else Int.MIN_VALUE
              val visBottom = if (hasClip) clipRect.bottom + 320 else Int.MAX_VALUE
              var totalSrcH = 0
              for (i in slices.indices) {
                totalSrcH += slices[i].bitmap.height
              }
              if (totalSrcH <= 0) totalSrcH = 1
              var srcY = 0
              for (i in slices.indices) {
                val slice = slices[i]
                val dstTop = (srcY.toLong() * targetTotalH / totalSrcH).toInt()
                val nextSrcY = srcY + slice.bitmap.height
                val dstBottom =
                  if (i == slices.lastIndex) targetTotalH
                  else (nextSrcY.toLong() * targetTotalH / totalSrcH).toInt()
                if (dstBottom >= visTop && dstTop <= visBottom) {
                  val dstH = (dstBottom - dstTop).coerceAtLeast(1)
                  drawImage(
                    image = slice.imageBitmap,
                    dstOffset = IntOffset(0, dstTop),
                    dstSize = IntSize(targetW, dstH),
                    filterQuality = FilterQuality.Low,
                  )
                }
                srcY = nextSrcY
              }
            }
          }
      )
    }

    if (showPanelLabels) {
      val shortName = entryName.substringAfterLast('/').substringAfterLast('\\')
      val totalPxW = livePage?.slices?.firstOrNull()?.bitmap?.width ?: 0
      val totalPxH = livePage?.slices?.sumOf { it.bitmap.height } ?: 0
      val dimText =
        if (totalPxW > 0 && totalPxH > 0) "${totalPxW}×${totalPxH}"
        else lockedRatio?.let { String.format(Locale.US, "ratio %.2f", it) } ?: "ratio 0.48 (est)"
      val sliceText =
        if (livePage != null) "${livePage.slices.size} slice(s)"
        else "loading"
      val cacheTag =
        when {
          loadedFromCacheInitially -> "RAM hit"
          livePage != null -> "decoded"
          else -> "pending"
        }

      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(2.dp)
            .align(Alignment.TopCenter)
            .background(ComicYellow)
      )
      Surface(
        color = Color.Black.copy(alpha = 0.82f),
        shape = RoundedCornerShape(2.dp),
        border = BorderStroke(1.dp, ComicYellow.copy(alpha = 0.85f)),
        modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
      ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
          Text(
            text = "PANEL $pageNumber / $totalPages • $shortName",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = ComicYellow,
          )
          Text(
            text = "$dimText • $sliceText • $cacheTag",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = MonoFontFamily,
            color = Color.White,
          )
        }
      }

      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(2.dp)
            .align(Alignment.BottomCenter)
            .background(ComicCrimson)
      )
      Surface(
        color = Color.Black.copy(alpha = 0.78f),
        shape = RoundedCornerShape(2.dp),
        border = BorderStroke(1.dp, ComicCrimson.copy(alpha = 0.85f)),
        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
      ) {
        Text(
          text = "▼ END PANEL $pageNumber",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = MonoFontFamily,
          color = Color.White,
          modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
      }
    }
  }
}

@Composable
private fun DelayedPagePlaceholder(
  chapterId: String,
  entryName: String,
) {
  var showSpinner by remember(chapterId, entryName) { mutableStateOf(false) }
  LaunchedEffect(chapterId, entryName) {
    delay(180)
    showSpinner = true
  }
  Box(
    modifier = Modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    if (showSpinner) {
      CircularProgressIndicator(
        color = ComicYellow,
        modifier = Modifier.size(28.dp),
        strokeWidth = 2.5.dp,
      )
    }
  }
}
