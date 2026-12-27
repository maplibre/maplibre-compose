package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class SharedVulkanDeviceTest {
  private class Device : AutoCloseable {
    var closes = 0

    override fun close() {
      closes++
    }
  }

  private val shared = SharedVulkanDevice { requested ->
    (requested ?: MapRenderBackend.Vulkan) to Device()
  }

  @Test
  fun explicit_vulkan_cannot_override_the_runtime_default() {
    val devices = SharedVulkanDevice { requested ->
      (requested ?: MapRenderBackend.OpenGl) to Device()
    }
    val (_, explicit) = devices.acquire(MapRenderBackend.Vulkan)
    val (backend, first) = devices.acquire(null)
    val (_, second) = devices.acquire(null)
    assertEquals(MapRenderBackend.OpenGl, backend)
    assertNotSame(first.handle, second.handle)
    first.release()
    second.release()
    explicit.release()
    assertEquals(1, first.handle.closes)
    assertEquals(1, second.handle.closes)
  }

  @Test
  fun explicit_vulkan_can_use_a_device_chosen_by_the_runtime() {
    val (_, first) = shared.acquire(null)
    val (_, explicit) = shared.acquire(MapRenderBackend.Vulkan)
    assertSame(first.handle, explicit.handle)
    first.release()
    explicit.release()
  }

  @Test
  fun maps_share_the_device_until_the_last_session_detaches() {
    val (_, first) = shared.acquire(null)
    val (_, second) = shared.acquire(null)
    assertSame(first.handle, second.handle)
    first.release()
    assertEquals(0, second.handle.closes)
    second.release()
    assertEquals(1, first.handle.closes)
    val (_, next) = shared.acquire(null)
    assertNotSame(first.handle, next.handle)
    next.release()
  }

  @Test
  fun two_failed_sessions_recover_on_the_same_replacement() {
    val (_, first) = shared.acquire(null)
    val (_, second) = shared.acquire(null)
    first.release(lost = true)
    val (_, replacement) = shared.acquire(null)
    assertNotSame(first.handle, replacement.handle)
    assertEquals(0, first.handle.closes)

    // The other map reports the same loss after the first has already reattached.
    second.release(lost = true)
    assertEquals(1, first.handle.closes)
    val (_, other) = shared.acquire(null)
    assertSame(replacement.handle, other.handle)
    replacement.release()
    other.release()
    assertEquals(1, replacement.handle.closes)
  }
}
