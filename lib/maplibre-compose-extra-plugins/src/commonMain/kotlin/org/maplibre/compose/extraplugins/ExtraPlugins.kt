package org.maplibre.compose.extraplugins

import androidx.compose.runtime.Immutable
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.extraplugins.internal.BundledExtraPlugins
import org.maplibre.compose.map.MapPlugin
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * Bundled first-party MapLibre Native plugins from `mln-rs`:
 * - **Expressions:** `org.maplibre.camera-scale`, `org.maplibre.mix-color`, and
 *   `org.maplibre.contrast-color`.
 * - **Projections:** `EPSG:3413` and `EPSG:4326`.
 * - **Layers:** `org.maplibre.ngon`, `org.maplibre.collision-boxes`,
 *   `org.maplibre.tile-boundaries`, `org.maplibre.particle-overlay`, `org.maplibre.gltf`,
 *   `org.maplibre.image-process`, `org.maplibre.starfield`, `org.maplibre.backdrop`, and
 *   `org.maplibre.clip`.
 *
 * Register this plugin on a [org.maplibre.compose.map.MapRuntime] before using any of its layers,
 * expressions, or projections:
 * ```kotlin
 * DefaultMapRuntime.configure {
 *   plugins += ExtraPlugins
 * }
 * ```
 */
@ExperimentalMaplibreComposeApi
@Immutable
public object ExtraPlugins : MapPlugin {
  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    BundledExtraPlugins.install(builder)
  }
}
