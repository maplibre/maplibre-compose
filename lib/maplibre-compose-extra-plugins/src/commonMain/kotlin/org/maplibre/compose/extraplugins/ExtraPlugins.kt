package org.maplibre.compose.extraplugins

import androidx.compose.runtime.Immutable
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.extraplugins.internal.BundledExtraPlugins
import org.maplibre.compose.map.MapPlugin
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * Bundled first-party MapLibre Native plugins from `mln-rs`:
 * - **Expressions:** `org.maplibre.mlnrs.plugin.camera-scale`,
 *   `org.maplibre.mlnrs.plugin.mix-color`, and `org.maplibre.mlnrs.plugin.contrast-color`.
 * - **Projections:** `EPSG:3413` and `EPSG:4326`.
 * - **Layers:** `org.maplibre.mlnrs.plugin.ngon`, `org.maplibre.mlnrs.plugin.collision-boxes`,
 *   `org.maplibre.mlnrs.plugin.tile-boundaries`, `org.maplibre.mlnrs.plugin.particle-overlay`,
 *   `org.maplibre.mlnrs.plugin.gltf`, `org.maplibre.mlnrs.plugin.image-process`,
 *   `org.maplibre.mlnrs.plugin.starfield`, `org.maplibre.mlnrs.plugin.backdrop`, and
 *   `org.maplibre.mlnrs.plugin.clip`.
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
