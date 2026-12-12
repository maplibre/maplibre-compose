import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Properties
import java.util.zip.ZipFile
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

/** Desktop platforms bundled inside `:lib:location`'s JVM artifact. */
val AllLocationPuckDesktopTargets: List<String> =
  listOf("macos-arm64", "linux-x64", "linux-arm64", "windows-x64", "windows-arm64")

internal fun locationPuckDesktopTargetSpec(platform: String): Pair<String, String> =
  when (platform) {
    "macos-arm64" -> "aarch64-apple-darwin" to "libmln_location_puck.dylib"
    "linux-x64" -> "x86_64-unknown-linux-gnu" to "libmln_location_puck.so"
    "linux-arm64" -> "aarch64-unknown-linux-gnu" to "libmln_location_puck.so"
    "windows-x64" -> "x86_64-pc-windows-msvc" to "mln_location_puck.dll"
    "windows-arm64" -> "aarch64-pc-windows-msvc" to "mln_location_puck.dll"
    else -> error("Unsupported desktop target for location-puck plugin: '$platform'")
  }

private fun resolveCargoExecutable(): String {
  System.getenv("CARGO")
    ?.takeIf { File(it).canExecute() }
    ?.let {
      return it
    }
  val isWindows = System.getProperty("os.name").lowercase().startsWith("windows")
  val binaryName = if (isWindows) "cargo.exe" else "cargo"
  System.getenv("PATH")
    ?.split(File.pathSeparatorChar)
    ?.asSequence()
    ?.filter(String::isNotBlank)
    ?.map { File(it, binaryName) }
    ?.firstOrNull { it.isFile && it.canExecute() }
    ?.let {
      return it.absolutePath
    }
  val home = System.getProperty("user.home")
  val candidates =
    listOf(
      "$home/.cargo/bin/$binaryName",
      "/opt/homebrew/bin/$binaryName",
      "/usr/local/bin/$binaryName",
    )
  return candidates.firstOrNull { File(it).canExecute() } ?: binaryName
}

private fun runCargoBuild(
  execOperations: ExecOperations,
  manifestFile: File,
  cargoTargetDir: File,
  rustTarget: String,
  rustupToolchain: String? = null,
  extraEnv: Map<String, String> = emptyMap(),
) {
  execOperations.exec {
    workingDir(manifestFile.parentFile)
    commandLine(
      resolveCargoExecutable(),
      "build",
      "--manifest-path",
      manifestFile.absolutePath,
      "--target-dir",
      cargoTargetDir.absolutePath,
      "--locked",
      "--release",
      "--target",
      rustTarget,
    )
    // Avoid inheriting a shimmed RUSTC_WRAPPER (e.g. mise sccache) that rejects untrusted
    // tool configs inside ~/.cargo/git/checkouts/.
    environment("RUSTC_WRAPPER", "")
    if (!rustupToolchain.isNullOrBlank()) {
      environment("RUSTUP_TOOLCHAIN", rustupToolchain)
    }
    extraEnv.forEach { (k, v) -> environment(k, v) }
  }
}

/** Builds the `mln_location_puck` shared library for desktop JVM and stages it as a resource. */
abstract class BuildLocationPuckJvmTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val manifestFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val lockFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val toolchainFile: RegularFileProperty

  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceDir: DirectoryProperty

  @get:Internal abstract val cargoTargetDir: DirectoryProperty

  /** Target entries in the form `<os>-<arch>` (e.g. `macos-arm64`). */
  @get:Input abstract val desktopTargets: ListProperty<String>

  /**
   * Optional directory containing prebuilt desktop binaries staged under `<platform>/<artifact>` or
   * `org/maplibre/compose/location/native/<platform>/<artifact>`. Used during release publishing so
   * every desktop OS/architecture is packaged into the JVM JAR.
   */
  @get:InputDirectory
  @get:Optional
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val prebuiltDir: DirectoryProperty

  /**
   * When true, fails unless every supported desktop target in [AllLocationPuckDesktopTargets] is
   * staged.
   */
  @get:Input abstract val requireAllDesktopTargets: Property<Boolean>

  @get:Input @get:Optional abstract val rustupToolchain: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val outRoot = outputDirectory.get().asFile
    outRoot.deleteRecursively()
    outRoot.mkdirs()

    val prebuilt = prebuiltDir.orNull?.asFile
    val requireAll = requireAllDesktopTargets.get()
    val targets =
      if (requireAll && prebuilt != null) {
        AllLocationPuckDesktopTargets
      } else {
        desktopTargets.get()
      }
    if (requireAll) {
      val missing = AllLocationPuckDesktopTargets - targets.toSet()
      check(missing.isEmpty()) {
        "Release JVM artifact requires all desktop targets ($AllLocationPuckDesktopTargets); " +
          "missing $missing. Stage prebuilt binaries and pass -Pmaplibre.locationPuck.desktopPrebuiltDir=<dir>."
      }
    }

    val manifest = manifestFile.get().asFile
    val targetDir = cargoTargetDir.get().asFile

    for (platform in targets) {
      val (rustTarget, artifactName) = locationPuckDesktopTargetSpec(platform)
      val dest = outRoot.resolve("org/maplibre/compose/location/native/$platform/$artifactName")
      dest.parentFile.mkdirs()
      if (prebuilt != null) {
        val candidates =
          listOf(
            prebuilt.resolve("org/maplibre/compose/location/native/$platform/$artifactName"),
            prebuilt.resolve("$platform/$artifactName"),
          )
        val staged =
          candidates.firstOrNull { it.isFile && it.length() > 0L }
            ?: error(
              "Prebuilt location-puck binary for '$platform' not found under " +
                "'${prebuilt.absolutePath}' (checked ${candidates.map { it.relativeTo(prebuilt).path }}).",
            )
        staged.copyTo(dest, overwrite = true)
      } else {
        runCargoBuild(execOperations, manifest, targetDir, rustTarget, rustupToolchain.orNull)
        val built = targetDir.resolve("$rustTarget/release/$artifactName")
        built.copyTo(dest, overwrite = true)
      }
    }
  }
}

/** Verifies that `:lib:location`'s JVM JAR packages every expected desktop native binary. */
abstract class VerifyLocationPuckJvmJarTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val jarFile: RegularFileProperty

  @get:Input abstract val expectedDesktopTargets: ListProperty<String>

  @TaskAction
  fun verify() {
    val jar = jarFile.get().asFile
    check(jar.isFile) { "Location JVM JAR not found at ${jar.absolutePath}" }
    ZipFile(jar).use { zip ->
      val missing = mutableListOf<String>()
      for (platform in expectedDesktopTargets.get()) {
        val (_, artifactName) = locationPuckDesktopTargetSpec(platform)
        val entryName = "org/maplibre/compose/location/native/$platform/$artifactName"
        val entry = zip.getEntry(entryName)
        if (entry == null || entry.size <= 0L) {
          missing += entryName
        }
      }
      check(missing.isEmpty()) {
        "Location JVM JAR '${jar.name}' is missing required native plugin binaries: $missing"
      }
    }
  }
}

/**
 * Builds the `mln_location_puck` static library for an Apple target and pre-links it with `ld -r
 * -exported_symbol _mln_location_puck_entry` so only the plugin entry point is exported.
 */
abstract class BuildLocationPuckAppleTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val manifestFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val lockFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val toolchainFile: RegularFileProperty

  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceDir: DirectoryProperty

  @get:Internal abstract val cargoTargetDir: DirectoryProperty

  @get:Input abstract val rustTarget: Property<String>

  @get:Input abstract val appleSdk: Property<String>

  @get:Input abstract val applePlatform: Property<String>

  @get:Input abstract val appleMinVersion: Property<String>

  @get:Input @get:Optional abstract val rustupToolchain: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val outDir = outputDirectory.get().asFile
    outDir.deleteRecursively()
    outDir.mkdirs()

    val manifest = manifestFile.get().asFile
    val targetDir = cargoTargetDir.get().asFile
    val target = rustTarget.get()

    runCargoBuild(execOperations, manifest, targetDir, target, rustupToolchain.orNull)

    val rawArchive = targetDir.resolve("$target/release/libmln_location_puck.a")
    val prelinkedObj = outDir.resolve("mln_location_puck_single.o")
    val cleanArchive = outDir.resolve("libmln_location_puck.a")
    val minVer = appleMinVersion.get()

    execOperations.exec {
      commandLine(
        "xcrun",
        "-sdk",
        appleSdk.get(),
        "ld",
        "-r",
        "-arch",
        "arm64",
        "-platform_version",
        applePlatform.get(),
        minVer,
        minVer,
        "-u",
        "_mln_location_puck_entry",
        rawArchive.absolutePath,
        "-exported_symbol",
        "_mln_location_puck_entry",
        "-o",
        prelinkedObj.absolutePath,
      )
    }
    // The plugin compiles with panic = "abort" and never unwinds. Remove its private unwind tables
    // so Apple's compact unwind table does not exceed its 3-personality limit when linked alongside
    // libmaplibre-native-c.a (which has its own _rust_eh_personality).
    val llvmObjcopy = resolveRustLlvmObjcopy(execOperations, manifest, rustupToolchain.orNull)
    execOperations.exec {
      commandLine(
        llvmObjcopy,
        "--remove-section=__LD,__compact_unwind",
        "--remove-section=__TEXT,__eh_frame",
        "--remove-section=__TEXT,__gcc_except_tab",
        prelinkedObj.absolutePath,
      )
    }

    execOperations.exec {
      commandLine("ar", "rcs", cleanArchive.absolutePath, prelinkedObj.absolutePath)
    }
    prelinkedObj.delete()
  }

  private fun resolveRustLlvmObjcopy(
    execOperations: ExecOperations,
    manifestFile: File,
    rustupToolchain: String?,
  ): String {
    val rustc = resolveCargoExecutable().replace(Regex("cargo(\\.exe)?$"), "rustc$1")
    val out = ByteArrayOutputStream()
    execOperations.exec {
      workingDir(manifestFile.parentFile)
      commandLine(rustc, "--print", "sysroot")
      if (!rustupToolchain.isNullOrBlank()) {
        environment("RUSTUP_TOOLCHAIN", rustupToolchain)
      }
      standardOutput = out
    }
    val sysroot = File(out.toString(Charsets.UTF_8).trim())
    val found =
      sysroot
        .resolve("lib/rustlib")
        .listFiles()
        ?.map { it.resolve("bin/llvm-objcopy") }
        ?.firstOrNull { it.isFile && it.canExecute() }
    return checkNotNull(found) {
        "llvm-objcopy not found in Rust sysroot '${sysroot.absolutePath}'. " +
          "Install with `rustup component add llvm-tools`."
      }
      .absolutePath
  }
}

/** Builds `libmln_location_puck.so` for Android ABIs and stages them as `jniLibs/<abi>/`. */
abstract class BuildLocationPuckAndroidTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val manifestFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val lockFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val toolchainFile: RegularFileProperty

  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceDir: DirectoryProperty

  @get:Internal abstract val cargoTargetDir: DirectoryProperty

  @get:Internal abstract val rootProjectDir: DirectoryProperty

  @get:Input abstract val androidAbis: ListProperty<String>

  @get:Input abstract val minSdk: Property<Int>

  @get:Input abstract val ndkVersion: Property<String>

  @get:Input @get:Optional abstract val rustupToolchain: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val outRoot = outputDirectory.get().asFile
    outRoot.deleteRecursively()
    outRoot.mkdirs()

    val clangBin = resolveAndroidNdkClangBin(rootProjectDir.get().asFile, ndkVersion.get())
    val manifest = manifestFile.get().asFile
    val targetDir = cargoTargetDir.get().asFile
    val apiLevel = minSdk.get()

    for (abi in androidAbis.get()) {
      val (rustTarget, envVar, clangPrefix) =
        when (abi) {
          "arm64-v8a" ->
            Triple(
              "aarch64-linux-android",
              "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER",
              "aarch64-linux-android",
            )
          "armeabi-v7a" ->
            Triple(
              "armv7-linux-androideabi",
              "CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER",
              "armv7a-linux-androideabi",
            )
          "x86_64" ->
            Triple(
              "x86_64-linux-android",
              "CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER",
              "x86_64-linux-android",
            )
          "x86" ->
            Triple(
              "i686-linux-android",
              "CARGO_TARGET_I686_LINUX_ANDROID_LINKER",
              "i686-linux-android",
            )
          else -> error("Unsupported Android ABI for location-puck plugin: '$abi'")
        }
      val isWindows = System.getProperty("os.name").lowercase().startsWith("windows")
      val ext = if (isWindows) ".cmd" else ""
      val linker = clangBin.resolve("$clangPrefix$apiLevel-clang$ext")
      check(linker.exists()) { "Android NDK clang linker not found at ${linker.absolutePath}" }

      runCargoBuild(
        execOperations = execOperations,
        manifestFile = manifest,
        cargoTargetDir = targetDir,
        rustTarget = rustTarget,
        rustupToolchain = rustupToolchain.orNull,
        extraEnv = mapOf(envVar to linker.absolutePath),
      )

      val built = targetDir.resolve("$rustTarget/release/libmln_location_puck.so")
      val dest = outRoot.resolve("$abi/libmln_location_puck.so")
      dest.parentFile.mkdirs()
      built.copyTo(dest, overwrite = true)
    }
  }

  private fun resolveAndroidNdkClangBin(rootDir: File, expectedNdkVersion: String): File {
    val sdkDir = resolveAndroidSdkDir(rootDir)
    val pinnedNdk = sdkDir.resolve("ndk/$expectedNdkVersion")
    val explicitNdk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_ROOT")
    val ndkDir =
      when {
        pinnedNdk.isDirectory -> pinnedNdk
        explicitNdk != null && File(explicitNdk).isDirectory -> File(explicitNdk)
        else ->
          error(
            "Pinned Android NDK '$expectedNdkVersion' not found at '${pinnedNdk.absolutePath}'. " +
              "Run `mise run android-sdk-packages` to install it or set ANDROID_NDK_HOME to NDK '$expectedNdkVersion'.",
          )
      }
    validateAndroidNdkVersion(ndkDir, expectedNdkVersion)
    val prebuiltRoot = ndkDir.resolve("toolchains/llvm/prebuilt")
    val hostDir =
      prebuiltRoot.listFiles()?.firstOrNull { it.isDirectory && it.resolve("bin").isDirectory }
        ?: error("Android NDK LLVM prebuilt toolchain not found under ${prebuiltRoot.absolutePath}")
    return hostDir.resolve("bin")
  }

  private fun validateAndroidNdkVersion(ndkDir: File, expectedNdkVersion: String) {
    val sourceProperties = ndkDir.resolve("source.properties")
    check(sourceProperties.isFile) {
      "Android NDK at '${ndkDir.absolutePath}' is missing source.properties; " +
        "cannot verify pinned NDK version '$expectedNdkVersion'."
    }
    val props = Properties()
    sourceProperties.inputStream().use { props.load(it) }
    val actualRevision = props.getProperty("Pkg.Revision")?.trim()
    check(actualRevision == expectedNdkVersion) {
      "Android NDK at '${ndkDir.absolutePath}' has Pkg.Revision='$actualRevision', " +
        "expected pinned '$expectedNdkVersion'. Run `mise run android-sdk-packages` to install the pinned NDK."
    }
  }

  private fun resolveAndroidSdkDir(rootDir: File): File {
    val localProperties = rootDir.resolve("local.properties")
    if (localProperties.isFile) {
      val props = Properties()
      localProperties.inputStream().use { props.load(it) }
      props.getProperty("sdk.dir")?.let { path ->
        val dir = File(path)
        if (dir.isDirectory) return dir
      }
    }
    for (env in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
      System.getenv(env)?.let { path ->
        val dir = File(path)
        if (dir.isDirectory) return dir
      }
    }
    error("Android SDK directory not found; configure local.properties or ANDROID_HOME.")
  }
}

/**
 * Builds `mln_location_puck.wasm` (`wasm32-unknown-unknown`) and generates a Kotlin source file
 * embedding its Base64 payload for `webMain`.
 */
abstract class GenerateLocationPuckWasmKotlinTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val manifestFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val lockFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val toolchainFile: RegularFileProperty

  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceDir: DirectoryProperty

  @get:Internal abstract val cargoTargetDir: DirectoryProperty

  @get:Input @get:Optional abstract val rustupToolchain: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val outRoot = outputDirectory.get().asFile
    outRoot.deleteRecursively()
    outRoot.mkdirs()

    val manifest = manifestFile.get().asFile
    val targetDir = cargoTargetDir.get().asFile
    runCargoBuild(
      execOperations,
      manifest,
      targetDir,
      "wasm32-unknown-unknown",
      rustupToolchain.orNull,
    )

    val wasmFile = targetDir.resolve("wasm32-unknown-unknown/release/mln_location_puck.wasm")
    val encoded = Base64.getEncoder().encodeToString(wasmFile.readBytes())
    val chunkSize = 32_768
    val outFile = outRoot.resolve("org/maplibre/compose/location/internal/LocationPuckWasmBytes.kt")
    outFile.parentFile.mkdirs()
    outFile.writeText(
      buildString {
        appendLine("package org.maplibre.compose.location.internal")
        appendLine()
        appendLine("// Generated from lib/location/plugin (mln-rs-location-puck).")
        appendLine("internal val LocationPuckWasmBase64: String =")
        appendLine("  buildString(${encoded.length}) {")
        var offset = 0
        while (offset < encoded.length) {
          val end = minOf(offset + chunkSize, encoded.length)
          append("    append(\"")
          append(encoded, offset, end)
          appendLine("\")")
          offset = end
        }
        appendLine("  }")
      },
    )
  }
}
