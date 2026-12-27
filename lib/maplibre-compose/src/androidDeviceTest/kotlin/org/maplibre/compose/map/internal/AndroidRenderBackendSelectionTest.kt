package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.maplibre.compose.map.RenderBackend
import org.maplibre.nativeffi.Status

class AndroidRenderBackendSelectionTest {
  private val bothBackends = setOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl)

  @Test
  fun only_devices_with_vulkan_1_1_let_the_runtime_choose() {
    for ((hasVulkan11, expected) in listOf(true to null, false to MapRenderBackend.OpenGl)) {
      val selection = selectAndroidRenderBackend(bothBackends, null, hasVulkan11)
      assertEquals(expected, selection.backend, "with Vulkan 1.1: $hasVulkan11")
    }
  }

  @Test
  fun a_requested_backend_is_kept_without_vulkan_1_1() {
    val selection = selectAndroidRenderBackend(bothBackends, RenderBackend.Vulkan, false)
    assertEquals(MapRenderBackend.Vulkan, selection.backend)
  }

  @Test
  fun explicit_vulkan_and_unrelated_failures_leave_the_default_alone() {
    val loss = RecoverableFrameException("Lost", null, Status.TARGET_LOST)
    val requested = selectAndroidRenderBackend(bothBackends, RenderBackend.Vulkan, true)
    val automatic = selectAndroidRenderBackend(bothBackends, null, true)
    assertFalse(requested.fallBackAfterLoss(loss, MapRenderBackend.Vulkan))
    assertFalse(automatic.fallBackAfterLoss(loss, MapRenderBackend.OpenGl))
    assertFalse(
      automatic.fallBackAfterLoss(
        RecoverableFrameException("TARGET_LOST", null),
        MapRenderBackend.Vulkan,
      ),
    )
    assertFalse(androidVulkanFailed)
  }
}
