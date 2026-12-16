package org.maplibre.compose.gradle

/**
 * A desktop operating system and CPU architecture that MapLibre Compose supports.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
public enum class DesktopTarget(
  /** The artifact and resource directory identifier, such as `macos-arm64`. */
  public val id: String,
) {
  /** Linux on x86-64 (`linux-x64`). */
  LinuxX64("linux-x64"),

  /** Linux on 64-bit ARM (`linux-arm64`). */
  LinuxArm64("linux-arm64"),

  /** macOS on Apple silicon (`macos-arm64`). */
  MacosArm64("macos-arm64"),

  /** Windows on x86-64 (`windows-x64`). */
  WindowsX64("windows-x64"),

  /** Windows on 64-bit ARM (`windows-arm64`). */
  WindowsArm64("windows-arm64");

  public companion object {
    /** Every desktop target that MapLibre Compose supports. */
    public val All: Set<DesktopTarget> = entries.toSet()

    /**
     * The desktop target matching the operating system and CPU architecture running Gradle.
     *
     * @throws IllegalStateException if the current host has no supported MapLibre Compose desktop
     *   runtime (for example, Intel macOS).
     */
    public val current: DesktopTarget
      get() = current(System.getProperty("os.name"), System.getProperty("os.arch"))

    internal fun current(osName: String, archName: String): DesktopTarget {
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
          "MapLibre Compose has no desktop runtime for $os-$arch. Supported platforms: " +
            entries.joinToString { it.id },
        )
    }
  }
}

/**
 * An Android native ABI that MapLibre Compose supports.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
public enum class AndroidAbi(
  /** The Android ABI identifier, such as `arm64-v8a`. */
  public val id: String,
) {
  /** 64-bit ARM (`arm64-v8a`). */
  Arm64("arm64-v8a"),

  /** 32-bit ARMv7 (`armeabi-v7a`). */
  ArmV7("armeabi-v7a"),

  /** 64-bit x86 (`x86_64`). */
  X64("x86_64"),

  /** 32-bit x86 (`x86`). */
  X86("x86");

  public companion object {
    /** Every Android ABI that MapLibre Compose's Android runtime ships. */
    public val All: Set<AndroidAbi> = entries.toSet()
  }
}
