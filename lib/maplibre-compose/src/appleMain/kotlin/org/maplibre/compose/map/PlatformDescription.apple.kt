package org.maplibre.compose.map

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform

@OptIn(ExperimentalNativeApi::class)
internal actual val platformArchitecture: String
  get() = Platform.cpuArchitecture.name
