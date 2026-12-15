package org.maplibre.compose.gradle.internal

/** A desktop platform that MapLibre Native FFI publishes a runtime for. */
internal enum class DesktopPlatform(
  val os: String,
  val arch: String,
  val rustTarget: String,
  private val prefix: String,
  private val extension: String,
) {
  MacosArm64("macos", "arm64", "aarch64-apple-darwin", "lib", "dylib"),
  LinuxX64("linux", "x64", "x86_64-unknown-linux-gnu", "lib", "so"),
  LinuxArm64("linux", "arm64", "aarch64-unknown-linux-gnu", "lib", "so"),
  WindowsX64("windows", "x64", "x86_64-pc-windows-msvc", "", "dll"),
  WindowsArm64("windows", "arm64", "aarch64-pc-windows-msvc", "", "dll");

  val id: String
    get() = "$os-$arch"

  fun libraryFileName(libraryName: String): String = "$prefix$libraryName.$extension"

  companion object {
    fun of(id: String): DesktopPlatform =
      entries.firstOrNull { it.id == id }
        ?: error(
          "Unknown desktop platform '$id'. Supported platforms: ${entries.joinToString { it.id }}",
        )

    fun current(
      osName: String = System.getProperty("os.name"),
      archName: String = System.getProperty("os.arch"),
    ): DesktopPlatform {
      val os =
        when {
          osName.startsWith("Mac", ignoreCase = true) -> "macos"
          osName.startsWith("Windows", ignoreCase = true) -> "windows"
          osName.startsWith("Linux", ignoreCase = true) -> "linux"
          else -> osName
        }
      val arch =
        when (archName.lowercase()) {
          "x86_64",
          "amd64" -> "x64"
          "aarch64",
          "arm64" -> "arm64"
          else -> archName
        }
      return entries.firstOrNull { it.id == "$os-$arch" }
        ?: error(
          "MapLibre Compose has no desktop runtime for $os-$arch, so a map plugin can't be " +
            "built for it. Supported platforms: ${entries.joinToString { it.id }}",
        )
    }
  }
}

/** An Android ABI and the Rust target and NDK linker that build for it. */
internal enum class AndroidAbi(val id: String, val rustTarget: String, val clangPrefix: String) {
  Arm64("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
  Arm("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"),
  X64("x86_64", "x86_64-linux-android", "x86_64-linux-android"),
  X86("x86", "i686-linux-android", "i686-linux-android");

  /** The environment variable that names Cargo's linker for [rustTarget]. */
  val linkerVariable: String
    get() = "CARGO_TARGET_${rustTarget.uppercase().replace('-', '_')}_LINKER"

  companion object {
    /** The ABIs that MapLibre Compose's Android runtime ships native libraries for. */
    val Default: List<AndroidAbi> = listOf(Arm64, Arm, X64)

    fun of(id: String): AndroidAbi =
      entries.firstOrNull { it.id == id }
        ?: error("Unknown Android ABI '$id'. Supported ABIs: ${entries.joinToString { it.id }}")
  }
}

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
