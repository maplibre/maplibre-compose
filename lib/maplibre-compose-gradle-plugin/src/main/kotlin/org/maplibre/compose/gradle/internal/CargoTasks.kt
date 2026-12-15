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
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/**
 * Lets one Cargo build run at a time. Builds of one crate share a target directory, which Cargo
 * locks, so running them in parallel only makes each wait for the other.
 */
internal abstract class CargoBuildService : BuildService<BuildServiceParameters.None>

private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", true)

/**
 * The Cargo executable: `$CARGO`, the first `cargo` on the `PATH`, or else rustup's and Homebrew's
 * install locations, which a Gradle daemon started from an IDE often doesn't have on its `PATH`.
 */
internal fun cargoExecutable(): String {
  System.getenv("CARGO")
    ?.takeIf { File(it).canExecute() }
    ?.let {
      return it
    }
  val binaryName = if (isWindows()) "cargo.exe" else "cargo"
  val onPath =
    System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).filter(String::isNotBlank).map {
      File(it, binaryName)
    }
  val home = System.getProperty("user.home")
  val wellKnown =
    listOf("$home/.cargo/bin", "/opt/homebrew/bin", "/usr/local/bin").map { File(it, binaryName) }
  return (onPath + wellKnown).firstOrNull { it.isFile && it.canExecute() }?.absolutePath
    ?: throw GradleException(
      "Cargo was not found. Building a map plugin needs a Rust toolchain; install one from " +
        "https://rustup.rs, or set the CARGO environment variable to the cargo executable.",
    )
}

/** Fails the build when `Cargo.lock` takes mln-rs from a revision this library doesn't run. */
@CacheableTask
internal abstract class CheckPluginCrateTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val manifestFile: RegularFileProperty

  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val lockFile: RegularFileProperty

  @get:Input abstract val expectedRevision: Property<String>

  @get:Input abstract val checkRevision: Property<Boolean>

  @get:OutputFile abstract val resultFile: RegularFileProperty

  @TaskAction
  fun check() {
    val lock = lockFile.orNull?.asFile
    if (checkRevision.get() && lock != null) {
      mlnRsRevisionProblem(lock.readText(), expectedRevision.get(), lock.parentFile.path)?.let {
        throw GradleException(it)
      }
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

  @get:Input abstract val checkMlnRsRevision: Property<Boolean>

  @get:Input abstract val expectedMlnRsRevision: Property<String>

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
          "crateDirectory in mapPlugin { }.",
      )
    }
    val targetDirectory = cargoTargetDirectory.get().asFile
    val cargo = cargoExecutable()
    execOperations.exec {
      workingDir(crate)
      executable(cargo)
      args("rustc", "--lib", "--crate-type", crateType, "--release", "--target", rustTarget)
      args("--manifest-path", manifest.absolutePath, "--target-dir", targetDirectory.absolutePath)
      if (locked.get()) args("--locked")
      // A plugin can't unwind into the map engine, and the Apple packaging removes the unwind
      // tables. Set here so the crate's own profile can't turn unwinding back on.
      environment("CARGO_PROFILE_RELEASE_PANIC", "abort")
      environment(cargoEnvironment.get())
      environment(environment)
    }
    if (!locked.get() && checkMlnRsRevision.get()) {
      val lock = findCargoLockFile(crate)
      if (lock != null) {
        mlnRsRevisionProblem(lock.readText(), expectedMlnRsRevision.get(), lock.parentFile.path)
          ?.let { throw GradleException(it) }
      }
    }
    return targetDirectory.resolve("$rustTarget/release")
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
  /** Platform ids, such as `macos-arm64`. */
  @get:Input abstract val platforms: ListProperty<String>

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
    for (platform in platforms.get().map(DesktopPlatform::of)) {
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
  /** ABI ids, such as `arm64-v8a`. */
  @get:Input abstract val abis: ListProperty<String>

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
    for (abi in abis.get().map(AndroidAbi::of)) {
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
    val stamp = "${sha256(archive)} ${entrySymbol.get()}"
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
    val cargo = File(cargoExecutable())
    val rustc = cargo.resolveSibling(cargo.name.replace("cargo", "rustc"))
    val sysrootOutput = ByteArrayOutputStream()
    execOperations.exec {
      workingDir(crateDirectory.get().asFile)
      commandLine(rustc.absolutePath, "--print", "sysroot")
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

  private fun sha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
      "%02x".format(it)
    }
}

/** Builds the plugin as a standalone WebAssembly module. */
@DisableCachingByDefault(
  because = "Cargo performs incremental builds and resolves dependencies outside Gradle inputs.",
)
internal abstract class BuildWasmPluginTask : CargoBuildTask() {
  @get:OutputFile abstract val wasmFile: RegularFileProperty

  @TaskAction
  fun build() {
    val built = builtFile(cargoBuild(WasmRustTarget, "cdylib"), "${libraryName.get()}.wasm")
    built.copyTo(wasmFile.get().asFile, overwrite = true)
  }
}

/**
 * Builds and runs a program that prints the layer types the plugin crate registers, by calling the
 * crate's register function with a registrar that records them.
 */
@DisableCachingByDefault(
  because = "Cargo builds and runs the crate's schema program against local Rust sources.",
)
internal abstract class DumpPluginSchemaTask : CargoBuildTask() {
  /** The crate's public function that registers its plugins with any `PluginRegistrar`. */
  @get:Input abstract val registerFunction: Property<String>

  /** Where the program's package is written. */
  @get:Internal abstract val programDirectory: DirectoryProperty

  @get:OutputFile abstract val schemaFile: RegularFileProperty

  @TaskAction
  fun dump() {
    val crate = crateDirectory.get().asFile
    val lock =
      findCargoLockFile(crate)
        ?: throw GradleException(
          "'${crate.path}' has no Cargo.lock (and no enclosing Cargo workspace lockfile), which " +
            "says where the layer composables' schema program gets mln-rs-plugin from. Run " +
            "`cargo generate-lockfile` there.",
        )
    val program = programDirectory.get().asFile
    program.resolve("src").mkdirs()
    val cargoToml = crate.resolve("Cargo.toml").readText()
    crateTypeForSchemaProblem(cargoToml, crate.path)?.let { throw GradleException(it) }
    val lockText = lock.readText()
    val manifest =
      try {
        schemaManifest(crate.absolutePath, cargoToml, lockText)
      } catch (error: IllegalStateException) {
        throw GradleException(error.message.orEmpty(), error)
      }
    program.resolve("Cargo.toml").writeIfChanged(manifest)
    program
      .resolve("src/main.rs")
      .writeIfChanged(SchemaProgram.replace("REGISTER_FUNCTION", registerFunction.get()))
    // Copy the crate's lock file only when it changed, so warm builds don't make Cargo re-resolve
    // the schema program's lock file on every run.
    val lockSourceCopy = program.resolve("source-Cargo.lock")
    val programLock = program.resolve("Cargo.lock")
    if (!programLock.isFile || !lockSourceCopy.isFile || lockSourceCopy.readText() != lockText) {
      programLock.writeText(lockText)
      lockSourceCopy.writeText(lockText)
    }
    for (name in listOf("rust-toolchain.toml", "rust-toolchain")) {
      crate
        .resolve(name)
        .takeIf { it.isFile }
        ?.let { source ->
          program.resolve(name).writeIfChanged(source.readText())
        }
    }

    val output = ByteArrayOutputStream()
    val cargo = cargoExecutable()
    execOperations.exec {
      workingDir(program)
      executable(cargo)
      args("run", "--quiet", "--manifest-path", program.resolve("Cargo.toml").absolutePath)
      args("--target-dir", cargoTargetDirectory.get().asFile.absolutePath)
      environment(cargoEnvironment.get())
      standardOutput = output
    }
    schemaFile.get().asFile.writeText(output.toString(Charsets.UTF_8))
  }

  /** Keeps the file's timestamp when nothing changed, so that Cargo doesn't rebuild the program. */
  private fun File.writeIfChanged(text: String) {
    if (!isFile || readText() != text) writeText(text)
  }

  private companion object {
    val SchemaProgram: String by lazy {
      val resource = "/org/maplibre/compose/gradle/schema-main.rs"
      checkNotNull(DumpPluginSchemaTask::class.java.getResourceAsStream(resource)) {
          "The org.maplibre.compose Gradle plugin is missing its resource $resource."
        }
        .use { it.readBytes().decodeToString() }
    }
  }
}
