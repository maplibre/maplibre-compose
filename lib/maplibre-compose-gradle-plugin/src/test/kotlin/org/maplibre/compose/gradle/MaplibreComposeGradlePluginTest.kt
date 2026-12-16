package org.maplibre.compose.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.application.CreateStartScripts
import org.gradle.api.tasks.testing.Test as GradleTest
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.maplibre.compose.gradle.internal.DesktopSetup

class MaplibreComposeGradlePluginTest {
  @Test
  fun applyingPluginAddsNoTasksUntilMapPluginConfigured() {
    val project = ProjectBuilder.builder().build()
    val before = project.tasks.names.toSet()
    project.pluginManager.apply("org.maplibre.compose")
    assertEquals(before, project.tasks.names.toSet())

    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    extension.mapPlugin { packageName.set("com.example.map") }
    assertNotNull(project.tasks.findByName("checkMapPluginCrate"))
  }

  @Test
  fun mapPluginBlocksConfigureSameOptions() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    var first: MapPluginOptions? = null
    extension.mapPlugin { first = this }
    extension.mapPlugin {
      assertTrue(this === first, "A second block should configure the first block's options")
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

    (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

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
  fun generateLayersAndDefaultsWorkCorrectly() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val ext = project.extensions.getByType(MaplibreComposeExtension::class.java)

    lateinit var options: MapPluginOptions
    ext.mapPlugin {
      options = this
      packageName.set("com.example.map")
      publicApi.set(true)
      optInAnnotations.add("com.example.ExperimentalApi")
    }
    assertFalse(options.layerOptions.enabled.get())
    assertEquals(AndroidAbi.All, options.android.abis.get())
    assertEquals(setOf(DesktopTarget.current), options.desktop.targets.get())
    assertEquals("release", options.rust.profile.get())
    assertTrue(options.rust.locked.get())
    assertTrue(options.rust.buildStd.get())
    assertTrue(options.rust.checkMlnRsRevision.get())
    assertFalse(options.rust.noDefaultFeatures.get())
    assertEquals(emptySet(), options.rust.features.get())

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
