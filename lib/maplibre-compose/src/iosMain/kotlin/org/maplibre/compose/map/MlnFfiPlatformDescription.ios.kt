package org.maplibre.compose.map

import platform.UIKit.UIDevice

internal actual val mlnFfiOperatingSystem: String
  get() = UIDevice.currentDevice.systemName
