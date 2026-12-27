package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.maplibre.compose.map.RenderBackend
import org.maplibre.nativeffi.Status

class AndroidRenderBackendSelectionTest {
  private val bothBackends = setOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl)

  @Test
  fun the_default_follows_the_runtime_on_vulkan_1_1_devices() {
    for (backend in bothBackends) {
      val selection = selectAndroidRenderBackend(bothBackends, null, true) { backend.ffi }
      assertEquals(backend, selection.backend)
    }
  }

  @Test
  fun devices_without_vulkan_1_1_and_explicit_requests_skip_the_runtime_default() {
    val automatic = selectAndroidRenderBackend(bothBackends, null, false) { error("No Vulkan 1.1") }
    assertEquals(MapRenderBackend.OpenGl, automatic.backend)
    val requested =
      selectAndroidRenderBackend(bothBackends, RenderBackend.Vulkan, false) {
        error("Explicit Vulkan")
      }
    assertEquals(MapRenderBackend.Vulkan, requested.backend)
  }

  @Test
  fun explicit_vulkan_and_unrelated_failures_leave_the_default_alone() {
    val loss = RecoverableFrameException("Lost", null, Status.TARGET_LOST)
    val requested = selectAndroidRenderBackend(bothBackends, RenderBackend.Vulkan, true)
    val automatic =
      selectAndroidRenderBackend(bothBackends, null, true) { MapRenderBackend.Vulkan.ffi }
    val openGl =
      selectAndroidRenderBackend(bothBackends, null, true) { MapRenderBackend.OpenGl.ffi }
    assertFalse(openGl.fallBackAfterLoss(loss))
    assertFalse(requested.fallBackAfterLoss(loss))
    assertFalse(automatic.fallBackAfterLoss(RecoverableFrameException("TARGET_LOST", null)))
    assertFalse(androidVulkanFailed)
  }
}
