package org.maplibre.compose.map.internal

import org.maplibre.nativeffi.NetworkStatus

internal actual fun startPlatformNetworkMonitor(onStatus: (NetworkStatus) -> Unit): AutoCloseable =
  if (System.getProperty("os.name").lowercase().contains("mac")) MacosNetworkMonitor(onStatus)
  else AutoCloseable {}
