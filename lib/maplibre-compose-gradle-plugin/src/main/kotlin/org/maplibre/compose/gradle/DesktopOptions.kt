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
   * `application` plugin start scripts, and Compose Desktop and Nucleus packaging tasks
   * (`jpackage`) when those plugins are applied.
   *
   * MapLibre Native FFI calls native code through Java's foreign function API, which requires
   * native access. Defaults to `true`.
   */
  public abstract val enableNativeAccess: Property<Boolean>

  /**
   * Whether the plugin configures Compose Desktop and Nucleus packaging tasks for MapLibre Compose:
   * - On macOS, passes `-Dorg.lwjgl.util.NoHashChecks=true` to `jpackage` tasks so signed `.app`
   *   bundles do not warn about re-signed LWJGL native libraries.
   * - On Linux, adds the `jdk.security.auth` module to `jlink` tasks when
   *   `org.maplibre.compose:location` is on the JVM runtime classpath, so the bundled Java runtime
   *   supports D-Bus authentication for the XDG Location portal.
   *
   * Native access flags on `jpackage` tasks are controlled separately by [enableNativeAccess].
   * Defaults to `true`.
   */
  public abstract val configurePackaging: Property<Boolean>
}
