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

  private val shared = SharedVulkanDevice(::Device)

  @Test
  fun maps_share_the_device_until_the_last_session_detaches() {
    val first = shared.acquire()
    val second = shared.acquire()
    assertSame(first.handle, second.handle)
    first.release()
    assertEquals(0, second.handle.closes)
    second.release()
    assertEquals(1, first.handle.closes)
    val next = shared.acquire()
    assertNotSame(first.handle, next.handle)
    next.release()
  }

  @Test
  fun two_failed_sessions_recover_on_the_same_replacement() {
    val first = shared.acquire()
    val second = shared.acquire()
    first.release(lost = true)
    val replacement = shared.acquire()
    assertNotSame(first.handle, replacement.handle)
    assertEquals(0, first.handle.closes)

    // The other map reports the same loss after the first has already reattached.
    second.release(lost = true)
    assertEquals(1, first.handle.closes)
    val other = shared.acquire()
    assertSame(replacement.handle, other.handle)
    replacement.release()
    other.release()
    assertEquals(1, replacement.handle.closes)
  }
}
