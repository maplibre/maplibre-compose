package org.maplibre.compose.gradle.internal

import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.Variant
import org.gradle.kotlin.dsl.register

/**
 * Adds the plugin's shared libraries to each variant of an Android module. In a file of its own so
 * that modules without the Android Gradle plugin never load its classes.
 */
internal object AndroidIntegration {
  fun configure(tasks: PluginTasks) {
    val project = tasks.project
    // Each Android plugin registers the extension under a type of its own.
    @Suppress("UNCHECKED_CAST")
    val components =
      project.extensions.getByName("androidComponents") as AndroidComponentsExtension<*, *, Variant>
    components.onVariants(components.selector().all()) { variant ->
      // The Kotlin Multiplatform library plugin names its one variant after the source set.
      val name = "android${variant.name.removePrefix("android").capitalized()}"
      val build =
        project.tasks.register<BuildAndroidPluginTask>("buildMapPlugin${name.capitalized()}") {
          description = "Builds the map plugin crate for the ${variant.name} variant."
          tasks.configureCargo(this)
          abis.set(tasks.extension.android.abis)
          minSdk.set(variant.minSdk.apiLevel)
          ndkVersion.set(tasks.extension.android.ndkVersion)
          sdkDirectory.set(components.sdkComponents.sdkDirectory)
        }
      variant.sources.jniLibs?.addGeneratedSourceDirectory(
        build,
        BuildAndroidPluginTask::outputDirectory,
      )
      // A Kotlin Multiplatform module declares the property in its Android source set instead.
      if (!project.pluginManager.hasPlugin("org.jetbrains.kotlin.multiplatform")) {
        val sources = variant.sources.kotlin ?: variant.sources.java
        val source = tasks.registerSource(name, SourceKind.Android, actual = false)
        sources?.addGeneratedSourceDirectory(source, GeneratePluginSourceTask::outputDirectory)
        val layers = tasks.registerLayerSource(name)
        sources?.addGeneratedSourceDirectory(layers, GenerateLayerSourceTask::outputDirectory)
      }
    }
  }
}
