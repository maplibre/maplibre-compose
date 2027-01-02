package org.maplibre.compose.gradle.internal

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import org.maplibre.compose.gradle.AndroidAbi
import org.maplibre.compose.gradle.DesktopTarget

/**
 * Lets one Cargo build run at a time. Builds of one crate share a target directory, which Cargo
 * locks, so running them in parallel only makes each wait for the other.
 */
internal abstract class CargoBuildService : BuildService<BuildServiceParameters.None>

private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", true)

private fun hostLibraryFileName(libraryName: String, rustTarget: String): String =
  when {
    "windows" in rustTarget -> "$libraryName.dll"
    "apple" in rustTarget -> "lib$libraryName.dylib"
    else -> "lib$libraryName.so"
  }

/** The subdirectory Cargo writes outputs to under `<target-dir>/<rust-target>/` for [profile]. */
internal fun cargoProfileDirectory(profile: String): String =
  when (profile) {
    "dev",
    "test" -> "debug"
    else -> profile
  }

/** The environment variable that overrides `panic` for Cargo [profile]. */
internal fun cargoProfilePanicVariable(profile: String): String =
  "CARGO_PROFILE_${profile.uppercase().replace('-', '_')}_PANIC"

/**
 * An executable named [name]: the path in the environment variable [variable], or the first [name]
 * on the `PATH`, or else one in [wellKnownDirectories], which a Gradle daemon started from an IDE
 * often doesn't have on its `PATH`. Fails with [missing] when none exists.
 */
private fun findExecutable(
  name: String,
  variable: String,
  wellKnownDirectories: List<String>,
  missing: String,
): String {
  System.getenv(variable)
    ?.takeIf { File(it).canExecute() }
    ?.let {
      return it
    }
  val binaryName = if (isWindows()) "$name.exe" else name
  val directories =
    System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).filter(String::isNotBlank) +
      wellKnownDirectories
  return directories
    .map { File(it, binaryName) }
    .firstOrNull { it.isFile && it.canExecute() }
    ?.absolutePath ?: throw GradleException(missing)
}

/** The Cargo executable: `$CARGO`, or `cargo` on the `PATH` or in rustup's or Homebrew's bin. */
internal fun cargoExecutable(): String =
  findExecutable(
    name = "cargo",
    variable = "CARGO",
    wellKnownDirectories =
      listOf(
        "${System.getProperty("user.home")}/.cargo/bin",
        "/opt/homebrew/bin",
        "/usr/local/bin",
      ),
    missing =
      "Cargo was not found. Building a map plugin needs a Rust toolchain; install one from " +
        "https://rustup.rs, or set the CARGO environment variable to the cargo executable.",
  )

/**
 * Binaryen's `wasm-opt` executable: `$WASM_OPT`, or `wasm-opt` on the `PATH` or in Homebrew's bin.
 */
internal fun wasmOptExecutable(): String =
  findExecutable(
    name = "wasm-opt",
    variable = "WASM_OPT",
    wellKnownDirectories = listOf("/opt/homebrew/bin", "/usr/local/bin"),
    missing =
      "wasm-opt was not found. Building a map plugin for the browser needs Binaryen's wasm-opt; " +
        "install it from https://github.com/WebAssembly/binaryen, or set the WASM_OPT " +
        "environment variable to the wasm-opt executable.",
  )

/** The `rustc` executable alongside [cargoExecutable]. */
internal fun rustcExecutable(): String {
  val cargo = File(cargoExecutable())
  val rustcName = if (isWindows()) "rustc.exe" else "rustc"
  val sibling = cargo.resolveSibling(rustcName)
  return if (sibling.isFile && sibling.canExecute()) sibling.absolutePath else rustcName
}

private fun sha256(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Fails the build when Cargo resolves any mln-rs Git package at a revision other than
 * [expectedRevision]. Delegates workspace and lockfile resolution to `cargo metadata`.
 */
@DisableCachingByDefault(
  because = "Invokes cargo metadata, which reads workspace configuration outside Gradle inputs.",
)
internal abstract class CheckPluginCrateTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:Internal abstract val crateDirectory: DirectoryProperty

  @get:Input abstract val locked: Property<Boolean>

  @get:Input abstract val features: SetProperty<String>

  @get:Input abstract val noDefaultFeatures: Property<Boolean>

  @get:Input abstract val expectedRevision: Property<String>

  @get:Input abstract val checkRevision: Property<Boolean>

  @get:Input abstract val cargoEnvironment: MapProperty<String, String>

  @get:Internal abstract val cargoBuildService: Property<CargoBuildService>

  @get:OutputFile abstract val resultFile: RegularFileProperty

  init {
    outputs.upToDateWhen { false }
  }

  @TaskAction
  fun check() {
    if (checkRevision.get()) {
      val crate = crateDirectory.get().asFile
      val manifest = crate.resolve("Cargo.toml")
      if (!manifest.isFile) {
        throw GradleException(
          "No map plugin crate at '${crate.path}': it has no Cargo.toml. Create the crate, or " +
            "set cargo { crateDirectory = ... } in mapPlugin { }.",
        )
      }
      val selectedFeatures = features.get().sorted()
      val output = ByteArrayOutputStream()
      execOperations.exec {
        workingDir(crate)
        executable(cargoExecutable())
        args("metadata", "--format-version", "1", "--manifest-path", manifest.absolutePath)
        if (locked.get()) args("--locked")
        if (noDefaultFeatures.get()) args("--no-default-features")
        if (selectedFeatures.isNotEmpty()) args("--features", selectedFeatures.joinToString(","))
        environment(cargoEnvironment.get())
        standardOutput = output
      }
      mlnRsRevisionProblem(
          cargoMetadataJson = output.toString(Charsets.UTF_8),
          expectedRevision = expectedRevision.get(),
          crateDirectory = crate.path,
        )
        ?.let { throw GradleException(it) }
    }
    resultFile.get().asFile.writeText("ok\n")
  }
}

/** Compiles the plugin crate's library with Cargo. Subclasses choose targets and package them. */
@DisableCachingByDefault(
  because = "Abstract base task; subclasses invoke Cargo for incremental compilation.",
)
internal abstract class CargoBuildTask : DefaultTask() {
  @get:Inject protected abstract val execOperations: ExecOperations

  @get:Internal abstract val crateDirectory: DirectoryProperty

  @get:Internal abstract val cargoTargetDirectory: DirectoryProperty

  @get:Input abstract val libraryName: Property<String>

  @get:Input abstract val locked: Property<Boolean>

  @get:Input abstract val buildStd: Property<Boolean>

  @get:Input abstract val profile: Property<String>

  @get:Input abstract val features: SetProperty<String>

  @get:Input abstract val noDefaultFeatures: Property<Boolean>

  @get:Input abstract val cargoEnvironment: MapProperty<String, String>

  @get:Internal abstract val cargoBuildService: Property<CargoBuildService>

  init {
    // Cargo decides what is stale: it sees path dependencies and build scripts that Gradle's
    // input tracking would miss.
    outputs.upToDateWhen { false }
  }

  /**
   * Builds the crate's library as [crateType] for [rustTarget] and returns Cargo's output directory
   * for that target.
   */
  protected fun cargoBuild(
    rustTarget: String,
    crateType: String,
    environment: Map<String, String> = emptyMap(),
  ): File {
    val crate = crateDirectory.get().asFile
    val manifest = crate.resolve("Cargo.toml")
    if (!manifest.isFile) {
      throw GradleException(
        "No map plugin crate at '${crate.path}': it has no Cargo.toml. Create the crate, or set " +
          "cargo { crateDirectory = ... } in mapPlugin { }.",
      )
    }
    val selectedProfile = profile.get()
    val targetDirectory = cargoTargetDirectory.get().asFile
    val cargo = cargoExecutable()
    val selectedFeatures = features.get().sorted()
    execOperations.exec {
      workingDir(crate)
      executable(cargo)
      args(
        "rustc",
        "--lib",
        "--crate-type",
        crateType,
        "--profile",
        selectedProfile,
        "--target",
        rustTarget,
      )
      args("--manifest-path", manifest.absolutePath, "--target-dir", targetDirectory.absolutePath)
      if (locked.get()) args("--locked")
      if (noDefaultFeatures.get()) args("--no-default-features")
      if (selectedFeatures.isNotEmpty()) args("--features", selectedFeatures.joinToString(","))
      if (buildStd.get()) {
        // Rebuilds the standard library without its unwinding and backtrace code, which the
        // prebuilt one links in even when the plugin aborts on panic.
        args("-Zbuild-std=std,panic_abort", "-Zbuild-std-features=optimize_for_size")
      }
      // A plugin can't unwind into the map engine, and the Apple packaging removes the unwind
      // tables. Set here so the crate's own profile can't turn unwinding back on.
      environment(cargoProfilePanicVariable(selectedProfile), "abort")
      environment(cargoEnvironment.get())
      environment(environment)
    }
    return targetDirectory.resolve("$rustTarget/${cargoProfileDirectory(selectedProfile)}")
  }

  protected fun builtFile(directory: File, fileName: String): File {
    val file = directory.resolve(fileName)
    if (!file.isFile) {
      throw GradleException(
        "Cargo did not produce '${file.path}'. Check that libraryName in mapPlugin { } " +
          "('${libraryName.get()}') is the crate's library name.",
      )
    }
    return file
  }
}

/** Packages the plugin's shared library for each desktop platform as a classpath resource. */
@DisableCachingByDefault(
  because = "Cargo performs incremental builds and resolves dependencies outside Gradle inputs.",
)
internal abstract class BuildDesktopPluginTask : CargoBuildTask() {
  @get:Input abstract val platforms: SetProperty<DesktopTarget>

  @get:InputDirectory
  @get:Optional
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val prebuiltDirectory: DirectoryProperty

  @get:Input abstract val resourceDirectory: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val output = outputDirectory.get().asFile
    output.deleteRecursively()
    val prebuilt = prebuiltDirectory.orNull?.asFile
    for (platform in platforms.get().sortedBy { it.id }) {
      val fileName = platform.libraryFileName(libraryName.get())
      val library =
        if (prebuilt != null) {
          prebuilt.resolve("${platform.id}/$fileName").takeIf { it.isFile && it.length() > 0 }
            ?: throw GradleException(
              "No prebuilt map plugin library for ${platform.id} at " +
                "'${prebuilt.resolve("${platform.id}/$fileName").path}'.",
            )
        } else {
          builtFile(cargoBuild(platform.rustTarget, "cdylib"), fileName)
        }
      library.copyTo(output.resolve("${resourceDirectory.get()}/${platform.id}/$fileName"))
    }
  }
}

/** Packages the plugin's shared library for each Android ABI as `<abi>/lib<name>.so`. */
@DisableCachingByDefault(
  because = "Cargo performs incremental builds and resolves dependencies outside Gradle inputs.",
)
internal abstract class BuildAndroidPluginTask : CargoBuildTask() {
  @get:Input abstract val abis: SetProperty<AndroidAbi>

  @get:Input abstract val minSdk: Property<Int>

  @get:Input @get:Optional abstract val ndkVersion: Property<String>

  @get:Internal abstract val sdkDirectory: DirectoryProperty

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val output = outputDirectory.get().asFile
    output.deleteRecursively()
    val clangDirectory = ndkClangDirectory(findNdk())
    val script = if (isWindows()) ".cmd" else ""
    val fileName = "lib${libraryName.get()}.so"
    for (abi in abis.get().sortedBy { it.id }) {
      val linker = clangDirectory.resolve("${abi.clangPrefix}${minSdk.get()}-clang$script")
      if (!linker.isFile) {
        throw GradleException("The Android NDK has no linker at '${linker.path}'.")
      }
      val built =
        cargoBuild(abi.rustTarget, "cdylib", mapOf(abi.linkerVariable to linker.absolutePath))
      builtFile(built, fileName).copyTo(output.resolve("${abi.id}/$fileName"))
    }
  }

  private fun findNdk(): File {
    val version = ndkVersion.orNull
    val installed = sdkDirectory.orNull?.asFile?.resolve("ndk")
    val fromEnvironment =
      listOf("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT")
        .firstNotNullOfOrNull { System.getenv(it)?.takeIf(String::isNotBlank) }
        ?.let(::File)
        ?.takeIf { it.isDirectory }
    if (version != null) {
      installed
        ?.resolve(version)
        ?.takeIf { it.isDirectory }
        ?.let {
          return it
        }
      if (fromEnvironment != null && ndkRevision(fromEnvironment) == version) return fromEnvironment
      throw GradleException(
        "Android NDK $version is not installed. Install it with " +
          "`sdkmanager 'ndk;$version'`, or point ANDROID_NDK_HOME at it.",
      )
    }
    return fromEnvironment
      ?: installed
        ?.listFiles { file -> file.isDirectory && ndkRevision(file) != null }
        ?.maxWithOrNull(compareBy(::ndkRevisionKey))
      ?: throw GradleException(
        "No Android NDK is installed, and a map plugin's Android libraries link with its " +
          "linker. Install one with `sdkmanager`, then set android.ndkVersion in mapPlugin { }.",
      )
  }

  private fun ndkRevision(ndk: File): String? {
    val properties = ndk.resolve("source.properties").takeIf { it.isFile } ?: return null
    return Properties()
      .apply { properties.inputStream().use(::load) }
      .getProperty("Pkg.Revision")
      ?.trim()
  }

  private fun ndkRevisionKey(ndk: File): String =
    ndkRevision(ndk).orEmpty().split('.').joinToString(".") { it.padStart(10, '0') }

  private fun ndkClangDirectory(ndk: File): File {
    val prebuilt = ndk.resolve("toolchains/llvm/prebuilt")
    return prebuilt.listFiles()?.map { it.resolve("bin") }?.firstOrNull { it.isDirectory }
      ?: throw GradleException("The Android NDK at '${ndk.path}' has no LLVM toolchain.")
  }
}

/**
 * Builds the plugin's static library for an Apple target and links it into one object file that
 * exports only the entry function, so that its Rust runtime can't collide with the map engine's or
 * another plugin's when Kotlin/Native links them into one binary.
 */
@DisableCachingByDefault(
  because = "Cargo performs incremental builds and resolves dependencies outside Gradle inputs.",
)
internal abstract class BuildApplePluginTask : CargoBuildTask() {
  @get:Input abstract val target: Property<AppleTarget>

  @get:Input abstract val entrySymbol: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun build() {
    val apple = target.get()
    val fileName = "lib${libraryName.get()}.a"
    val archive = builtFile(cargoBuild(apple.rustTarget, "staticlib"), fileName)

    // The steps below don't give the same bytes twice, and a changed library relinks everything
    // that depends on it. Skip them when Cargo's archive is the one already packaged.
    val output = outputDirectory.get().asFile
    val packaged = output.resolve(fileName)
    val stampFile = temporaryDir.resolve("packaged.sha256")
    val stamp = "${sha256(archive.readBytes())} ${entrySymbol.get()}"
    if (packaged.isFile && stampFile.takeIf { it.isFile }?.readText() == stamp) return

    output.deleteRecursively()
    output.mkdirs()
    val symbol = "_${entrySymbol.get()}"
    val linked = temporaryDir.resolve("${libraryName.get()}.o")
    execOperations.exec {
      commandLine("xcrun", "-sdk", apple.sdk, "ld", "-r", "-arch", "arm64")
      args("-platform_version", apple.linkerPlatform, apple.minimumVersion, apple.minimumVersion)
      args("-u", symbol, archive.absolutePath, "-exported_symbol", symbol)
      args("-o", linked.absolutePath)
    }
    // The plugin never unwinds. Without its unwind tables, Apple's compact unwind table stays
    // within its limit of three personality functions when linked beside the map engine.
    execOperations.exec {
      commandLine(llvmObjcopy())
      args("--remove-section=__LD,__compact_unwind", "--remove-section=__TEXT,__eh_frame")
      args("--remove-section=__TEXT,__gcc_except_tab", linked.absolutePath)
    }
    execOperations.exec { commandLine("ar", "rcs", packaged.absolutePath, linked.absolutePath) }
    linked.delete()
    stampFile.writeText(stamp)
  }

  /** `llvm-objcopy` from the Rust toolchain that builds the crate. */
  private fun llvmObjcopy(): String {
    val sysrootOutput = ByteArrayOutputStream()
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      commandLine(rustcExecutable(), "--print", "sysroot")
      environment(cargoEnvironment.get())
      standardOutput = sysrootOutput
    }
    val sysroot = File(sysrootOutput.toString(Charsets.UTF_8).trim())
    return sysroot
      .resolve("lib/rustlib")
      .listFiles()
      ?.map { it.resolve("bin/llvm-objcopy") }
      ?.firstOrNull { it.canExecute() }
      ?.absolutePath
      ?: throw GradleException(
        "The Rust toolchain at '${sysroot.path}' has no llvm-objcopy, which packages a map " +
          "plugin for Apple targets. Add `components = [\"llvm-tools\"]` to the crate's " +
          "rust-toolchain.toml, or run `rustup component add llvm-tools`.",
      )
  }
}

/** Builds the plugin as a standalone WebAssembly module and shrinks it with `wasm-opt`. */
@DisableCachingByDefault(
  because = "Cargo performs incremental builds and resolves dependencies outside Gradle inputs.",
)
internal abstract class BuildWasmPluginTask : CargoBuildTask() {
  @get:OutputFile abstract val wasmFile: RegularFileProperty

  @TaskAction
  fun build() {
    val built = builtFile(cargoBuild(WasmRustTarget, "cdylib"), "${libraryName.get()}.wasm")
    val output = wasmFile.get().asFile
    // The flags of mln-rs's own browser build. wasm-opt reads the features it may use from the
    // module's target_features section, then strips it. The module owns its memory, which starts
    // zero-filled, and Rust's stack grows down toward address 0, which leaves the lowest kilobyte
    // unused.
    execOperations.exec {
      executable(wasmOptExecutable())
      args("-Oz", "--converge", "--one-caller-inline-max-function-size=20")
      args("--zero-filled-memory", "--low-memory-unused", "--reorder-functions-by-name")
      args("--strip-debug", "--strip-producers", "--strip-target-features")
      args(built.absolutePath, "-o", output.absolutePath)
    }
  }
}

/**
 * Compiles the plugin crate as a host shared library and invokes its C ABI entry symbol through a
 * small recording host to print the layer descriptors it registers.
 */
@DisableCachingByDefault(
  because = "Cargo builds the plugin shared library against local Rust sources before running it.",
)
internal abstract class DumpPluginSchemaTask : CargoBuildTask() {
  @get:Input abstract val entrySymbol: Property<String>

  /** Where the compiled schema-host binary is cached. */
  @get:Internal abstract val hostDirectory: DirectoryProperty

  @get:OutputFile abstract val schemaFile: RegularFileProperty

  @TaskAction
  fun dump() {
    // Use the active Rust toolchain's host target for both the cdylib and schema-host so they
    // always match ABIs (e.g. MSVC vs GNU on Windows), ignore any `.cargo/config.toml`
    // `build.target`, and share Cargo's release cache with desktop builds on matching hosts.
    val hostTarget = rustcHostTarget()
    val library =
      builtFile(
        cargoBuild(hostTarget, "cdylib"),
        hostLibraryFileName(libraryName.get(), hostTarget),
      )

    val hostBinary = ensureSchemaHostBinary(hostTarget)
    val output = schemaFile.get().asFile
    output.parentFile.mkdirs()
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      executable(hostBinary.absolutePath)
      args(library.absolutePath, entrySymbol.get(), output.absolutePath)
      environment(cargoEnvironment.get())
    }
  }

  private fun rustcHostTarget(): String {
    val output = ByteArrayOutputStream()
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      executable(rustcExecutable())
      args("-vV")
      environment(cargoEnvironment.get())
      standardOutput = output
    }
    return output
      .toString(Charsets.UTF_8)
      .lineSequence()
      .firstNotNullOfOrNull { line -> line.removePrefix("host:").takeIf { it != line }?.trim() }
      ?.takeIf { it.isNotEmpty() }
      ?: throw GradleException("Could not determine the Rust host target from `rustc -vV`.")
  }

  private fun ensureSchemaHostBinary(hostTarget: String): File {
    val dir = hostDirectory.get().asFile
    dir.mkdirs()
    val binaryName = if ("windows" in hostTarget) "schema-host.exe" else "schema-host"
    val targetDir = dir.resolve("target")
    val binary = targetDir.resolve("$hostTarget/release/$binaryName")
    val source = dir.resolve("schema-host.rs")
    if (!source.isFile || source.readText() != SchemaHostSource) source.writeText(SchemaHostSource)
    val abi = pluginAbiCrate()
    val manifest = dir.resolve("Cargo.toml")
    val manifestText = schemaHostManifest(abi.directory)
    if (!manifest.isFile || manifest.readText() != manifestText) manifest.writeText(manifestText)
    // The plugin's lockfile pins versions that Cargo has already downloaded to build the plugin.
    abi.lockfile.copyTo(dir.resolve("Cargo.lock"), overwrite = true)
    // Build via Cargo from the crate directory so `.cargo/config.toml`, `CARGO_TARGET_*_LINKER`,
    // and incremental caching are all handled by Cargo.
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      executable(cargoExecutable())
      args(
        "build",
        "--release",
        "--offline",
        "--target",
        hostTarget,
        "--manifest-path",
        manifest.absolutePath,
        "--target-dir",
        targetDir.absolutePath,
      )
      environment(cargoEnvironment.get())
    }
    return binary
  }

  /** Asks Cargo which plugin ABI crate the plugin builds with, and where its source is. */
  private fun pluginAbiCrate(): PluginAbiCrate {
    val output = ByteArrayOutputStream()
    val selectedFeatures = features.get().sorted()
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      executable(cargoExecutable())
      args("metadata", "--format-version", "1", "--offline")
      if (noDefaultFeatures.get()) args("--no-default-features")
      if (selectedFeatures.isNotEmpty()) args("--features", selectedFeatures.joinToString(","))
      environment(cargoEnvironment.get())
      standardOutput = output
    }
    return findPluginAbiCrate(output.toString(Charsets.UTF_8))
      ?: throw GradleException(
        "The crate in ${crateDirectory.get().asFile.path} doesn't depend on mln-rs-plugin-c, which " +
          "connects a plugin to the map engine. Add it to Cargo.toml.",
      )
  }

  private companion object {
    fun schemaHostManifest(abiDirectory: String): String =
      """
      |[package]
      |name = "map-plugin-schema-host"
      |version = "0.0.0"
      |edition = "2021"
      |publish = false
      |
      |[workspace]
      |
      |[[bin]]
      |name = "schema-host"
      |path = "schema-host.rs"
      |
      |[dependencies]
      |mln_plugin_abi = { package = "$PluginAbiPackage", path = '$abiDirectory' }
      |"""
        .trimMargin()

    val SchemaHostSource: String by lazy {
      val resource = "/org/maplibre/compose/gradle/schema-host.rs"
      checkNotNull(DumpPluginSchemaTask::class.java.getResourceAsStream(resource)) {
          "The org.maplibre.compose Gradle plugin is missing its resource $resource."
        }
        .use { it.readBytes().decodeToString() }
    }
  }
}
