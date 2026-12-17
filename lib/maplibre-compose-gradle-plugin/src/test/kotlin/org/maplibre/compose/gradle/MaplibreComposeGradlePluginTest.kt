package org.maplibre.compose.gradle

import dev.nucleusframework.NucleusExtension
import dev.nucleusframework.desktop.application.tasks.AbstractJPackageTask as NucleusJPackageTask
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.gradle.api.ProjectConfigurationException
import org.gradle.api.internal.project.ProjectInternal
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.application.CreateStartScripts
import org.gradle.api.tasks.testing.Test as GradleTest
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.compose.ComposeExtension
import org.jetbrains.compose.desktop.DesktopExtension
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask as ComposeJPackageTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.maplibre.compose.gradle.internal.DesktopSetup

class MaplibreComposeGradlePluginTest {
  @Test
  fun applyingPluginAddsNoTasksUntilCargoConfigured() {
    val project = ProjectBuilder.builder().build()
    val before = project.tasks.names.toSet()
    project.pluginManager.apply("org.maplibre.compose")
    assertEquals(before, project.tasks.names.toSet())

    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    extension.mapPlugin { packageName.set("com.example.map") }
    assertNull(project.tasks.findByName("checkMapPluginCrate"))

    extension.mapPlugin { cargo() }
    assertNotNull(project.tasks.findByName("checkMapPluginCrate"))
  }

  @Test
  fun mapPluginWithoutBuildSystemFailsClearly() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("org.maplibre.compose")
    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    extension.mapPlugin { packageName.set("com.example.map") }

    val error =
      assertFailsWith<ProjectConfigurationException> { (project as ProjectInternal).evaluate() }
    assertTrue("cargo()" in error.cause?.message.orEmpty(), error.cause?.message)
  }

  @Test
  fun mapPluginAndCargoBlocksConfigureSameOptions() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    var firstPlugin: MapPluginOptions? = null
    var firstCargo: MapPluginOptions.CargoOptions? = null
    extension.mapPlugin {
      firstPlugin = this
      cargo { firstCargo = this }
    }
    extension.mapPlugin {
      assertTrue(this === firstPlugin, "A second block should configure the first block's options")
      cargo {
        assertTrue(this === firstCargo, "A second cargo block should configure the same options")
      }
    }
  }

  @Test
  fun extensionProvidesTypedVersionMatchedDependencyNotations() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val ext = project.extensions.getByType(MaplibreComposeExtension::class.java)
    val v = ext.version
    assertTrue(v.isNotBlank())

    assertEquals("org.maplibre.compose:maplibre-compose:$v", ext.core)
    assertEquals("org.maplibre.compose:maplibre-compose-material3:$v", ext.material3)
    assertEquals("org.maplibre.compose:maplibre-compose-nucleus:$v", ext.nucleus)
    assertEquals("org.maplibre.compose:location:$v", ext.location)
    assertEquals("org.maplibre.compose:maplibre-compose-extra-plugins:$v", ext.extraPlugins)

    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-linux-x64:$v",
      ext.desktopRuntime.linuxX64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-linux-arm64:$v",
      ext.desktopRuntime.linuxArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-macos-arm64:$v",
      ext.desktopRuntime.macosArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-windows-x64:$v",
      ext.desktopRuntime.windowsX64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-windows-arm64:$v",
      ext.desktopRuntime.windowsArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-${DesktopTarget.current.id}:$v",
      ext.desktopRuntime.currentOs,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-macos-arm64:$v",
      ext.desktopRuntime.forTarget(DesktopTarget.MacosArm64),
    )

    assertEquals("org.maplibre.compose:location-runtime-gms:$v", ext.locationRuntime.gms)
    assertEquals("org.maplibre.compose:location-runtime-hms:$v", ext.locationRuntime.hms)
  }

  @Test
  fun desktopNativeAccessAppliesToJvmTasksAndCanBeDisabled() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("org.maplibre.compose")

    val runTask = project.tasks.register("runDemo", JavaExec::class.java).get()
    val testTask = project.tasks.named("test", GradleTest::class.java).get()

    assertTrue(
      DesktopSetup.NativeAccessFlag in runTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )
    assertTrue(
      DesktopSetup.NativeAccessFlag in testTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )

    val ext = project.extensions.getByType(MaplibreComposeExtension::class.java)
    ext.desktop { enableNativeAccess.set(false) }

    assertFalse(
      DesktopSetup.NativeAccessFlag in runTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )
    assertFalse(
      DesktopSetup.NativeAccessFlag in testTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )
  }

  @Test
  fun desktopNativeAccessAppliesToApplicationStartScripts() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.jvm")
    project.pluginManager.apply("application")
    project.pluginManager.apply("org.maplibre.compose")

    (project as ProjectInternal).evaluate()

    val startScripts = project.tasks.named("startScripts", CreateStartScripts::class.java).get()
    assertTrue(DesktopSetup.NativeAccessFlag in startScripts.defaultJvmOpts?.toList().orEmpty())
  }

  @Test
  fun desktopNativeAccessAppliesOnlyWhenKmpDeclaresJvmTarget() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    project.pluginManager.apply("org.maplibre.compose")

    val execTask = project.tasks.register("someExec", JavaExec::class.java).get()
    assertFalse(
      DesktopSetup.NativeAccessFlag in execTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )

    project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm()
    assertTrue(
      DesktopSetup.NativeAccessFlag in execTask.jvmArgumentProviders.flatMap { it.asArguments() },
    )
  }

  @Test
  fun desktopPackagingAppliesRegardlessOfPluginOrder() {
    val isMacos = System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)

    for (applyMaplibreFirst in listOf(true, false)) {
      val composeProject = ProjectBuilder.builder().build()
      composeProject.pluginManager.apply("org.jetbrains.kotlin.jvm")
      composeProject.pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
      if (applyMaplibreFirst) {
        composeProject.pluginManager.apply("org.maplibre.compose")
        composeProject.pluginManager.apply("org.jetbrains.compose")
      } else {
        composeProject.pluginManager.apply("org.jetbrains.compose")
        composeProject.pluginManager.apply("org.maplibre.compose")
      }
      val compose = composeProject.extensions.getByType(ComposeExtension::class.java)
      compose.extensions.getByType(DesktopExtension::class.java).application {
        mainClass = "com.example.MainKt"
      }
      (composeProject as ProjectInternal).evaluate()

      val composeJpackages = composeProject.tasks.withType(ComposeJPackageTask::class.java).toList()
      assertTrue(composeJpackages.isNotEmpty())
      for (jpackage in composeJpackages) {
        val composeArgs = jpackage.launcherJvmArgs.get()
        assertTrue(DesktopSetup.NativeAccessFlag in composeArgs)
        assertEquals(isMacos, DesktopSetup.LwjglNoHashChecksFlag in composeArgs)
      }

      val nucleusProject = ProjectBuilder.builder().build()
      nucleusProject.pluginManager.apply("org.jetbrains.kotlin.jvm")
      if (applyMaplibreFirst) {
        nucleusProject.pluginManager.apply("org.maplibre.compose")
        nucleusProject.pluginManager.apply("dev.nucleusframework")
      } else {
        nucleusProject.pluginManager.apply("dev.nucleusframework")
        nucleusProject.pluginManager.apply("org.maplibre.compose")
      }
      nucleusProject.extensions.getByType(NucleusExtension::class.java).application {
        mainClass = "com.example.MainKt"
      }
      (nucleusProject as ProjectInternal).evaluate()

      val nucleusRun = nucleusProject.tasks.named("run", JavaExec::class.java).get()
      assertTrue(
        DesktopSetup.NativeAccessFlag in
          nucleusRun.jvmArgumentProviders.flatMap { it.asArguments() },
      )
      val nucleusArgs =
        nucleusProject.tasks
          .named("createDistributable", NucleusJPackageTask::class.java)
          .get()
          .launcherJvmArgs
          .get()
      assertTrue(DesktopSetup.NativeAccessFlag in nucleusArgs)
      assertEquals(isMacos, DesktopSetup.LwjglNoHashChecksFlag in nucleusArgs)
    }
  }

  @Test
  fun generateLayersAndDefaultsWorkCorrectly() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val ext = project.extensions.getByType(MaplibreComposeExtension::class.java)

    lateinit var options: MapPluginOptions
    lateinit var cargo: MapPluginOptions.CargoOptions
    ext.mapPlugin {
      options = this
      packageName.set("com.example.map")
      publicApi.set(true)
      optInAnnotations.add("com.example.ExperimentalApi")
      cargo { cargo = this }
    }
    assertFalse(options.layerOptions.enabled.get())
    assertEquals(AndroidAbi.All, options.android.abis.get())
    assertEquals(setOf(DesktopTarget.current), options.desktop.targets.get())
    assertEquals("release", cargo.profile.get())
    assertTrue(cargo.locked.get())
    assertTrue(cargo.buildStd.get())
    assertTrue(cargo.checkMlnRsRevision.get())
    assertFalse(cargo.noDefaultFeatures.get())
    assertEquals(emptySet(), cargo.features.get())

    // Layer options inherit packageName, publicApi, and optInAnnotations from mapPlugin.
    assertEquals("com.example.map", options.layerOptions.packageName.get())
    assertTrue(options.layerOptions.publicApi.get())
    assertEquals(setOf("com.example.ExperimentalApi"), options.layerOptions.optInAnnotations.get())

    ext.mapPlugin { generateLayers() }
    assertTrue(options.layerOptions.enabled.get())

    ext.mapPlugin {
      generateLayers {
        dpProperties.add("example-radius")
        enabled.set(false)
      }
    }
    assertFalse(options.layerOptions.enabled.get())
    assertEquals(setOf("example-radius"), options.layerOptions.dpProperties.get())
  }
}
