package org.maplibre.compose.extraplugins

import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.map.MapRuntime

expect class ExtraPluginsMapTestResult

internal expect fun runExtraPluginsMapTest(
  block: suspend CoroutineScope.() -> Unit,
): ExtraPluginsMapTestResult

internal expect suspend fun withExtraPluginsTestRuntime(
  plugins: List<MapPlugin> = emptyList(),
  block: suspend (MapRuntime) -> Unit,
)
