package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.data.AppDiagnostics

import java.io.File

class PanelRipApplication : Application(), ImageLoaderFactory {

  override fun onCreate() {
    super.onCreate()
    AppDiagnostics.install(this)
    purgeStaleWebViewVariationsSeeds()
  }

  /**
   * Removes stale/unsigned Chromium variations seed placeholder files before WebView initializes
   * so Android System WebView does not trip `variations_seed_loader.cc: Seed missing signature`,
   * while preserving all user cookies, logins, and WebView storage.
   */
  private fun purgeStaleWebViewVariationsSeeds() {
    try {
      val webViewDir = File(applicationInfo.dataDir, "app_webview")
      if (webViewDir.isDirectory) {
        listOf("variations_seed", "variations_seed_new", "variations_stamp").forEach { name ->
          val f = File(webViewDir, name)
          if (f.exists() && f.isFile) {
            f.delete()
          }
        }
      }
    } catch (_: Throwable) {
    }
  }

  override fun newImageLoader(): ImageLoader {
    return ImageLoader.Builder(applicationContext)
      .memoryCache {
        MemoryCache.Builder(applicationContext)
          .maxSizePercent(0.14)
          .build()
      }
      .diskCache {
        DiskCache.Builder()
          .directory(cacheDir.resolve("coil_covers"))
          .maxSizeBytes(50L * 1024L * 1024L)
          .build()
      }
      .allowRgb565(true)
      .respectCacheHeaders(false)
      .crossfade(false)
      .build()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
      try {
        Coil.imageLoader(this).memoryCache?.clear()
      } catch (_: Throwable) {
      }
    }
    AppDiagnostics.notifyMemoryTrim(level)
  }

  override fun onLowMemory() {
    super.onLowMemory()
    try {
      Coil.imageLoader(this).memoryCache?.clear()
    } catch (_: Throwable) {
    }
    AppDiagnostics.notifyMemoryTrim(TRIM_MEMORY_RUNNING_CRITICAL)
  }
}
