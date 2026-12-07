package org.maplibre.compose.map.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import org.maplibre.compose.logging.internal.EngineLogBridge
import org.maplibre.nativeffi.NetworkStatus
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.loadWasmModule
import org.maplibre.nativeffi.setNetworkStatus

internal actual val EngineBackgroundDispatcher: CoroutineDispatcher = Dispatchers.Default

internal actual fun normalizeCacheFile(cacheFile: Path?): Path? = cacheFile

internal actual suspend fun createEngineRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
): RuntimeHandle {
  loadWasmModule()
  EngineLogBridge.ensureInstalled()
  // Browsers keep no cache database and send their own User-Agent.
  return RuntimeHandle.create(engineRuntimeOptions(cachePath = "", userAgent = null))
}

internal actual fun acquireNetworkMonitor(): AutoCloseable {
  if (!hasBrowserWindow()) return AutoCloseable {}
  val update: () -> Unit = {
    val online = isBrowserOnline()
    val _ = runCatching {
      setNetworkStatus(if (online) NetworkStatus.ONLINE else NetworkStatus.OFFLINE)
    }
  }
  update()
  addWindowOnlineListener(update)
  return AutoCloseable { removeWindowOnlineListener(update) }
}

internal actual fun createEngineOfflineStorage(
  runtime: EngineRuntime,
  requireRuntimeOpen: () -> Unit,
): AutoCloseable? = null

internal actual fun checkSnapshotterRuntimeAvailable() = Unit

private fun hasBrowserWindow(): Boolean = js("typeof window !== 'undefined'")

private fun isBrowserOnline(): Boolean =
  js("typeof navigator === 'undefined' || navigator.onLine !== false")

private fun addWindowOnlineListener(listener: () -> Unit): Unit =
  js(
    """{
      window.addEventListener('online', listener);
      window.addEventListener('offline', listener);
    }""",
  )

private fun removeWindowOnlineListener(listener: () -> Unit): Unit =
  js(
    """{
      window.removeEventListener('online', listener);
      window.removeEventListener('offline', listener);
    }""",
  )
