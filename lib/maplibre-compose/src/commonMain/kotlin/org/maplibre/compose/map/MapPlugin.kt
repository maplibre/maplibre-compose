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
 *
 * Each platform has a `MapPlugin` function that creates a plugin from a compiled binary packaged
 * with the application. The `org.maplibre.compose.map-plugin` Gradle plugin builds a Rust plugin
 * crate for each of a module's targets and generates a property that calls them.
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
   * A registry is cached only when **every** plugin configured on a runtime reports `isReusable ==
   * true`. Stateless singleton plugins (such as `LocationPuckPlugin`) should return `true` so
   * repeated runtimes with the same reusable plugin list share one native registry instead of
   * re-registering process-lifetime plugin metadata. Defaults to `false` so arbitrary stateful
   * plugin lambdas are never silently cached; if any plugin in a runtime's list returns `false`,
   * that runtime rebuilds a fresh registry (including the reusable plugins and Compose's tile
   * source registration, which retain process-lifetime native type metadata).
   */
  public val isReusable: Boolean
    get() = false
}
