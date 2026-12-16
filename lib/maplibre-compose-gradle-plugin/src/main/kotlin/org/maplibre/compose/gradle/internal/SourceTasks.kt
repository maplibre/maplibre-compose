package org.maplibre.compose.gradle.internal

import java.util.Base64
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/** The properties that describe the plugin to the tasks that generate sources for it. */
@DisableCachingByDefault(because = "Abstract base task; concrete source generators are cacheable.")
internal abstract class PluginSourceTask : DefaultTask() {
  @get:Input abstract val packageName: Property<String>

  @get:Input abstract val propertyName: Property<String>

  @get:Input abstract val libraryName: Property<String>

  @get:Input abstract val entrySymbol: Property<String>

  @get:Input abstract val publicApi: Property<Boolean>

  @get:Input abstract val optInAnnotations: SetProperty<String>

  @get:Internal
  protected val spec: PluginSourceSpec
    get() =
      PluginSourceSpec(
        packageName = packageName.get(),
        propertyName = propertyName.get(),
        libraryName = libraryName.get(),
        entrySymbol = entrySymbol.get(),
        publicApi = publicApi.get(),
        optInAnnotations = optInAnnotations.get(),
      )
}

/** Generates the Kotlin source that declares the plugin property for one platform. */
@CacheableTask
internal abstract class GeneratePluginSourceTask : PluginSourceTask() {
  @get:Input abstract val kind: Property<SourceKind>

  /** Whether the property implements an `expect` declaration. */
  @get:Input abstract val actual: Property<Boolean>

  /** The plugin's WebAssembly module, for [SourceKind.Web]. */
  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val wasmFile: RegularFileProperty

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val spec = spec
    val wasmBase64 =
      wasmFile.orNull?.asFile?.let { Base64.getEncoder().encodeToString(it.readBytes()) }
    val output = outputDirectory.get().asFile
    output.deleteRecursively()
    val file = output.resolve("${spec.packageName.replace('.', '/')}/${spec.propertyName}.kt")
    file.parentFile.mkdirs()
    file.writeText(pluginSource(spec, kind.get(), actual.get(), wasmBase64))
  }
}

/** Generates the C interop definition and header that bind the plugin's entry function. */
@CacheableTask
internal abstract class GeneratePluginCinteropTask : PluginSourceTask() {
  @get:OutputFile abstract val definitionFile: RegularFileProperty

  @get:OutputDirectory abstract val headerDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val spec = spec
    definitionFile.get().asFile.writeText(cinteropDefinition(spec))
    val headers = headerDirectory.get().asFile
    headers.deleteRecursively()
    headers.mkdirs()
    headers.resolve(spec.headerFileName).writeText(entryHeader(spec))
  }
}

/** Generates a composable and its builder for each layer type the plugin registers. */
@CacheableTask
internal abstract class GenerateLayerSourceTask : DefaultTask() {
  @get:Input abstract val generate: Property<Boolean>

  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val schemaFile: RegularFileProperty

  @get:Input abstract val packageName: Property<String>

  @get:Input abstract val publicApi: Property<Boolean>

  @get:Input abstract val optInAnnotations: SetProperty<String>

  @get:Input abstract val dpProperties: SetProperty<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val output = outputDirectory.get().asFile
    output.deleteRecursively()
    if (!generate.get()) return
    val layers = parseLayerSchemas(schemaFile.get().asFile.readText())
    val dp = dpProperties.get()
    dpPropertiesProblem(layers, dp)?.let { throw GradleException(it) }
    val duplicateNames = layers.groupBy { layerBaseName(it.type) }.filterValues { it.size > 1 }
    if (duplicateNames.isNotEmpty()) {
      val conflicts =
        duplicateNames.entries.joinToString("; ") { (base, conflicting) ->
          "${base}Layer (${conflicting.joinToString { it.type }})"
        }
      throw GradleException(
        "Multiple plugin layer types map to the same generated composable name: $conflicts.",
      )
    }
    val directory = output.resolve(packageName.get().replace('.', '/'))
    directory.mkdirs()
    for (layer in layers) {
      val source =
        try {
          layerSource(
            packageName.get(),
            layer,
            dp,
            publicApi = publicApi.get(),
            optInAnnotations = optInAnnotations.get(),
          )
        } catch (error: IllegalArgumentException) {
          throw GradleException(error.message.orEmpty(), error)
        }
      directory.resolve("${layerBaseName(layer.type)}Layer.kt").writeText(source)
    }
  }
}
