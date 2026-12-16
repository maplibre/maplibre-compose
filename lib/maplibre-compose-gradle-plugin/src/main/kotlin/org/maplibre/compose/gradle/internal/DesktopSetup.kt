package org.maplibre.compose.gradle.internal

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.application.CreateStartScripts
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.jvm.tasks.KotlinJvmTest
import org.maplibre.compose.gradle.DesktopOptions

/**
 * Configures `--enable-native-access=ALL-UNNAMED` lazily on desktop JVM execution, test, start
 * script, and Compose Desktop packaging tasks when a module has a JVM target.
 */
internal object DesktopSetup {
  const val NativeAccessFlag: String = "--enable-native-access=ALL-UNNAMED"

  fun configure(project: Project, options: DesktopOptions) {
    val argumentProvider = NativeAccessArgumentProvider(options.enableNativeAccess)
    var hasJvmTarget = false
    var javaExecConfigured = false

    fun configureJavaExec() {
      if (javaExecConfigured) return
      javaExecConfigured = true
      project.tasks.withType<JavaExec>().configureEach {
        jvmArgumentProviders.add(argumentProvider)
      }
    }

    project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
      hasJvmTarget = true
      configureJavaExec()
      project.tasks.withType<Test>().configureEach { jvmArgumentProviders.add(argumentProvider) }
    }
    project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
      val kotlin = project.extensions.getByType<KotlinMultiplatformExtension>()
      kotlin.targets
        .matching { it.platformType == KotlinPlatformType.jvm }
        .configureEach {
          hasJvmTarget = true
          configureJavaExec()
        }
      project.tasks.withType<KotlinJvmTest>().configureEach {
        jvmArgumentProviders.add(argumentProvider)
      }
    }
    project.pluginManager.withPlugin("application") {
      project.afterEvaluate {
        if (hasJvmTarget && options.enableNativeAccess.get()) {
          project.tasks.withType<CreateStartScripts>().configureEach {
            val current = defaultJvmOpts?.toList().orEmpty()
            if (NativeAccessFlag !in current) {
              defaultJvmOpts = current + NativeAccessFlag
            }
          }
        }
      }
    }
    project.pluginManager.withPlugin("org.jetbrains.compose") {
      // Compose registers its jpackage tasks in its own afterEvaluate and calls
      // launcherJvmArgs.set in their registration actions. Registering this afterEvaluate inside
      // withPlugin ensures our configureEach runs after Compose's set, regardless of plugin order.
      project.afterEvaluate {
        if (hasJvmTarget) {
          ComposeIntegration.configure(project, options.enableNativeAccess)
        }
      }
    }
  }
}

private class NativeAccessArgumentProvider(@get:Input val enabled: Provider<Boolean>) :
  CommandLineArgumentProvider {
  override fun asArguments(): Iterable<String> =
    if (enabled.get()) listOf(DesktopSetup.NativeAccessFlag) else emptyList()
}
