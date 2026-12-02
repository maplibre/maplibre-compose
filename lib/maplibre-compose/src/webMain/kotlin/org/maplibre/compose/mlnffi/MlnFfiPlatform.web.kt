package org.maplibre.compose.mlnffi

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import org.maplibre.compose.logging.MapLog
import org.maplibre.nativeffi.NetworkStatus
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.loadWasmModule
import org.maplibre.nativeffi.setNetworkStatus

/** Single-threaded browser lock: JS and Wasm run on one thread, so mutual exclusion is a no-op. */
internal actual class MlnFfiLock actual constructor() {
  actual fun lock() = Unit

  actual fun unlock() = Unit
}

internal actual fun currentMlnFfiThreadName(): String = "browser-main"

internal actual val MlnFfiBackgroundDispatcher: CoroutineDispatcher = Dispatchers.Default

internal actual suspend fun createMlnFfiRuntimeHandle(
  cacheFile: Path?,
  userAgent: String?,
  getLogger: () -> MapLog?,
): RuntimeHandle {
  loadWasmModule()
  MlnFfiLogBridge.ensureInstalled()
  // Browsers keep no cache database and send their own User-Agent.
  return RuntimeHandle.create(mlnFfiRuntimeOptions(cachePath = "", userAgent = null))
}

internal actual fun acquireMlnFfiNetworkMonitor(): AutoCloseable {
  if (!hasBrowserWindow()) return AutoCloseable {}
  val update: () -> Unit = {
    val online = isBrowserOnline()
    runCatching {
      setNetworkStatus(if (online) NetworkStatus.ONLINE else NetworkStatus.OFFLINE)
    }
  }
  update()
  addWindowOnlineListener(update)
  return AutoCloseable { removeWindowOnlineListener(update) }
}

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
