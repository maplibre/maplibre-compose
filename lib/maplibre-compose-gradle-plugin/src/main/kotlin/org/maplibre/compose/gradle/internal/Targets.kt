package org.maplibre.compose.gradle.internal

import org.maplibre.compose.gradle.AndroidAbi
import org.maplibre.compose.gradle.DesktopTarget

/** The Rust target triple for [DesktopTarget]. */
internal val DesktopTarget.rustTarget: String
  get() =
    when (this) {
      DesktopTarget.MacosArm64 -> "aarch64-apple-darwin"
      DesktopTarget.LinuxX64 -> "x86_64-unknown-linux-gnu"
      DesktopTarget.LinuxArm64 -> "aarch64-unknown-linux-gnu"
      DesktopTarget.WindowsX64 -> "x86_64-pc-windows-msvc"
      DesktopTarget.WindowsArm64 -> "aarch64-pc-windows-msvc"
    }

/** The shared library file name for [libraryName] on this [DesktopTarget]. */
internal fun DesktopTarget.libraryFileName(libraryName: String): String =
  when (this) {
    DesktopTarget.MacosArm64 -> "lib$libraryName.dylib"
    DesktopTarget.LinuxX64,
    DesktopTarget.LinuxArm64 -> "lib$libraryName.so"
    DesktopTarget.WindowsX64,
    DesktopTarget.WindowsArm64 -> "$libraryName.dll"
  }

/** The Rust target triple for [AndroidAbi]. */
internal val AndroidAbi.rustTarget: String
  get() =
    when (this) {
      AndroidAbi.Arm64 -> "aarch64-linux-android"
      AndroidAbi.ArmV7 -> "armv7-linux-androideabi"
      AndroidAbi.X64 -> "x86_64-linux-android"
      AndroidAbi.X86 -> "i686-linux-android"
    }

/** The NDK clang binary prefix for [AndroidAbi]. */
internal val AndroidAbi.clangPrefix: String
  get() =
    when (this) {
      AndroidAbi.Arm64 -> "aarch64-linux-android"
      AndroidAbi.ArmV7 -> "armv7a-linux-androideabi"
      AndroidAbi.X64 -> "x86_64-linux-android"
      AndroidAbi.X86 -> "i686-linux-android"
    }

/** The environment variable that names Cargo's linker for this [AndroidAbi]. */
internal val AndroidAbi.linkerVariable: String
  get() = "CARGO_TARGET_${rustTarget.uppercase().replace('-', '_')}_LINKER"

/**
 * A Kotlin/Native Apple target that MapLibre Native FFI publishes, keyed by the name of its
 * `KonanTarget`.
 */
internal enum class AppleTarget(
  val konanName: String,
  val rustTarget: String,
  val sdk: String,
  val linkerPlatform: String,
  val minimumVersion: String,
) {
  IosArm64("ios_arm64", "aarch64-apple-ios", "iphoneos", "ios", "15.0"),
  IosSimulatorArm64(
    "ios_simulator_arm64",
    "aarch64-apple-ios-sim",
    "iphonesimulator",
    "ios-simulator",
    "15.0",
  ),
  MacosArm64("macos_arm64", "aarch64-apple-darwin", "macosx", "macos", "12.0");

  companion object {
    fun ofKonanName(name: String): AppleTarget? = entries.firstOrNull { it.konanName == name }
  }
}

internal const val WasmRustTarget: String = "wasm32-unknown-unknown"
