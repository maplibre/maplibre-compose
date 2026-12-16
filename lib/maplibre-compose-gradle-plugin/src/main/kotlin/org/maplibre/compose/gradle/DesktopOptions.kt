package org.maplibre.compose.gradle

import org.gradle.api.provider.Property

/**
 * Desktop JVM configuration for a module that uses MapLibre Compose. Configure in
 * [MaplibreComposeExtension.desktop].
 */
@MaplibreComposeDsl
public abstract class DesktopOptions internal constructor() {
  /**
   * Whether the plugin passes `--enable-native-access=ALL-UNNAMED` to JVM execution tasks in this
   * module: JVM test tasks, `JavaExec` tasks (including `run` and Compose Hot Reload),
   * `application` plugin start scripts, and Compose Desktop packaging tasks (`jpackage`) when the
   * Compose Multiplatform plugin is applied.
   *
   * MapLibre Native FFI calls native code through Java's foreign function API, which requires
   * native access. Defaults to `true`.
   */
  public abstract val enableNativeAccess: Property<Boolean>
}
