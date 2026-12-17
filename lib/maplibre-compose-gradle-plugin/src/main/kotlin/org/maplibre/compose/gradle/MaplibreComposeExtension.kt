package org.maplibre.compose.gradle

import org.gradle.api.Action
import org.gradle.api.tasks.Nested
import org.maplibre.compose.gradle.internal.PluginInfo

/**
 * Configures the `org.maplibre.compose` Gradle plugin as `maplibreCompose { }`, and provides
 * version-matched dependency notations for MapLibre Compose libraries and runtimes.
 *
 * ```kotlin
 * plugins {
 *   id("org.maplibre.compose") version "<version>"
 * }
 *
 * kotlin {
 *   sourceSets {
 *     commonMain.dependencies {
 *       implementation(maplibreCompose.core)
 *       implementation(maplibreCompose.location)
 *     }
 *     jvmMain.dependencies {
 *       runtimeOnly(maplibreCompose.desktopRuntime.currentOs)
 *     }
 *   }
 * }
 * ```
 *
 * Applying the plugin configures desktop JVM native access and packaging lazily when a JVM target
 * is present, and registers no build tasks until [mapPlugin] is called.
 */
@MaplibreComposeDsl
public abstract class MaplibreComposeExtension internal constructor() {
  /** The MapLibre Compose release version that this Gradle plugin matches. */
  public val version: String = PluginInfo.Version

  /** The core MapLibre Compose library (`org.maplibre.compose:maplibre-compose`). */
  public val core: String = "${PluginInfo.Group}:maplibre-compose:$version"

  /** The Material 3 controls library (`org.maplibre.compose:maplibre-compose-material3`). */
  public val material3: String = "${PluginInfo.Group}:maplibre-compose-material3:$version"

  /** The Nucleus desktop integration (`org.maplibre.compose:maplibre-compose-nucleus`). */
  public val nucleus: String = "${PluginInfo.Group}:maplibre-compose-nucleus:$version"

  /** The location providers and puck layer (`org.maplibre.compose:location`). */
  public val location: String = "${PluginInfo.Group}:location:$version"

  /**
   * First-party MapLibre Native plugins bundled for Compose
   * (`org.maplibre.compose:maplibre-compose-extra-plugins`).
   */
  public val extraPlugins: String = "${PluginInfo.Group}:maplibre-compose-extra-plugins:$version"

  /** Desktop JVM native runtime artifacts (`org.maplibre.compose:maplibre-compose-runtime-*`). */
  public val desktopRuntime: DesktopRuntimeDependencies = DesktopRuntimeDependencies(version)

  /** Optional Android location runtime artifacts (`org.maplibre.compose:location-runtime-*`). */
  public val locationRuntime: LocationRuntimeDependencies = LocationRuntimeDependencies(version)

  /** Desktop JVM configuration. */
  @get:Nested public abstract val desktop: DesktopOptions

  /** Configures [desktop]. */
  public fun desktop(action: Action<in DesktopOptions>) {
    action.execute(desktop)
  }

  /** Creates the options and adds plugin packaging to the module, on the first [mapPlugin] call. */
  internal var enableMapPlugin: (() -> MapPluginOptions)? = null

  private var mapPluginOptions: MapPluginOptions? = null

  /**
   * Builds this module's MapLibre plugin for each target the module declares, and packages it with
   * the module. [MapPluginOptions] describes what the build adds.
   *
   * The module must apply a Kotlin Multiplatform, Kotlin/JVM, or Android plugin. The supported
   * targets are the ones MapLibre Compose runs on: Android, the desktop JVM, iOS and macOS on
   * ARM64, and the browser as Kotlin/JS or Kotlin/Wasm.
   */
  public fun mapPlugin(action: Action<in MapPluginOptions>) {
    val options =
      mapPluginOptions
        ?: checkNotNull(enableMapPlugin) { NotApplied }().also { mapPluginOptions = it }
    action.execute(options)
  }

  override fun toString(): String {
    val mapPlugin = if (mapPluginOptions == null) "off" else "on"
    return "MaplibreComposeExtension(version=$version, mapPlugin=$mapPlugin)"
  }

  private companion object {
    const val NotApplied = "The org.maplibre.compose plugin is not applied."
  }
}
