package com.example.scraper

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Per-host Adaptive-Concurrency (AIMD) controller plus domain capability memory.
 *
 * - Starts each host at [initialLimit] concurrent requests (default 6), strictly bounded to
 *   [[minLimit], [maxLimit]] (4..8).
 * - Multiplicative decrease: halves the host's concurrency window on HTTP 429, 503, or timeout
 *   bursts (with a short cooldown so an in-flight wave does not double-halve redundantly).
 * - Additive increase: bumps concurrency by +1 after [increaseAfterSuccesses] consecutive clean
 *   responses (default 12), up to [maxLimit].
 * - Also tracks per-host [siteUsesCanvas] hints so WebView fallback workers start with
 *   `blockNetworkImage = false` on canvas-heavy domains and never incur double reloads.
 */
class HostAimdController(
  private val minLimit: Int = DEFAULT_MIN_LIMIT,
  private val initialLimit: Int = DEFAULT_INITIAL_LIMIT,
  private val maxLimit: Int = DEFAULT_MAX_LIMIT,
  private val increaseAfterSuccesses: Int = DEFAULT_INCREASE_AFTER_SUCCESSES,
  private val decreaseCooldownMs: Long = DEFAULT_DECREASE_COOLDOWN_MS,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

  private class HostWindow(initial: Int) {
    val mutex = Mutex()
    var limit: Int = initial
    var inFlight: Int = 0
    var consecutiveSuccesses: Int = 0
    var lastDecreaseMs: Long = 0L
    val waiters = ArrayDeque<CompletableDeferred<Unit>>()
  }

  private val windows = ConcurrentHashMap<String, HostWindow>()
  private val siteUsesCanvas = ConcurrentHashMap<String, Boolean>()

  private fun normalizeHost(host: String): String = host.trim().lowercase(Locale.US)

  private fun windowFor(host: String): HostWindow {
    val key = normalizeHost(host).ifEmpty { "_default" }
    return windows.computeIfAbsent(key) {
      HostWindow(initialLimit.coerceIn(minLimit, maxLimit))
    }
  }

  suspend fun <T> withHostPermit(host: String, block: suspend () -> T): T {
    val win = windowFor(host)
    acquire(win)
    return try {
      block()
    } finally {
      release(win)
    }
  }

  private suspend fun acquire(win: HostWindow) {
    while (true) {
      var waiter: CompletableDeferred<Unit>? = null
      win.mutex.withLock {
        if (win.inFlight < win.limit) {
          win.inFlight++
          return
        }
        waiter = CompletableDeferred()
        win.waiters.addLast(waiter!!)
      }
      try {
        waiter!!.await()
      } catch (ce: CancellationException) {
        win.mutex.withLock {
          win.waiters.remove(waiter)
        }
        throw ce
      }
    }
  }

  private suspend fun release(win: HostWindow) {
    val toWake = mutableListOf<CompletableDeferred<Unit>>()
    win.mutex.withLock {
      if (win.inFlight > 0) win.inFlight--
      while (win.inFlight < win.limit && win.waiters.isNotEmpty()) {
        val next = win.waiters.removeFirst()
        if (!next.isCancelled) {
          toWake.add(next)
          break
        }
      }
    }
    toWake.forEach { it.complete(Unit) }
  }

  suspend fun recordSuccess(host: String): Int {
    val win = windowFor(host)
    val toWake = mutableListOf<CompletableDeferred<Unit>>()
    val updatedLimit =
      win.mutex.withLock {
        win.consecutiveSuccesses++
        if (win.consecutiveSuccesses >= increaseAfterSuccesses && win.limit < maxLimit) {
          win.limit = (win.limit + 1).coerceAtMost(maxLimit)
          win.consecutiveSuccesses = 0
          val spare = (win.limit - win.inFlight).coerceAtLeast(0)
          repeat(spare) {
            while (win.waiters.isNotEmpty()) {
              val w = win.waiters.removeFirst()
              if (!w.isCancelled) {
                toWake.add(w)
                break
              }
            }
          }
        }
        win.limit
      }
    toWake.forEach { it.complete(Unit) }
    return updatedLimit
  }

  /**
   * Records a congestion signal (HTTP 429, HTTP 503, or timeout burst) for [host].
   * Halves the concurrency limit down to [minLimit] once per [decreaseCooldownMs] window.
   */
  suspend fun recordCongestion(host: String): Int {
    val win = windowFor(host)
    val now = clockMs()
    return win.mutex.withLock {
      win.consecutiveSuccesses = 0
      if (now - win.lastDecreaseMs >= decreaseCooldownMs) {
        win.limit = (win.limit / 2).coerceAtLeast(minLimit)
        win.lastDecreaseMs = now
      }
      win.limit
    }
  }

  fun currentLimit(host: String): Int = windowFor(host).limit

  fun markSiteUsesCanvas(host: String, usesCanvas: Boolean = true) {
    val key = normalizeHost(host)
    if (key.isEmpty()) return
    if (usesCanvas) {
      siteUsesCanvas[key] = true
    } else {
      siteUsesCanvas.remove(key)
    }
  }

  fun doesSiteUseCanvas(host: String): Boolean {
    val key = normalizeHost(host)
    if (key.isEmpty()) return false
    return siteUsesCanvas[key] == true
  }

  fun clear() {
    windows.clear()
  }

  fun statsSummary(): String {
    if (windows.isEmpty()) return "none"
    return windows.entries.joinToString(", ") { (host, win) -> "$host=${win.limit}" }
  }

  companion object {
    const val DEFAULT_MIN_LIMIT = 4
    const val DEFAULT_INITIAL_LIMIT = 6
    const val DEFAULT_MAX_LIMIT = 8
    const val DEFAULT_INCREASE_AFTER_SUCCESSES = 12
    const val DEFAULT_DECREASE_COOLDOWN_MS = 1_500L
  }
}
