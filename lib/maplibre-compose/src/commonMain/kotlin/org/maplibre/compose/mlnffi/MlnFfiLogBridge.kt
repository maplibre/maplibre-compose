package org.maplibre.compose.mlnffi

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogSource
import org.maplibre.compose.logging.MapLogging
import org.maplibre.nativeffi.LogEvent
import org.maplibre.nativeffi.LogHandler
import org.maplibre.nativeffi.LogSeverity
import org.maplibre.nativeffi.setLogCallback

/**
 * Forwards MapLibre Native's process-global log stream to [MapLogging.logger] through [MapLog].
 *
 * Installed once, when the first native runtime is created; `logSetCallback` loads the native
 * library itself. The callback reads the current logger at each record, so replacing the logger
 * never reinstalls the callback. Records don't also go to the engine's platform logger, so a null
 * logger or a filtered severity stays quiet.
 */
internal object MlnFfiLogBridge {
  private val lock = reentrantLock()
  private var installed = false

  fun ensureInstalled() {
    lock.withLock {
      if (installed) return
      // No platform severities, so the engine's platform logger stays quiet.
      setLogCallback(LogHandler(callback = ::forward))
      installed = true
    }
  }

  private fun forward(
    severity: LogSeverity,
    event: LogEvent,
    code: Long,
    message: String,
  ) {
    MapLog.log(
      level = severity.toMapLogLevel(),
      throwable = null,
      message = { if (code >= 0) "$message (code $code)" else message },
      source = MapLogSource.NativeEngine,
      category = event.categoryName(),
    )
  }
}

private fun LogSeverity.toMapLogLevel(): MapLogLevel =
  when (this) {
    LogSeverity.INFO -> MapLogLevel.Info
    LogSeverity.WARNING -> MapLogLevel.Warning
    LogSeverity.ERROR -> MapLogLevel.Error
    else -> MapLogLevel.Warning
  }

private fun LogEvent.categoryName(): String =
  when (this) {
    LogEvent.GENERAL -> "General"
    LogEvent.SETUP -> "Setup"
    LogEvent.SHADER -> "Shader"
    LogEvent.PARSE_STYLE -> "ParseStyle"
    LogEvent.PARSE_TILE -> "ParseTile"
    LogEvent.RENDER -> "Render"
    LogEvent.STYLE -> "Style"
    LogEvent.DATABASE -> "Database"
    LogEvent.HTTP_REQUEST -> "HttpRequest"
    LogEvent.SPRITE -> "Sprite"
    LogEvent.IMAGE -> "Image"
    LogEvent.GRAPHICS_BACKEND -> "GraphicsBackend"
    LogEvent.JNI -> "Jni"
    LogEvent.ANDROID -> "Android"
    LogEvent.CRASH -> "Crash"
    LogEvent.GLYPH -> "Glyph"
    LogEvent.TIMING -> "Timing"
    else -> "Event$rawValue"
  }
