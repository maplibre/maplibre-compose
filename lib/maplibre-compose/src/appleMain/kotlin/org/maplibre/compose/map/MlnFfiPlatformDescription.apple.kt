package org.maplibre.compose.map

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform

@OptIn(ExperimentalNativeApi::class)
internal actual val mlnFfiArchitecture: String
  get() = Platform.cpuArchitecture.name
