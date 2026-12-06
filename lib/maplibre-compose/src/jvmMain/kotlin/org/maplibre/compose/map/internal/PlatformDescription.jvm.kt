package org.maplibre.compose.map.internal

internal actual val platformOperatingSystem: String
  get() = System.getProperty("os.name") ?: "unknown"

internal actual val platformArchitecture: String
  get() = System.getProperty("os.arch") ?: "unknown"
