package org.maplibre.compose.resource

import org.maplibre.compose.map.internal.SharedNetworkMonitor
import org.maplibre.compose.map.internal.startPlatformNetworkMonitor
import org.maplibre.nativeffi.setNetworkStatus

/** Controls network connectivity for all MapLibre map runtimes in this process. */
public object MapConnectivity {
  private val monitor = SharedNetworkMonitor(::startPlatformNetworkMonitor, ::setNetworkStatus)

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
    get() = monitor.mode
    set(value) {
      monitor.mode = value
    }

  internal fun acquireMonitor(): AutoCloseable = monitor.acquire()
}
