package org.maplibre.compose.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.gradle.testfixtures.ProjectBuilder

class MaplibreComposeGradlePluginTest {
  @Test
  fun applying_the_plugin_adds_nothing_until_map_plugin_is_configured() {
    val project = ProjectBuilder.builder().build()
    val before = project.tasks.names.toSet()
    project.pluginManager.apply("org.maplibre.compose")
    assertEquals(before, project.tasks.names.toSet())

    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    extension.mapPlugin { packageName.set("com.example.map") }
    assertNotNull(project.tasks.findByName("checkMapPluginCrate"))
  }

  @Test
  fun map_plugin_blocks_configure_the_same_options() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("org.maplibre.compose")
    val extension = project.extensions.getByType(MaplibreComposeExtension::class.java)
    var first: MapPluginOptions? = null
    extension.mapPlugin { first = this }
    extension.mapPlugin {
      assertTrue(this === first, "A second block should configure the first block's options")
    }
  }
}
