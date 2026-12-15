package org.maplibre.compose.gradle.internal

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.withType
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

/**
 * Passes the native access flag to Compose Desktop packaging tasks (`jpackage`). In a file of its
 * own so that modules without the Compose Multiplatform Gradle plugin never load its classes.
 */
internal object ComposeIntegration {
  fun configure(project: Project, enableNativeAccess: Provider<Boolean>) {
    val args = enableNativeAccess.map { enabled ->
      if (enabled) listOf(DesktopSetup.NativeAccessFlag) else emptyList()
    }
    project.tasks.withType<AbstractJPackageTask>().configureEach { launcherJvmArgs.addAll(args) }
  }
}
