package com.example.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

object AppDiagnostics {
  private const val TAG = "PanelRip"
  private const val MAX_MEMORY_EVENTS = 160
  private const val MAX_LOG_FILE_BYTES = 512 * 1024L

  private val dateFormatter =
    ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US) }
  private val lock = Any()
  private val recentEvents = ArrayDeque<String>(MAX_MEMORY_EVENTS)
  private val trimListeners = CopyOnWriteArrayList<(Int) -> Unit>()
  private val ioExecutor =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "DiagnosticsIO").apply { isDaemon = true }
    }

  @Volatile private var appContext: Context? = null
  @Volatile private var installed = false

  private val logsDir: File?
    get() = appContext?.let { File(it.filesDir, "logs").apply { mkdirs() } }

  private val sessionLogFile: File?
    get() = logsDir?.let { File(it, "session.log") }

  private val lastCrashFile: File?
    get() = logsDir?.let { File(it, "last_crash.txt") }

  fun install(context: Context) {
    appContext = context.applicationContext
    if (installed) return
    synchronized(lock) {
      if (installed) return
      val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
      Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        try {
          writeCrashReport(thread, throwable)
        } catch (_: Throwable) {
        }
        previousHandler?.uncaughtException(thread, throwable)
      }
      installed = true
    }
    record("SYSTEM", "App diagnostics initialized (API ${Build.VERSION.SDK_INT}, ${memorySummary()})")
  }

  fun registerMemoryTrimListener(listener: (Int) -> Unit) {
    trimListeners.addIfAbsent(listener)
  }

  fun unregisterMemoryTrimListener(listener: (Int) -> Unit) {
    trimListeners.remove(listener)
  }

  fun notifyMemoryTrim(level: Int) {
    record("MEMORY", "onTrimMemory(level=$level) • ${memorySummary()}")
    trimListeners.forEach { listener ->
      try {
        listener(level)
      } catch (_: Throwable) {
      }
    }
  }

  fun record(level: String, message: String, throwable: Throwable? = null) {
    val stamp = dateFormatter.get()?.format(Date()) ?: ""
    val detail =
      if (throwable != null) {
        val frame = throwable.stackTrace.firstOrNull()?.let { " @ ${it.fileName}:${it.lineNumber}" } ?: ""
        " [${throwable.javaClass.simpleName}: ${throwable.message ?: "no message"}$frame]"
      } else {
        ""
      }
    val line = "[$stamp] [$level] $message$detail"

    try {
      when (level) {
        "ERROR", "CRASH" -> Log.e(TAG, line, throwable)
        "WARNING" -> Log.w(TAG, line)
        else -> Log.d(TAG, line)
      }
    } catch (_: Throwable) {
    }

    val stack =
      if (throwable != null) {
        Log.getStackTraceString(throwable).lineSequence().take(12).joinToString("\n").takeIf { it.isNotBlank() }
      } else {
        null
      }

    synchronized(lock) {
      if (recentEvents.size >= MAX_MEMORY_EVENTS) {
        recentEvents.removeFirst()
      }
      recentEvents.addLast(line)
    }

    try {
      ioExecutor.execute {
        appendLineToSessionFile(line)
        if (stack != null) {
          appendLineToSessionFile(stack)
        }
      }
    } catch (_: Throwable) {
    }
  }

  fun getLastCrashReport(): String? {
    return try {
      val f = lastCrashFile ?: return null
      if (f.exists() && f.length() > 0L) f.readText() else null
    } catch (_: Throwable) {
      null
    }
  }

  fun clearLastCrashReport() {
    try {
      lastCrashFile?.delete()
    } catch (_: Throwable) {
    }
  }

  fun buildFullDiagnosticReport(uiLogsText: String): String {
    val sb = StringBuilder()
    sb.appendLine("=== Comic Hub Diagnostic Report ===")
    sb.appendLine("Time: ${dateFormatter.get()?.format(Date()) ?: ""}")
    sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
    sb.appendLine("Memory: ${memorySummary()}")
    sb.appendLine()

    val crash = getLastCrashReport()
    if (!crash.isNullOrBlank()) {
      sb.appendLine("=== LAST CRASH REPORT ===")
      sb.appendLine(crash.trim())
      sb.appendLine()
    }

    sb.appendLine("=== RECENT DIAGNOSTIC TRACE ===")
    synchronized(lock) {
      if (recentEvents.isEmpty()) {
        sb.appendLine("(none)")
      } else {
        recentEvents.forEach { sb.appendLine(it) }
      }
    }
    sb.appendLine()

    if (uiLogsText.isNotBlank()) {
      sb.appendLine("=== UI ACTIVITY LOG ===")
      sb.appendLine(uiLogsText.trim())
    }
    return sb.toString()
  }

  fun memorySummary(): String {
    val rt = Runtime.getRuntime()
    val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
    val maxMb = rt.maxMemory() / (1024L * 1024L)
    val ctx = appContext
    val lowRam =
      if (ctx != null) {
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
      } else {
        false
      }
    return "heap ${usedMb}MB/${maxMb}MB${if (lowRam) " (lowRam)" else ""}"
  }

  private fun writeCrashReport(thread: Thread, throwable: Throwable) {
    val file = lastCrashFile ?: return
    val sb = StringBuilder()
    sb.appendLine("Crash Time: ${dateFormatter.get()?.format(Date()) ?: ""}")
    sb.appendLine("Thread: ${thread.name}")
    sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
    sb.appendLine("Memory: ${memorySummary()}")
    sb.appendLine()
    sb.appendLine("Exception Stack Trace:")
    sb.appendLine(Log.getStackTraceString(throwable))
    sb.appendLine("Recent Events Before Crash:")
    synchronized(lock) {
      recentEvents.toList().takeLast(50).forEach { sb.appendLine(it) }
    }
    FileOutputStream(file, false).use { fos ->
      fos.write(sb.toString().toByteArray(Charsets.UTF_8))
      fos.flush()
      try {
        fos.fd.sync()
      } catch (_: Throwable) {
      }
    }
  }

  private fun appendLineToSessionFile(text: String) {
    try {
      val file = sessionLogFile ?: return
      if (file.exists() && file.length() > MAX_LOG_FILE_BYTES) {
        val tail = file.readText().takeLast(200_000)
        file.writeText(tail)
      }
      FileOutputStream(file, true).use { fos ->
        fos.write((text + "\n").toByteArray(Charsets.UTF_8))
      }
    } catch (_: Throwable) {
    }
  }
}
