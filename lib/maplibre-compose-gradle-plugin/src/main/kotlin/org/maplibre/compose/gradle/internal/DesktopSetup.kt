package org.maplibre.compose.gradle.internal

import org.gradle.api.Project
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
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
 * Configures desktop JVM native access and packaging tasks lazily when a module has a JVM target.
 */
internal object DesktopSetup {
  const val NativeAccessFlag: String = "--enable-native-access=ALL-UNNAMED"
  const val LwjglNoHashChecksFlag: String = "-Dorg.lwjgl.util.NoHashChecks=true"
  const val LocationLinuxJlinkModule: String = "jdk.security.auth"

  fun configure(
    project: Project,
    options: DesktopOptions,
    osName: String = System.getProperty("os.name").orEmpty(),
  ) {
    val argumentProvider = NativeAccessArgumentProvider(options.enableNativeAccess)
    val isMacos = osName.startsWith("Mac", ignoreCase = true)
    val isLinux = osName.startsWith("Linux", ignoreCase = true)
    val jvmRuntimeConfigurationNames = LinkedHashSet<String>()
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
      jvmRuntimeConfigurationNames.add("runtimeClasspath")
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
          compilations
            .matching { it.name == "main" }
            .configureEach {
              runtimeDependencyConfigurationName?.let(jvmRuntimeConfigurationNames::add)
            }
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
      // Compose registers its jpackage and jlink tasks in its own afterEvaluate and calls .set in
      // their registration actions. Registering this afterEvaluate inside withPlugin ensures our
      // configureEach runs after Compose's set, regardless of plugin order.
      project.afterEvaluate {
        if (hasJvmTarget) {
          ComposeIntegration.configure(
            project,
            packagingJvmArgs(options, isMacos),
            locationJlinkModules(
              project,
              options.configurePackaging,
              jvmRuntimeConfigurationNames,
              isLinux,
            ),
          )
        }
      }
    }
    project.pluginManager.withPlugin("dev.nucleusframework") {
      // Nucleus registers its jpackage and jlink tasks in its own afterEvaluate and calls .set in
      // their registration actions. Registering this afterEvaluate inside withPlugin ensures our
      // configureEach runs after Nucleus's set, regardless of plugin order.
      project.afterEvaluate {
        if (hasJvmTarget) {
          NucleusIntegration.configure(
            project,
            packagingJvmArgs(options, isMacos),
            locationJlinkModules(
              project,
              options.configurePackaging,
              jvmRuntimeConfigurationNames,
              isLinux,
            ),
          )
        }
      }
    }
  }

  private fun packagingJvmArgs(
    options: DesktopOptions,
    isMacos: Boolean,
  ): Provider<List<String>> =
    options.enableNativeAccess.zip(options.configurePackaging) { nativeAccess, packaging ->
      buildList {
        if (nativeAccess) add(NativeAccessFlag)
        if (isMacos && packaging) add(LwjglNoHashChecksFlag)
      }
    }

  private fun locationJlinkModules(
    project: Project,
    configurePackaging: Provider<Boolean>,
    runtimeConfigurationNames: Collection<String>,
    isLinux: Boolean,
  ): Provider<List<String>> {
    val empty = project.provider { emptyList<String>() }
    if (!isLinux) return empty

    val rootComponents =
      runtimeConfigurationNames
        .mapNotNull { name -> project.configurations.findByName(name) }
        .map { config -> config.incoming.resolutionResult.rootComponent }
    if (rootComponents.isEmpty()) return empty

    val hasLocation =
      rootComponents
        .map { root -> root.map(::hasLocationDependency) }
        .reduce { acc, next -> acc.zip(next) { a, b -> a || b } }

    return configurePackaging.flatMap { enabled ->
      if (enabled) {
        hasLocation.map { present ->
          if (present) listOf(LocationLinuxJlinkModule) else emptyList()
        }
      } else {
        empty
      }
    }
  }

  private fun hasLocationDependency(root: ResolvedComponentResult): Boolean {
    val visited = HashSet<ComponentIdentifier>()
    val queue = ArrayDeque<ResolvedComponentResult>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val component = queue.removeFirst()
      if (!visited.add(component.id)) continue
      val module = component.moduleVersion
      if (module != null && isLocationModule(module.group, module.name)) return true
      for (dependency in component.dependencies) {
        if (dependency is ResolvedDependencyResult) {
          queue.add(dependency.selected)
        }
      }
    }
    return false
  }

  private fun isLocationModule(group: String, name: String): Boolean =
    group == PluginInfo.Group && (name == "location" || name == "location-jvm")
}

private class NativeAccessArgumentProvider(@get:Input val enabled: Provider<Boolean>) :
  CommandLineArgumentProvider {
  override fun asArguments(): Iterable<String> =
    if (enabled.get()) listOf(DesktopSetup.NativeAccessFlag) else emptyList()
}
