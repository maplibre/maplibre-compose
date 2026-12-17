package org.maplibre.compose.gradle.internal

import dev.nucleusframework.desktop.application.tasks.AbstractJLinkTask
import dev.nucleusframework.desktop.application.tasks.AbstractJPackageTask
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.withType

/**
 * Configures Nucleus desktop packaging tasks (`jpackage` and `jlink`). In a file of its own so that
 * modules without the Nucleus Gradle plugin never load its classes.
 */
internal object NucleusIntegration {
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
