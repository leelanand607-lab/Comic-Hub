package com.example.service

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.data.AppDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * DataSync foreground service that keeps long series downloads alive while Comic Hub is
 * backgrounded or the screen is off, holding CPU WakeLock + low-latency WifiLock and
 * driving the live progress / Live Alerts notification.
 */
class ScrapeForegroundService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var stateCollectorJob: Job? = null
  private var lockRenewalJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var isForegroundStarted = false
  private var lastNotifyAtMs = 0L
  private var lastSig = ""

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    ScrapeNotificationCoordinator.ensureChannels(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_TOGGLE_PAUSE -> {
        ScrapeNotificationCoordinator.dispatchTogglePause()
        pushNotificationNow(ScrapeNotificationCoordinator.state.value)
        return START_NOT_STICKY
      }
      ACTION_STOP -> {
        ScrapeNotificationCoordinator.dispatchStop()
        val stopping =
          ScrapeNotificationCoordinator.state.value.copy(
            statusText = "Stopping download...",
            isPaused = false,
          )
        pushNotificationNow(stopping)
        return START_NOT_STICKY
      }
      ACTION_FINISH -> {
        stopServiceAndCleanup()
        return START_NOT_STICKY
      }
    }

    val snapshot = ScrapeNotificationCoordinator.state.value
    if (!snapshot.isRunning && intent == null) {
      // Service restarted by system after process death with no active scrape session
      stopSelf()
      return START_NOT_STICKY
    }

    // Ensure startForeground() is always invoked immediately on ACTION_START
    ensureStartedForeground(snapshot)
    acquireLocksIfNeeded()
    startLockRenewalLoop()
    startObservingState()
    return START_STICKY
  }

  private fun ensureStartedForeground(snapshot: ScrapeNotificationSnapshot) {
    val notif = ScrapeNotificationCoordinator.buildProgressNotification(this, snapshot)
    if (!isForegroundStarted) {
      val fgsType =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
          0
        }
      try {
        ServiceCompat.startForeground(
          this,
          ScrapeNotificationCoordinator.NOTIF_LIVE_ID,
          notif,
          fgsType,
        )
        isForegroundStarted = true
        lastNotifyAtMs = System.currentTimeMillis()
        lastSig = signatureOf(snapshot)
        val batteryUnrestricted = isIgnoringBatteryOptimizations(this)
        if (Build.VERSION.SDK_INT >= 36) {
          AppDiagnostics.record(
            "SERVICE",
            "Foreground service started (promotable=${notif.hasPromotableCharacteristics()}, liveAlertsAllowed=${ScrapeNotificationCoordinator.canPostLiveAlerts(this)}, batteryUnrestricted=$batteryUnrestricted)",
          )
        } else {
          AppDiagnostics.record(
            "SERVICE",
            "Foreground service started (dataSync, batteryUnrestricted=$batteryUnrestricted)",
          )
        }
      } catch (t: Throwable) {
        AppDiagnostics.record("ERROR", "startForeground failed", t)
      }
    } else {
      pushNotificationNow(snapshot)
    }
  }

  private fun startLockRenewalLoop() {
    if (lockRenewalJob?.isActive == true) return
    lockRenewalJob =
      serviceScope.launch {
        while (isActive) {
          delay(LOCK_RENEWAL_INTERVAL_MS)
          val snapshot = ScrapeNotificationCoordinator.state.value
          if (snapshot.isRunning && !snapshot.isPaused) {
            renewWakeLock()
            acquireWifiLockIfNeeded()
          }
        }
      }
  }

  private fun startObservingState() {
    if (stateCollectorJob?.isActive == true) return
    stateCollectorJob =
      serviceScope.launch {
        ScrapeNotificationCoordinator.state.collect { snapshot ->
          if (!snapshot.isRunning) {
            stopServiceAndCleanup()
            return@collect
          }
          if (snapshot.isPaused) {
            releaseLocks()
          } else {
            acquireLocksIfNeeded()
          }

          val sig = signatureOf(snapshot)
          val criticalStateChange = sig != lastSig
          val now = System.currentTimeMillis()
          val elapsed = now - lastNotifyAtMs

          if (criticalStateChange || elapsed >= NOTIFY_THROTTLE_MS) {
            pushNotificationNow(snapshot)
          } else {
            val waitMs = (NOTIFY_THROTTLE_MS - elapsed).coerceAtLeast(80L)
            delay(waitMs)
            val latest = ScrapeNotificationCoordinator.state.value
            if (latest.isRunning) {
              pushNotificationNow(latest)
            }
          }
        }
      }
  }

  @SuppressLint("MissingPermission")
  private fun pushNotificationNow(snapshot: ScrapeNotificationSnapshot) {
    val notif = ScrapeNotificationCoordinator.buildProgressNotification(this, snapshot)
    val nm = getSystemService(NotificationManager::class.java)
    nm?.notify(ScrapeNotificationCoordinator.NOTIF_LIVE_ID, notif)
    lastNotifyAtMs = System.currentTimeMillis()
    lastSig = signatureOf(snapshot)
  }

  private fun signatureOf(s: ScrapeNotificationSnapshot): String =
    "${s.isPaused}|${s.cloudflareActive}|${s.series}|${s.chapter}|${s.chaptersDone}|${s.progressTotal > 0}|${s.progressTotal > 0 && s.progressCurrent >= s.progressTotal}"

  private fun acquireLocksIfNeeded() {
    acquireWakeLockIfNeeded()
    acquireWifiLockIfNeeded()
  }

  @SuppressLint("WakelockTimeout")
  private fun acquireWakeLockIfNeeded() {
    try {
      if (wakeLock?.isHeld == true) return
      val pm = getSystemService(PowerManager::class.java) ?: return
      wakeLock =
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ComicHub:ScrapeWakeLock").apply {
          setReferenceCounted(false)
          // Bounded 3-hour safety cap renewed every 30 min while actively downloading
          acquire(WAKELOCK_TIMEOUT_MS)
        }
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Could not acquire scrape WakeLock", t)
    }
  }

  @SuppressLint("WakelockTimeout")
  private fun renewWakeLock() {
    try {
      val wl = wakeLock
      if (wl != null) {
        wl.acquire(WAKELOCK_TIMEOUT_MS)
      } else {
        acquireWakeLockIfNeeded()
      }
    } catch (_: Throwable) {
    }
  }

  private fun acquireWifiLockIfNeeded() {
    try {
      if (wifiLock?.isHeld == true) return
      val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
      @Suppress("DEPRECATION")
      val mode =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
          WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
      wifiLock =
        wm.createWifiLock(mode, "ComicHub:ScrapeWifiLock").apply {
          setReferenceCounted(false)
          acquire()
        }
    } catch (t: Throwable) {
      AppDiagnostics.record("WARNING", "Could not acquire scrape WifiLock", t)
    }
  }

  private fun releaseLocks() {
    try {
      if (wakeLock?.isHeld == true) {
        wakeLock?.release()
      }
    } catch (_: Throwable) {
    }
    try {
      if (wifiLock?.isHeld == true) {
        wifiLock?.release()
      }
    } catch (_: Throwable) {
    }
  }

  private fun stopServiceAndCleanup() {
    stateCollectorJob?.cancel()
    stateCollectorJob = null
    lockRenewalJob?.cancel()
    lockRenewalJob = null
    releaseLocks()
    if (isForegroundStarted) {
      try {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      } catch (_: Throwable) {
      }
      isForegroundStarted = false
    }
    stopSelf()
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    AppDiagnostics.record("WARNING", "dataSync FGS timeout reached; stopping scrape gracefully")
    ScrapeNotificationCoordinator.dispatchStop()
    stopServiceAndCleanup()
    super.onTimeout(startId, fgsType)
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    // Task was explicitly swiped out of Recents, tearing down the WebView
    ScrapeNotificationCoordinator.dispatchStop()
    stopServiceAndCleanup()
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    stateCollectorJob?.cancel()
    lockRenewalJob?.cancel()
    releaseLocks()
    serviceScope.cancel()
    super.onDestroy()
  }

  companion object {
    const val ACTION_START = "com.example.action.SCRAPE_START"
    const val ACTION_TOGGLE_PAUSE = "com.example.action.SCRAPE_TOGGLE_PAUSE"
    const val ACTION_STOP = "com.example.action.SCRAPE_STOP"
    const val ACTION_FINISH = "com.example.action.SCRAPE_FINISH"

    private const val NOTIFY_THROTTLE_MS = 280L
    private const val WAKELOCK_TIMEOUT_MS = 3L * 60L * 60L * 1000L
    private const val LOCK_RENEWAL_INTERVAL_MS = 30L * 60L * 1000L

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
      return try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
      } catch (_: Throwable) {
        true
      }
    }

    fun start(context: Context) {
      val intent =
        Intent(context, ScrapeForegroundService::class.java).apply {
          action = ACTION_START
        }
      try {
        ContextCompat.startForegroundService(context, intent)
      } catch (t: Throwable) {
        AppDiagnostics.record("WARNING", "Could not start ScrapeForegroundService", t)
      }
    }

    fun finish(context: Context) {
      val intent =
        Intent(context, ScrapeForegroundService::class.java).apply {
          action = ACTION_FINISH
        }
      try {
        context.startService(intent)
      } catch (_: Throwable) {
      }
    }
  }
}
