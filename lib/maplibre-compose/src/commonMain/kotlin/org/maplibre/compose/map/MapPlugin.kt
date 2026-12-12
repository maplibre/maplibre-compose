package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * A compiled MapLibre plugin loaded into a [MapRuntime]'s registry before the runtime opens.
 *
 * Plugins register custom layer types, expression functions, projections, or style extensions over
 * the MapLibre Plugin ABI. Supply plugins through [MapRuntimeOptions.Builder.plugins].
 */
@Immutable
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description =
    "Plugin modules implement this interface to register native or WebAssembly plugins.",
)
public fun interface MapPlugin {
  /**
   * Registers this plugin against [builder].
   *
   * Called once per registry build while opening a runtime, on a background thread outside the
   * browser and on the page thread in the browser. Implementations typically load a compiled module
   * through [RegistryBuilderHandle.loadPlugin].
   */
  @DelicateMaplibreComposeApi public suspend fun install(builder: RegistryBuilderHandle)

  /**
   * Whether a registry built with this plugin may be cached and reused across runtimes configured
   * with an equal plugin list.
   *
   * Stateless singleton plugins (such as `LocationPuckPlugin`) should return `true` so repeated
   * runtimes share one native registry instead of re-registering process-lifetime plugin metadata.
   * Defaults to `false` so arbitrary stateful plugin lambdas are never silently cached.
   */
  public val isReusable: Boolean
    get() = false
}
