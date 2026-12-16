package org.maplibre.compose.gradle.internal

import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.registerIfAbsent
import org.maplibre.compose.gradle.MapPluginOptions

/** Registers the tasks that every kind of module shares, and configures the rest alike. */
internal class PluginTasks(
  val project: Project,
  val extension: MapPluginOptions,
  val cargo: MapPluginOptions.CargoOptions,
) {
  private val cargoBuildService =
    project.gradle.sharedServices.registerIfAbsent(
      "mapPluginCargoBuild",
      CargoBuildService::class,
    ) {
      maxParallelUsages.set(1)
    }

  private val checkCrate: TaskProvider<CheckPluginCrateTask> =
    project.tasks.register<CheckPluginCrateTask>("checkMapPluginCrate") {
      group = TaskGroup
      description = "Checks that the map plugin crate builds the mln-rs revision in use."
      crateDirectory.set(cargo.crateDirectory)
      locked.set(cargo.locked)
      features.set(cargo.features)
      noDefaultFeatures.set(cargo.noDefaultFeatures)
      expectedRevision.set(PluginInfo.MlnRsRevision)
      checkRevision.set(cargo.checkMlnRsRevision)
      cargoEnvironment.set(cargo.environment)
      cargoBuildService.set(this@PluginTasks.cargoBuildService)
      usesService(this@PluginTasks.cargoBuildService)
      resultFile.set(generated("checkCrate").map { it.file("result.txt") })
    }

  /** The plugin compiled to WebAssembly, which the Kotlin/JS and Kotlin/Wasm targets share. */
  val buildWasm: TaskProvider<BuildWasmPluginTask> by lazy {
    project.tasks.register<BuildWasmPluginTask>("buildMapPluginWasm") {
      description = "Builds the map plugin crate as a WebAssembly module."
      configureCargo(this)
      wasmFile.set(
        generated("wasm").zip(extension.libraryName) { directory, name ->
          directory.file("$name.wasm")
        },
      )
    }
  }

  /** Prints the crate's layer types, for the tasks that generate their composables. */
  private val dumpSchema: TaskProvider<DumpPluginSchemaTask> by lazy {
    project.tasks.register<DumpPluginSchemaTask>("dumpMapPluginSchema") {
      description = "Reads the layer types that the map plugin crate registers."
      configureCargo(this)
      val enabled = extension.layerOptions.enabled
      onlyIf("generateLayers is enabled in mapPlugin { }") { enabled.get() }
      entrySymbol.set(extension.entrySymbol)
      hostDirectory.set(project.layout.buildDirectory.dir("mapPlugin/schema-host"))
      schemaFile.set(generated("schema").map { it.file("layers.json") })
    }
  }

  /**
   * Registers the task that generates the layer composables, which does nothing unless
   * `generateLayers` is enabled.
   *
   * @param name What the source is for, in the task and directory names. Empty for a module that
   *   generates the composables once.
   */
  fun registerLayerSource(name: String = ""): TaskProvider<GenerateLayerSourceTask> {
    // Registered here, because a task's configuration can't register another task.
    val schema = dumpSchema
    return project.tasks.register<GenerateLayerSourceTask>(
      "generateMapPlugin${name.capitalized()}Layers",
    ) {
      group = TaskGroup
      description = "Generates a composable for each layer type of the map plugin."
      generate.set(extension.layerOptions.enabled)
      schemaFile.set(
        extension.layerOptions.enabled.flatMap { isEnabled ->
          if (isEnabled) schema.flatMap { it.schemaFile } else project.objects.fileProperty()
        },
      )
      packageName.set(extension.layerOptions.packageName)
      publicApi.set(extension.layerOptions.publicApi)
      optInAnnotations.set(extension.layerOptions.optInAnnotations)
      dpProperties.set(extension.layerOptions.dpProperties)
      outputDirectory.set(generated("layers/${name.ifEmpty { "main" }}"))
    }
  }

  /** A directory under the build directory for generated files. Detekt skips `build/generated`. */
  fun generated(name: String): Provider<Directory> =
    project.layout.buildDirectory.dir("generated/mapPlugin/$name")

  fun configureCargo(task: CargoBuildTask, checkCrateDependency: Boolean = true) {
    task.group = TaskGroup
    task.crateDirectory.set(cargo.crateDirectory)
    task.cargoTargetDirectory.set(project.layout.buildDirectory.dir("mapPlugin/cargo"))
    task.libraryName.set(extension.libraryName)
    task.locked.set(cargo.locked)
    task.buildStd.set(cargo.buildStd)
    task.profile.set(cargo.profile)
    task.features.set(cargo.features)
    task.noDefaultFeatures.set(cargo.noDefaultFeatures)
    task.cargoEnvironment.set(cargo.environment)
    task.cargoBuildService.set(cargoBuildService)
    task.usesService(cargoBuildService)
    if (checkCrateDependency) task.dependsOn(checkCrate)
  }

  fun configureSource(task: PluginSourceTask) {
    task.group = TaskGroup
    task.packageName.set(extension.packageName)
    task.propertyName.set(extension.propertyName)
    task.libraryName.set(extension.libraryName)
    task.entrySymbol.set(extension.entrySymbol)
    task.publicApi.set(extension.publicApi)
    task.optInAnnotations.set(extension.optInAnnotations)
  }

  /**
   * Registers the task that generates the plugin property for [kind].
   *
   * @param name What the source is for, such as a target's name, in the task and directory names.
   */
  fun registerSource(
    name: String,
    kind: SourceKind,
    actual: Boolean,
  ): TaskProvider<GeneratePluginSourceTask> {
    // Registered here, because a task's configuration can't register another task.
    val wasm = if (kind == SourceKind.Web) buildWasm else null
    return project.tasks.register<GeneratePluginSourceTask>(
      "generateMapPlugin${name.capitalized()}Source",
    ) {
      description = "Generates the map plugin property for $name."
      configureSource(this)
      this.kind.set(kind)
      this.actual.set(actual)
      if (wasm != null) wasmFile.set(wasm.flatMap { it.wasmFile })
      outputDirectory.set(generated("source/$name"))
    }
  }

  /** Registers the task that packages the desktop libraries as resources of [name]. */
  fun registerDesktopBuild(name: String): TaskProvider<BuildDesktopPluginTask> =
    project.tasks.register<BuildDesktopPluginTask>("buildMapPlugin${name.capitalized()}") {
      description = "Builds the map plugin crate for the desktop JVM."
      configureCargo(this, checkCrateDependency = false)
      dependsOn(
        project.provider {
          if (extension.desktop.prebuiltDirectory.isPresent) emptyList<Any>()
          else listOf(checkCrate)
        },
      )
      platforms.set(extension.desktop.targets)
      prebuiltDirectory.set(extension.desktop.prebuiltDirectory)
      resourceDirectory.set(extension.packageName.map { "${it.replace('.', '/')}/native" })
      outputDirectory.set(generated("resources/$name"))
    }

  companion object {
    const val TaskGroup: String = "map plugin"
  }
}

internal fun String.capitalized(): String = replaceFirstChar { it.uppercaseChar() }
