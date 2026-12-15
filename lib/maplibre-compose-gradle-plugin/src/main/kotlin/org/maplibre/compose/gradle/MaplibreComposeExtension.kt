package org.maplibre.compose.gradle

import org.gradle.api.Action

/**
 * Configures the `org.maplibre.compose` Gradle plugin as `maplibreCompose { }`. The plugin changes
 * nothing in a module until one of these blocks turns a feature on.
 *
 * ```kotlin
 * maplibreCompose {
 *   mapPlugin {
 *     packageName = "com.example.map"
 *   }
 * }
 * ```
 */
public abstract class MaplibreComposeExtension internal constructor() {
  /** Creates the options and adds the feature to the module, on the first [mapPlugin] call. */
  internal var enableMapPlugin: (() -> MapPluginOptions)? = null

  private var mapPluginOptions: MapPluginOptions? = null

  /**
   * Builds the MapLibre plugin crate in this module's `plugin` directory for each target the module
   * declares, and packages it with the module. [MapPluginOptions] describes what the build adds.
   *
   * The module must apply a Kotlin Multiplatform, Kotlin/JVM, or Android plugin. The supported
   * targets are the ones MapLibre Compose runs on: Android, the desktop JVM, iOS and macOS on
   * ARM64, and the browser as Kotlin/JS or Kotlin/Wasm.
   */
  public fun mapPlugin(action: Action<in MapPluginOptions>) {
    val options =
      mapPluginOptions
        ?: checkNotNull(enableMapPlugin) { "The org.maplibre.compose plugin is not applied." }()
          .also { mapPluginOptions = it }
    action.execute(options)
  }

  override fun toString(): String =
    "MaplibreComposeExtension(mapPlugin=${if (mapPluginOptions == null) "off" else "on"})"
}
