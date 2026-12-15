package org.maplibre.compose.gradle

import org.maplibre.compose.gradle.internal.DesktopPlatform
import org.maplibre.compose.gradle.internal.PluginInfo

/**
 * Version-matched Maven dependency notations for the desktop JVM native runtime artifacts
 * (`org.maplibre.compose:maplibre-compose-runtime-*`).
 *
 * Add the runtime for the host machine with `runtimeOnly(maplibreCompose.runtime.currentOs)`, or
 * add individual platforms when packaging for specific targets.
 */
public class DesktopRuntimeDependencies internal constructor(private val version: String) {
  /**
   * The runtime artifact for the operating system and CPU architecture running Gradle.
   *
   * @throws IllegalStateException if the current host has no published MapLibre Compose desktop
   *   runtime (for example, Intel macOS).
   */
  public val currentOs: String
    get() = artifact(DesktopPlatform.current().id)

  /** The runtime artifact for Linux on x64 (`maplibre-compose-runtime-linux-x64`). */
  public val linuxX64: String = artifact(DesktopPlatform.LinuxX64.id)

  /** The runtime artifact for Linux on ARM64 (`maplibre-compose-runtime-linux-arm64`). */
  public val linuxArm64: String = artifact(DesktopPlatform.LinuxArm64.id)

  /** The runtime artifact for macOS on Apple silicon (`maplibre-compose-runtime-macos-arm64`). */
  public val macosArm64: String = artifact(DesktopPlatform.MacosArm64.id)

  /** The runtime artifact for Windows on x64 (`maplibre-compose-runtime-windows-x64`). */
  public val windowsX64: String = artifact(DesktopPlatform.WindowsX64.id)

  /** The runtime artifact for Windows on ARM64 (`maplibre-compose-runtime-windows-arm64`). */
  public val windowsArm64: String = artifact(DesktopPlatform.WindowsArm64.id)

  private fun artifact(platformId: String): String =
    "${PluginInfo.Group}:maplibre-compose-runtime-$platformId:$version"

  override fun toString(): String = "DesktopRuntimeDependencies(version=$version)"
}

/**
 * Version-matched Maven dependency notations for the platform location runtime artifacts
 * (`org.maplibre.compose:location-runtime-*`).
 */
public class LocationRuntimeDependencies internal constructor(private val version: String) {
  /**
   * The desktop location runtime artifact for the operating system running Gradle (`linux`,
   * `macos`, or `windows`).
   *
   * @throws IllegalStateException if the current host has no published MapLibre Compose desktop
   *   runtime (for example, Intel macOS).
   */
  public val currentOs: String
    get() = artifact(DesktopPlatform.current().os)

  /** The Linux desktop location runtime (`location-runtime-linux`). */
  public val linux: String = artifact("linux")

  /** The macOS desktop location runtime (`location-runtime-macos`). */
  public val macos: String = artifact("macos")

  /** The Windows desktop location runtime (`location-runtime-windows`). */
  public val windows: String = artifact("windows")

  /** The Android Google Play services location runtime (`location-runtime-gms`). */
  public val gms: String = artifact("gms")

  /** The Android Huawei Mobile Services location runtime (`location-runtime-hms`). */
  public val hms: String = artifact("hms")

  private fun artifact(suffix: String): String =
    "${PluginInfo.Group}:location-runtime-$suffix:$version"

  override fun toString(): String = "LocationRuntimeDependencies(version=$version)"
}
