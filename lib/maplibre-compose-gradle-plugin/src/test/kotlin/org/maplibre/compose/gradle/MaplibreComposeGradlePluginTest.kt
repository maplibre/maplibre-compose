package org.maplibre.compose.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.testing.Test as GradleTest
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.maplibre.compose.gradle.internal.DesktopPlatform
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

    assertEquals("org.maplibre.compose:maplibre-compose-runtime-linux-x64:$v", ext.runtime.linuxX64)
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-linux-arm64:$v",
      ext.runtime.linuxArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-macos-arm64:$v",
      ext.runtime.macosArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-windows-x64:$v",
      ext.runtime.windowsX64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-windows-arm64:$v",
      ext.runtime.windowsArm64,
    )
    assertEquals(
      "org.maplibre.compose:maplibre-compose-runtime-${DesktopPlatform.current().id}:$v",
      ext.runtime.currentOs,
    )

    assertEquals("org.maplibre.compose:location-runtime-linux:$v", ext.locationRuntime.linux)
    assertEquals("org.maplibre.compose:location-runtime-macos:$v", ext.locationRuntime.macos)
    assertEquals("org.maplibre.compose:location-runtime-windows:$v", ext.locationRuntime.windows)
    assertEquals("org.maplibre.compose:location-runtime-gms:$v", ext.locationRuntime.gms)
    assertEquals("org.maplibre.compose:location-runtime-hms:$v", ext.locationRuntime.hms)
    assertEquals(
      "org.maplibre.compose:location-runtime-${DesktopPlatform.current().os}:$v",
      ext.locationRuntime.currentOs,
    )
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
  fun layersBlockEnablesGenerationAndAndroidDefaultsToSupportedAbis() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val ext = project.extensions.getByType(MaplibreComposeExtension::class.java)

    lateinit var options: MapPluginOptions
    ext.mapPlugin {
      options = this
      packageName.set("com.example.map")
    }
    assertFalse(options.layers.generate.get())
    assertEquals(listOf("arm64-v8a", "armeabi-v7a", "x86_64"), options.android.abis.get())

    ext.mapPlugin { layers { dpProperties.add("example-radius") } }
    assertTrue(options.layers.generate.get())

    ext.mapPlugin { layers { generate.set(false) } }
    assertFalse(options.layers.generate.get())
  }
}
