package org.maplibre.compose.network

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import org.maplibre.nativeffi.NetworkMode
import org.maplibre.nativeffi.setNetworkMode

/** Controls network connectivity for all MapLibre map runtimes in this process. */
public object MapConnectivity {
  private val lock = reentrantLock()
  private var currentMode: ConnectivityMode = ConnectivityMode.Automatic
  private var engineReady = false

  /**
   * Connectivity mode for maps, snapshots, and offline downloads.
   *
   * Defaults to [ConnectivityMode.Automatic]. May be changed from any thread, before or after
   * creating a runtime, and persists after runtimes close.
   *
   * Existing network requests may finish. Application [MapResourceProvider] implementations control
   * their own networking.
   */
  public var mode: ConnectivityMode
    get() = lock.withLock { currentMode }
    set(value) {
      val networkMode = value.toNetworkMode()
      lock.withLock {
        currentMode = value
        if (engineReady) setNetworkMode(networkMode)
      }
    }

  /**
   * Applies the configured mode once the native or browser FFI library has loaded.
   *
   * Setting [mode] before the first runtime starts stores it here without eagerly loading native
   * libraries or calling into an unloaded browser Wasm module.
   */
  internal fun syncToEngine() {
    lock.withLock {
      engineReady = true
      setNetworkMode(currentMode.toNetworkMode())
    }
  }
}

internal fun ConnectivityMode.toNetworkMode(): NetworkMode =
  when (this) {
    ConnectivityMode.Automatic -> NetworkMode.AUTOMATIC
    ConnectivityMode.ForceOnline -> NetworkMode.ONLINE
    ConnectivityMode.ForceOffline -> NetworkMode.OFFLINE
    UnspecifiedConnectivityMode ->
      throw IllegalArgumentException("Unsupported connectivity mode: $this")
  }
