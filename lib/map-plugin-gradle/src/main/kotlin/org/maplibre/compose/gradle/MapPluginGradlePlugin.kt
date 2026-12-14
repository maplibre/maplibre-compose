package org.maplibre.compose.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.create
import org.maplibre.compose.gradle.internal.AndroidAbi
import org.maplibre.compose.gradle.internal.AndroidIntegration
import org.maplibre.compose.gradle.internal.DesktopPlatform
import org.maplibre.compose.gradle.internal.KotlinIntegration
import org.maplibre.compose.gradle.internal.PluginTasks
import org.maplibre.compose.gradle.internal.crateLibraryName
import org.maplibre.compose.gradle.internal.defaultPropertyName

/**
 * The `org.maplibre.compose.map-plugin` Gradle plugin. It builds a MapLibre plugin crate written in
 * Rust for each target of a Kotlin module, packages the binaries with the module, and generates a
 * `MapPlugin` property that loads them. [MapPluginExtension] configures it as `mapPlugin { }`.
 *
 * Apply it to a Kotlin Multiplatform module, or to an Android or Kotlin/JVM module. It supports the
 * targets MapLibre Compose runs on: Android, the desktop JVM, iOS and macOS on ARM64, and the
 * browser as Kotlin/JS or Kotlin/Wasm.
 */
public class MapPluginGradlePlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val extension = project.extensions.create<MapPluginExtension>("mapPlugin")
    extension.crateDirectory.convention(project.layout.projectDirectory.dir("plugin"))
    extension.libraryName.convention(
      project.providers
        .fileContents(extension.crateDirectory.file("Cargo.toml"))
        .asText
        .map { manifest ->
          crateLibraryName(manifest)
            ?: throw GradleException(
              "'${extension.crateDirectory.get().asFile.path}/Cargo.toml' names no library. " +
                "Set mapPlugin.libraryName.",
            )
        }
        .orElse(
          project.provider {
            throw GradleException(
              "No map plugin crate at '${extension.crateDirectory.get().asFile.path}': it has " +
                "no Cargo.toml. Create the crate, or set mapPlugin.crateDirectory.",
            )
          },
        ),
    )
    extension.propertyName.convention(extension.libraryName.map(::defaultPropertyName))
    extension.packageName.convention(
      project.provider {
        throw GradleException(
          "Set mapPlugin.packageName in ${project.path} to the Kotlin package of the " +
            "generated MapPlugin property.",
        )
      },
    )
    extension.entrySymbol.convention("mln_plugin_entry")
    extension.locked.convention(true)
    extension.checkMlnRsRevision.convention(true)
    extension.layers.generate.convention(false)
    extension.layers.registerFunction.convention("register")
    extension.android.abis.convention(AndroidAbi.entries.map { it.id })
    extension.desktop.targets.convention(project.provider { listOf(DesktopPlatform.current().id) })

    val tasks = PluginTasks(project, extension)
    var configured = false
    val plugins = project.pluginManager
    plugins.withPlugin("org.jetbrains.kotlin.multiplatform") {
      configured = true
      KotlinIntegration.configureMultiplatform(tasks)
    }
    plugins.withPlugin("org.jetbrains.kotlin.jvm") {
      configured = true
      KotlinIntegration.configureJvm(tasks)
    }
    AndroidPluginIds.forEach { id ->
      plugins.withPlugin(id) {
        configured = true
        AndroidIntegration.configure(tasks)
      }
    }
    project.afterEvaluate {
      if (!configured) {
        throw GradleException(
          "The org.maplibre.compose.map-plugin plugin found no Kotlin Multiplatform, " +
            "Kotlin/JVM, or Android plugin in ${project.path} to add a map plugin to.",
        )
      }
    }
  }

  private companion object {
    val AndroidPluginIds =
      listOf(
        "com.android.application",
        "com.android.library",
        "com.android.kotlin.multiplatform.library",
      )
  }
}
