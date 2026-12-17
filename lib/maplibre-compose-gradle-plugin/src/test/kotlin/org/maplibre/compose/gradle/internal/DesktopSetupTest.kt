package org.maplibre.compose.gradle.internal

import dev.nucleusframework.NucleusExtension
import dev.nucleusframework.desktop.application.tasks.AbstractJLinkTask as NucleusJLinkTask
import dev.nucleusframework.desktop.application.tasks.AbstractJPackageTask as NucleusJPackageTask
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.Project
import org.gradle.api.internal.project.ProjectInternal
import org.gradle.api.tasks.JavaExec
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.compose.ComposeExtension
import org.jetbrains.compose.desktop.DesktopExtension
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask as ComposeJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask as ComposeJPackageTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.maplibre.compose.gradle.DesktopOptions

class DesktopSetupTest {
  @Test
  fun compose_macos_packaging_adds_lwjgl_flag_and_respects_options() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
    project.pluginManager.apply("org.jetbrains.compose")
    val options = createOptions(project)
    DesktopSetup.configure(project, options, osName = "Mac OS X")
    configureComposeApp(project)

    (project as ProjectInternal).evaluate()

    val jpackages = project.tasks.withType(ComposeJPackageTask::class.java).toList()
    assertTrue(jpackages.isNotEmpty())

    for (jpackage in jpackages) {
      assertTrue(DesktopSetup.NativeAccessFlag in jpackage.launcherJvmArgs.get())
      assertTrue(DesktopSetup.LwjglNoHashChecksFlag in jpackage.launcherJvmArgs.get())
    }

    options.configurePackaging.set(false)
    for (jpackage in jpackages) {
      assertTrue(DesktopSetup.NativeAccessFlag in jpackage.launcherJvmArgs.get())
      assertFalse(DesktopSetup.LwjglNoHashChecksFlag in jpackage.launcherJvmArgs.get())
    }

    options.configurePackaging.set(true)
    options.enableNativeAccess.set(false)
    for (jpackage in jpackages) {
      assertFalse(DesktopSetup.NativeAccessFlag in jpackage.launcherJvmArgs.get())
      assertTrue(DesktopSetup.LwjglNoHashChecksFlag in jpackage.launcherJvmArgs.get())
    }
  }

  @Test
  fun nucleus_macos_packaging_adds_lwjgl_flag_and_respects_options() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("dev.nucleusframework")
    val options = createOptions(project)
    DesktopSetup.configure(project, options, osName = "Mac OS X")
    configureNucleusApp(project)

    (project as ProjectInternal).evaluate()

    val jpackage = project.tasks.named("createDistributable", NucleusJPackageTask::class.java).get()

    assertTrue(DesktopSetup.NativeAccessFlag in jpackage.launcherJvmArgs.get())
    assertTrue(DesktopSetup.LwjglNoHashChecksFlag in jpackage.launcherJvmArgs.get())

    options.configurePackaging.set(false)
    assertFalse(DesktopSetup.LwjglNoHashChecksFlag in jpackage.launcherJvmArgs.get())
  }

  @Test
  fun non_macos_packaging_omits_lwjgl_flag() {
    for (osName in listOf("Linux", "Windows 11")) {
      val composeProject = ProjectBuilder.builder().build()
      composeProject.pluginManager.apply("org.jetbrains.kotlin.jvm")
      composeProject.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
      composeProject.pluginManager.apply("org.jetbrains.compose")
      DesktopSetup.configure(composeProject, createOptions(composeProject), osName = osName)
      configureComposeApp(composeProject)
      (composeProject as ProjectInternal).evaluate()

      val composeJpackages = composeProject.tasks.withType(ComposeJPackageTask::class.java).toList()
      assertTrue(composeJpackages.isNotEmpty())
      for (composeJpackage in composeJpackages) {
        assertTrue(DesktopSetup.NativeAccessFlag in composeJpackage.launcherJvmArgs.get())
        assertFalse(DesktopSetup.LwjglNoHashChecksFlag in composeJpackage.launcherJvmArgs.get())
      }

      val nucleusProject = ProjectBuilder.builder().build()
      nucleusProject.pluginManager.apply("org.jetbrains.kotlin.jvm")
      nucleusProject.pluginManager.apply("dev.nucleusframework")
      DesktopSetup.configure(nucleusProject, createOptions(nucleusProject), osName = osName)
      configureNucleusApp(nucleusProject)
      (nucleusProject as ProjectInternal).evaluate()

      val nucleusJpackage =
        nucleusProject.tasks.named("createDistributable", NucleusJPackageTask::class.java).get()
      assertTrue(DesktopSetup.NativeAccessFlag in nucleusJpackage.launcherJvmArgs.get())
      assertFalse(DesktopSetup.LwjglNoHashChecksFlag in nucleusJpackage.launcherJvmArgs.get())
    }
  }

  @Test
  fun linux_packaging_adds_location_jlink_module_when_location_is_on_classpath() {
    val root = ProjectBuilder.builder().withName("root").build()
    val location = ProjectBuilder.builder().withName("location").withParent(root).build()
    location.group = PluginInfo.Group
    location.pluginManager.apply("java-library")

    val common = ProjectBuilder.builder().withName("common").withParent(root).build()
    common.pluginManager.apply("java-library")
    common.dependencies.add("api", location)

    val composeApp = ProjectBuilder.builder().withName("compose-app").withParent(root).build()
    composeApp.pluginManager.apply("org.jetbrains.kotlin.jvm")
    composeApp.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
    composeApp.pluginManager.apply("org.jetbrains.compose")
    composeApp.dependencies.add("implementation", common)
    val composeOptions = createOptions(composeApp)
    DesktopSetup.configure(composeApp, composeOptions, osName = "Linux")
    configureComposeApp(composeApp)

    val nucleusApp = ProjectBuilder.builder().withName("nucleus-app").withParent(root).build()
    nucleusApp.pluginManager.apply("org.jetbrains.kotlin.jvm")
    nucleusApp.pluginManager.apply("dev.nucleusframework")
    nucleusApp.dependencies.add("implementation", common)
    val nucleusOptions = createOptions(nucleusApp)
    DesktopSetup.configure(nucleusApp, nucleusOptions, osName = "Linux")
    configureNucleusApp(nucleusApp)

    val macosApp = ProjectBuilder.builder().withName("macos-app").withParent(root).build()
    macosApp.pluginManager.apply("org.jetbrains.kotlin.jvm")
    macosApp.pluginManager.apply("dev.nucleusframework")
    macosApp.dependencies.add("implementation", common)
    DesktopSetup.configure(macosApp, createOptions(macosApp), osName = "Mac OS X")
    configureNucleusApp(macosApp)

    val plainApp = ProjectBuilder.builder().withName("plain-app").withParent(root).build()
    plainApp.pluginManager.apply("org.jetbrains.kotlin.jvm")
    plainApp.pluginManager.apply("dev.nucleusframework")
    DesktopSetup.configure(plainApp, createOptions(plainApp), osName = "Linux")
    configureNucleusApp(plainApp)

    (location as ProjectInternal).evaluate()
    (common as ProjectInternal).evaluate()
    (composeApp as ProjectInternal).evaluate()
    (nucleusApp as ProjectInternal).evaluate()
    (macosApp as ProjectInternal).evaluate()
    (plainApp as ProjectInternal).evaluate()

    val composeJlink =
      composeApp.tasks.named("createRuntimeImage", ComposeJLinkTask::class.java).get()
    assertTrue(DesktopSetup.LocationLinuxJlinkModule in composeJlink.modules.get())
    composeOptions.configurePackaging.set(false)
    assertFalse(DesktopSetup.LocationLinuxJlinkModule in composeJlink.modules.get())

    val nucleusJlink =
      nucleusApp.tasks.named("createRuntimeImage", NucleusJLinkTask::class.java).get()
    assertTrue(DesktopSetup.LocationLinuxJlinkModule in nucleusJlink.modules.get())
    nucleusOptions.configurePackaging.set(false)
    assertFalse(DesktopSetup.LocationLinuxJlinkModule in nucleusJlink.modules.get())

    val macosJlink = macosApp.tasks.named("createRuntimeImage", NucleusJLinkTask::class.java).get()
    assertFalse(DesktopSetup.LocationLinuxJlinkModule in macosJlink.modules.get())

    val plainJlink = plainApp.tasks.named("createRuntimeImage", NucleusJLinkTask::class.java).get()
    assertFalse(DesktopSetup.LocationLinuxJlinkModule in plainJlink.modules.get())
  }

  @Test
  fun linux_kmp_custom_jvm_target_adds_location_jlink_module() {
    val root = ProjectBuilder.builder().withName("root-kmp").build()
    val location = ProjectBuilder.builder().withName("location").withParent(root).build()
    location.group = PluginInfo.Group
    location.pluginManager.apply("java-library")

    val kmpApp = ProjectBuilder.builder().withName("kmp-app").withParent(root).build()
    kmpApp.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    kmpApp.pluginManager.apply("dev.nucleusframework")
    DesktopSetup.configure(kmpApp, createOptions(kmpApp), osName = "Linux")
    val kotlin = kmpApp.extensions.getByType(KotlinMultiplatformExtension::class.java)
    val desktop = kotlin.jvm("desktop")
    kotlin.sourceSets.named("desktopMain") { dependencies { implementation(location) } }
    val nucleus = kmpApp.extensions.getByType(NucleusExtension::class.java)
    nucleus.application {
      from(desktop)
      mainClass = "com.example.MainKt"
    }

    (location as ProjectInternal).evaluate()
    (kmpApp as ProjectInternal).evaluate()

    val jlink = kmpApp.tasks.named("createRuntimeImage", NucleusJLinkTask::class.java).get()
    assertTrue(DesktopSetup.LocationLinuxJlinkModule in jlink.modules.get())
  }

  @Test
  fun nucleus_with_compose_hot_reload_passes_native_access_to_hot_run() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
    project.pluginManager.apply("org.jetbrains.compose")
    project.pluginManager.apply("dev.nucleusframework")
    val options = createOptions(project)
    DesktopSetup.configure(project, options, osName = "Mac OS X")
    configureNucleusApp(project)

    (project as ProjectInternal).evaluate()

    val hotRun = project.tasks.named("hotRun", JavaExec::class.java).get()
    val maplibreProviders =
      hotRun.jvmArgumentProviders.filter {
        it.javaClass.name.startsWith("org.maplibre.compose.gradle")
      }
    assertTrue(
      DesktopSetup.NativeAccessFlag in maplibreProviders.flatMap { it.asArguments() },
    )

    options.enableNativeAccess.set(false)
    assertFalse(
      DesktopSetup.NativeAccessFlag in maplibreProviders.flatMap { it.asArguments() },
    )
  }

  private fun createOptions(project: Project): DesktopOptions =
    project.objects.newInstance(DesktopOptions::class.java).apply {
      enableNativeAccess.convention(true)
      configurePackaging.convention(true)
    }

  private fun configureComposeApp(project: Project) {
    val compose = project.extensions.getByType(ComposeExtension::class.java)
    val desktop = compose.extensions.getByType(DesktopExtension::class.java)
    desktop.application { mainClass = "com.example.MainKt" }
  }

  private fun configureNucleusApp(project: Project) {
    val nucleus = project.extensions.getByType(NucleusExtension::class.java)
    nucleus.application { mainClass = "com.example.MainKt" }
  }
}
