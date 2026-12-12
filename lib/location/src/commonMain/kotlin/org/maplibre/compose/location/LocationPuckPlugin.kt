package org.maplibre.compose.location

import androidx.compose.runtime.Immutable
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.map.MapPlugin
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * MapLibre plugin that registers the `org.maplibre.location-puck` layer type used by
 * [BasicLocationPuckLayer].
 *
 * Register this plugin on a [org.maplibre.compose.map.MapRuntime] before rendering a
 * [BasicLocationPuckLayer]:
 * ```kotlin
 * DefaultMapRuntime.configure {
 *   plugins += LocationPuckPlugin
 * }
 * ```
 */
@Immutable
public object LocationPuckPlugin : MapPlugin {
  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    installLocationPuckPlugin(builder)
  }
}

internal const val LocationPuckEntrySymbol: String = "mln_location_puck_entry"

internal expect suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle)
