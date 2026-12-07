package org.maplibre.compose.location

import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.map.MapRuntime

expect class LocationMapTestResult

internal expect fun runLocationMapTest(
  block: suspend CoroutineScope.() -> Unit,
): LocationMapTestResult

internal expect suspend fun withLocationTestRuntime(
  plugins: List<MapPlugin> = emptyList(),
  block: suspend (MapRuntime) -> Unit,
)
