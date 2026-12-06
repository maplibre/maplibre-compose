package org.maplibre.compose.map.internal

import platform.UIKit.UIDevice

internal actual val platformOperatingSystem: String
  get() = UIDevice.currentDevice.systemName
