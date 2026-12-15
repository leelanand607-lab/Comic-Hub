package com.example.scraper

import com.example.data.StorageManager
import com.example.model.PipelineSlotStatus
import com.example.model.PipelineStage
import java.io.File
import java.util.UUID

/**
 * Isolated panel entry belonging exclusively to a single [ChapterManifest].
 */
data class ManifestPanel(
  val index: Int,
  val kind: String, // "img" or "canvas"
  val resolvedSrc: String,
  val canvasId: String,
  val descrambleSpec: TileDescrambleSpec? = null,
)

/**
 * Immutable, self-contained chapter manifest handed off from Stage 1 (Headless Parser / Look-Ahead
 * Scanner) to Stage 2 (3-Way Parallel Chapter Downloaders). Each chapter owns a unique [chapterId]
 * and isolated [spoolDir] so concurrent chapter downloads can never mix images or metadata.
 */
data class ChapterManifest(
  val chapterId: String = UUID.randomUUID().toString(),
  val chapterKey: String,
  val series: String,
  val chapterName: String,
  val rawTitle: String,
  val chapterNumber: Double?,
  val expectedPanels: Int?,
  val refererUrl: String,
  val userAgent: String,
  val spoolDir: File,
  val startedAtMs: Long,
  val orderedPanels: List<ManifestPanel>,
  val preSpooledFiles: Map<Int, StorageManager.SpooledArchiveFile> = emptyMap(),
  val preDownloadedBytes: Long = 0L,
  val nextChapterUrl: String? = null,
  val scanElapsedMs: Long = 0L,
  val fromHeadlessParser: Boolean = false,
)

/**
 * Thread-safe tracker for the live pipeline slots (Scanning, Preloading, Downloading, Recovering,
 * Packing) with built-in emission throttling so rapid panel progress updates never flood Compose.
 */
class PipelineSlotTracker(
  private val throttleMs: Long = 150L,
  private val onSlotsChanged: (List<PipelineSlotStatus>) -> Unit,
) {
  private val lock = Any()
  private val slots = LinkedHashMap<String, PipelineSlotStatus>()
  private var lastEmitMs = 0L

  fun upsert(
    chapterKey: String,
    seriesName: String,
    chapterName: String,
    stage: PipelineStage,
    progressCurrent: Int,
    progressTotal: Int,
    forceEmit: Boolean = false,
  ) {
    val snapshot: List<PipelineSlotStatus>?
    synchronized(lock) {
      val prev = slots[chapterKey]
      val next =
        PipelineSlotStatus(
          chapterKey = chapterKey,
          seriesName = seriesName,
          chapterName = chapterName,
          stage = stage,
          progressCurrent = progressCurrent,
          progressTotal = progressTotal,
        )
      slots[chapterKey] = next
      val stageChanged = prev == null || prev.stage != stage || prev.chapterName != chapterName
      val now = System.currentTimeMillis()
      if (forceEmit || stageChanged || throttleMs <= 0L || now - lastEmitMs >= throttleMs) {
        lastEmitMs = now
        snapshot = slots.values.toList()
      } else {
        snapshot = null
      }
    }
    if (snapshot != null) {
      onSlotsChanged(snapshot)
    }
  }

  fun remove(chapterKey: String) {
    val snapshot: List<PipelineSlotStatus>?
    synchronized(lock) {
      if (slots.remove(chapterKey) != null) {
        lastEmitMs = System.currentTimeMillis()
        snapshot = slots.values.toList()
      } else {
        snapshot = null
      }
    }
    if (snapshot != null) {
      onSlotsChanged(snapshot)
    }
  }

  fun clear() {
    synchronized(lock) {
      slots.clear()
      lastEmitMs = System.currentTimeMillis()
    }
    onSlotsChanged(emptyList())
  }

  fun snapshot(): List<PipelineSlotStatus> = synchronized(lock) { slots.values.toList() }
}
