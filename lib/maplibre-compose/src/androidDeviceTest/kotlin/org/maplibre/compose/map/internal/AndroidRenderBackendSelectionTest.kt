package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import org.maplibre.compose.map.RenderBackend

class AndroidRenderBackendSelectionTest {
  private val bothBackends = setOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl)

  @Test
  fun the_default_backend_is_vulkan_only_where_the_device_has_vulkan_1_1() {
    for ((hasVulkan11, expected) in
      listOf(true to MapRenderBackend.Vulkan, false to MapRenderBackend.OpenGl)) {
      val selection = selectAndroidRenderBackend(bothBackends, null, hasVulkan11)
      assertEquals(expected, selection.bridge.producer, "with Vulkan 1.1: $hasVulkan11")
    }
  }

  @Test
  fun a_requested_backend_is_kept_without_vulkan_1_1() {
    val selection = selectAndroidRenderBackend(bothBackends, RenderBackend.Vulkan, false)
    assertEquals(MapRenderBackend.Vulkan, selection.bridge.producer)
  }
}
