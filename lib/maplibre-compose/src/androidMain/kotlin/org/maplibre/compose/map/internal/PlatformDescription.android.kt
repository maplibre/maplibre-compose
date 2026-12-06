package org.maplibre.compose.map.internal

import android.os.Build

internal actual val platformOperatingSystem: String = "Android ${Build.VERSION.SDK_INT}"

internal actual val platformArchitecture: String
  get() = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
