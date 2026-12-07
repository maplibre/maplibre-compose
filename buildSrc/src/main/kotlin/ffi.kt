/**
 * Desktop platforms with published MapLibre Native FFI runtimes. Each platform's runtime carries
 * every backend of [supportedBackends], and applications choose one at run time.
 */
enum class DesktopHostPlatform(
  private val os: String,
  private val arch: String,

  /** Every backend this platform runs, in the order the desktop hosts prefer them. */
  val supportedBackends: List<RenderBackend>,
) {
  LinuxX64("linux", "x64", listOf(RenderBackend.VULKAN, RenderBackend.OPENGL)),
  LinuxArm64("linux", "arm64", listOf(RenderBackend.VULKAN, RenderBackend.OPENGL)),
  MacosArm64("macos", "arm64", listOf(RenderBackend.METAL)),
  WindowsX64("windows", "x64", listOf(RenderBackend.VULKAN, RenderBackend.OPENGL)),
  WindowsArm64("windows", "arm64", listOf(RenderBackend.VULKAN, RenderBackend.OPENGL));

  enum class RenderBackend {
    METAL,
    VULKAN,
    OPENGL,
  }

  /** Classifier of the natives jar for this platform, e.g. `natives-linux-x64`. */
  val nativesClassifier: String
    get() = "natives-$os-$arch"

  /**
   * Classifier of the LWJGL natives jar for this platform, e.g. `natives-linux`. LWJGL omits the
   * architecture entirely for x64 rather than spelling it `-x64`.
   */
  val lwjglNativesClassifier: String
    get() = if (arch == "x64") "natives-$os" else "natives-$os-$arch"

  /** Names this platform in an artifact id, e.g. `linux-x64`. */
  val artifactSuffix: String
    get() = "$os-$arch"

  /** Our runtime artifact for this platform, e.g. `maplibre-compose-runtime-linux-x64`. */
  val runtimeArtifactId: String
    get() = "maplibre-compose-runtime-$artifactSuffix"

  /** Our location runtime artifact for this OS, e.g. `location-runtime-linux`. */
  val locationRuntimeArtifactId: String
    get() = "location-runtime-$os"

  /** Full dependency notation for the FFI's native runtime on this platform. */
  fun runtimeDependency(version: String): String =
    "org.maplibre.nativeffi:maplibre-native-ffi-runtime-jvm:$version:$nativesClassifier"

  /**
   * Every native artifact an application needs to run a map with any of [supportedBackends] here:
   * the FFI's runtime, and the LWJGL natives whichever Compose host loads.
   */
  fun runtimeDependencies(ffiVersion: String, lwjglVersion: String): List<String> = buildList {
    add(runtimeDependency(ffiVersion))
    add("org.lwjgl:lwjgl:$lwjglVersion:$lwjglNativesClassifier")
    // Compose presents through desktop OpenGL on Linux, and Windows OpenGL maps use WGL via LWJGL.
    if (os == "linux" || os == "windows") {
      add("org.lwjgl:lwjgl-opengl:$lwjglVersion:$lwjglNativesClassifier")
    }
  }

  companion object {
    /** The platform this build is running on; throws rather than guessing at an unknown host. */
    fun current(): DesktopHostPlatform {
      val osName = System.getProperty("os.name").lowercase()
      val archName = System.getProperty("os.arch").lowercase()

      val os =
        when {
          osName.startsWith("mac") -> "macos"
          osName.startsWith("windows") -> "windows"
          osName.startsWith("linux") -> "linux"
          else -> error("No MapLibre Native FFI runtime for operating system '$osName'")
        }

      val arch =
        when (archName) {
          "x86_64",
          "amd64" -> "x64"
          "aarch64",
          "arm64" -> "arm64"
          else -> error("No MapLibre Native FFI runtime for architecture '$archName'")
        }

      return entries.firstOrNull { it.os == os && it.arch == arch }
        ?: error(
          "No MapLibre Native FFI runtime for $os-$arch. Published platforms: " +
            entries.joinToString { "${it.os}-${it.arch}" },
        )
    }
  }
}
