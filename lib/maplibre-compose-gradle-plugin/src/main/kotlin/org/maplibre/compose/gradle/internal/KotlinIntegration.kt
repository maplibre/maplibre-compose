package org.maplibre.compose.gradle.internal

import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.js.KotlinWasmTargetType
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrTarget

/** Adds the plugin to the source sets of a Kotlin Multiplatform or Kotlin/JVM module. */
internal object KotlinIntegration {
  fun configureMultiplatform(tasks: PluginTasks) {
    val project = tasks.project
    val kotlin = project.extensions.getByType<KotlinMultiplatformExtension>()

    val commonSource = tasks.registerSource("common", SourceKind.Common, actual = false)
    val layers = tasks.registerLayerSource()
    kotlin.sourceSets.named("commonMain") {
      this.kotlin.srcDir(commonSource.flatMap { it.outputDirectory })
      this.kotlin.srcDir(layers.flatMap { it.outputDirectory })
    }
    // The common declaration needs no compiled plugin, so an IDE import can generate it.
    project.tasks
      .matching { it.name == "prepareKotlinIdeaImport" }
      .configureEach { dependsOn(commonSource) }

    val cinterop by lazy {
      project.tasks.register<GeneratePluginCinteropTask>("generateMapPluginCinterop") {
        description = "Generates the C interop bindings of the map plugin's entry function."
        tasks.configureSource(this)
        definitionFile.set(
          tasks.generated("cinterop").zip(tasks.extension.libraryName) { directory, name ->
            directory.file("$name.def")
          },
        )
        headerDirectory.set(tasks.generated("cinterop/headers"))
      }
    }

    kotlin.targets.configureEach {
      val target = this
      // Each target declares the property in its own source set, because a shared source set
      // such as appleMain can't see a target's C interop bindings without commonization.
      fun mainSourceSet(configure: KotlinSourceSet.() -> Unit) {
        kotlin.sourceSets.matching { it.name == "${target.name}Main" }.configureEach(configure)
      }
      when {
        target.platformType == KotlinPlatformType.jvm -> {
          val source = tasks.registerSource(target.name, SourceKind.Jvm, actual = true)
          val build = tasks.registerDesktopBuild(target.name)
          mainSourceSet {
            this.kotlin.srcDir(source.flatMap { it.outputDirectory })
            resources.srcDir(build.flatMap { it.outputDirectory })
          }
        }
        target.platformType == KotlinPlatformType.androidJvm -> {
          val source = tasks.registerSource(target.name, SourceKind.Android, actual = true)
          mainSourceSet { this.kotlin.srcDir(source.flatMap { it.outputDirectory }) }
        }
        target is KotlinNativeTarget -> {
          val apple = AppleTarget.ofKonanName(target.konanTarget.name) ?: return@configureEach
          val source = tasks.registerSource(target.name, SourceKind.Apple, actual = true)
          mainSourceSet { this.kotlin.srcDir(source.flatMap { it.outputDirectory }) }
          val libraryDirectory = tasks.generated("apple/${target.name}")
          val macosHost = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
          val build =
            project.tasks.register<BuildApplePluginTask>(
              "buildMapPlugin${target.name.capitalized()}",
            ) {
              description = "Builds the map plugin crate for ${target.name}."
              // Kotlin/Native skips Apple cinterop elsewhere, but a task that packs every target,
              // such as an incomplete Kotlin Archive on Linux, still schedules this build.
              onlyIf("Apple targets build only on macOS") { macosHost }
              tasks.configureCargo(this)
              this.target.set(apple)
              entrySymbol.set(tasks.extension.entrySymbol)
              outputDirectory.set(libraryDirectory)
            }
          target.compilations.named("main") {
            cinterops.create("mapPlugin") {
              val settings = this
              definitionFile.set(cinterop.flatMap { it.definitionFile })
              includeDirs(cinterop.flatMap { it.headerDirectory })
              extraOpts("-libraryPath", libraryDirectory.get().asFile.absolutePath)
              project.tasks
                .matching { it.name == settings.interopProcessingTaskName }
                .configureEach {
                  // The definition names the library by file name only, so the task would not
                  // otherwise run again when the library changes.
                  inputs.files(build).withPropertyName("mapPluginLibrary")
                  dependsOn(cinterop)
                }
            }
          }
        }
        isBrowserTarget(target) -> {
          val source = tasks.registerSource(target.name, SourceKind.Web, actual = true)
          mainSourceSet { this.kotlin.srcDir(source.flatMap { it.outputDirectory }) }
        }
      }
    }
  }

  fun configureJvm(tasks: PluginTasks) {
    val kotlin = tasks.project.extensions.getByType<KotlinJvmProjectExtension>()
    val source = tasks.registerSource("jvm", SourceKind.Jvm, actual = false)
    val build = tasks.registerDesktopBuild("jvm")
    val layers = tasks.registerLayerSource()
    kotlin.sourceSets.named("main") {
      this.kotlin.srcDir(source.flatMap { it.outputDirectory })
      this.kotlin.srcDir(layers.flatMap { it.outputDirectory })
      resources.srcDir(build.flatMap { it.outputDirectory })
    }
  }

  private fun isBrowserTarget(target: KotlinTarget): Boolean =
    target is KotlinJsIrTarget && target.wasmTargetType != KotlinWasmTargetType.WASI
}
