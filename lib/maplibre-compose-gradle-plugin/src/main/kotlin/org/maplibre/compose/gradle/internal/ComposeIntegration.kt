package org.maplibre.compose.gradle.internal

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.withType
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

/**
 * Configures Compose Desktop packaging tasks (`jpackage` and `jlink`). In a file of its own so that
 * modules without the Compose Multiplatform Gradle plugin never load its classes.
 */
internal object ComposeIntegration {
  fun configure(
    project: Project,
    packagingJvmArgs: Provider<List<String>>,
    jlinkModules: Provider<List<String>>,
  ) {
    project.tasks.withType<AbstractJPackageTask>().configureEach {
      launcherJvmArgs.addAll(packagingJvmArgs)
    }
    project.tasks.withType<AbstractJLinkTask>().configureEach { modules.addAll(jlinkModules) }
  }
}
