package org.maplibre.compose.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.newInstance
import org.maplibre.compose.gradle.internal.AndroidIntegration
import org.maplibre.compose.gradle.internal.DesktopSetup
import org.maplibre.compose.gradle.internal.KotlinIntegration
import org.maplibre.compose.gradle.internal.PluginTasks
import org.maplibre.compose.gradle.internal.crateLibraryName
import org.maplibre.compose.gradle.internal.defaultPropertyName

/**
 * The `org.maplibre.compose` Gradle plugin, which provides version-matched dependency notations,
 * configures desktop JVM native access and packaging, and packages MapLibre plugins when
 * [MaplibreComposeExtension.mapPlugin] is configured.
 *
 * In multi-module builds, declare `org.maplibre.compose` in the same `plugins` classpath scope as
 * the Kotlin, Compose Multiplatform, Nucleus, and Android plugins (for example, declare all of them
 * with `apply false` in the root `build.gradle.kts`, or declare them together in each subproject)
 * so they share a classloader.
 */
public class MaplibreComposeGradlePlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val extension = project.extensions.create<MaplibreComposeExtension>("maplibreCompose")
    extension.desktop.enableNativeAccess.convention(true)
    extension.desktop.configurePackaging.convention(true)
    DesktopSetup.configure(project, extension.desktop)
    extension.enableMapPlugin = {
      project.objects.newInstance<MapPluginOptions>().also { addMapPlugin(project, it) }
    }
  }

  /** Initializes `mapPlugin { }` conventions and validates its configuration after evaluation. */
  private fun addMapPlugin(project: Project, extension: MapPluginOptions) {
    extension.layerOptions = project.objects.newInstance<MapPluginOptions.LayerGenerationOptions>()

    extension.propertyName.convention(extension.libraryName.map(::defaultPropertyName))
    extension.packageName.convention(
      project.provider {
        throw GradleException(
          "Set packageName in mapPlugin { } of ${project.path} to the Kotlin package of the " +
            "generated MapPlugin property.",
        )
      },
    )
    extension.entrySymbol.convention("mln_plugin_entry")
    extension.publicApi.convention(false)

    extension.layerOptions.enabled.convention(false)
    extension.layerOptions.packageName.convention(extension.packageName)
    extension.layerOptions.publicApi.convention(extension.publicApi)
    extension.layerOptions.optInAnnotations.convention(extension.optInAnnotations)

    extension.android.abis.convention(AndroidAbi.All)
    extension.desktop.targets.convention(project.provider { setOf(DesktopTarget.current) })

    var configuredTarget = false
    extension.enableCargo = {
      project.objects.newInstance<MapPluginOptions.CargoOptions>().also { cargo ->
        configureCargo(project, extension, cargo) { configuredTarget = true }
      }
    }

    project.afterEvaluate {
      if (extension.selectedBuildSystem == null) {
        throw GradleException(
          "Configure a build system in mapPlugin { } of ${project.path}, such as cargo().",
        )
      }
      if (!configuredTarget) {
        throw GradleException(
          "mapPlugin { } found no Kotlin Multiplatform, Kotlin/JVM, or Android plugin in " +
            "${project.path} to add a map plugin to.",
        )
      }
    }
  }

  /** Wires Cargo build conventions and tasks into the module's Kotlin and Android targets. */
  private fun configureCargo(
    project: Project,
    extension: MapPluginOptions,
    cargo: MapPluginOptions.CargoOptions,
    onTargetConfigured: () -> Unit,
  ) {
    cargo.crateDirectory.convention(project.layout.projectDirectory.dir("plugin"))
    cargo.locked.convention(true)
    cargo.buildStd.convention(true)
    cargo.profile.convention("release")
    cargo.noDefaultFeatures.convention(false)
    cargo.checkMlnRsRevision.convention(true)

    extension.libraryName.convention(
      project.providers
        .fileContents(cargo.crateDirectory.file("Cargo.toml"))
        .asText
        .map { manifest ->
          crateLibraryName(manifest)
            ?: throw GradleException(
              "'${cargo.crateDirectory.get().asFile.path}/Cargo.toml' names no library. " +
                "Set libraryName in mapPlugin { }.",
            )
        }
        .orElse(
          project.provider {
            throw GradleException(
              "No map plugin crate at '${cargo.crateDirectory.get().asFile.path}': it has " +
                "no Cargo.toml. Create the crate, or set cargo { crateDirectory = ... } in " +
                "mapPlugin { }.",
            )
          },
        ),
    )

    val tasks = PluginTasks(project, extension, cargo)
    val plugins = project.pluginManager
    plugins.withPlugin("org.jetbrains.kotlin.multiplatform") {
      onTargetConfigured()
      KotlinIntegration.configureMultiplatform(tasks)
    }
    plugins.withPlugin("org.jetbrains.kotlin.jvm") {
      onTargetConfigured()
      KotlinIntegration.configureJvm(tasks)
    }
    AndroidPluginIds.forEach { id ->
      plugins.withPlugin(id) {
        onTargetConfigured()
        AndroidIntegration.configure(tasks)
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
