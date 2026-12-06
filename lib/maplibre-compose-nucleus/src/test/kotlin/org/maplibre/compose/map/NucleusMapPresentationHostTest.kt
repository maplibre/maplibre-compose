package org.maplibre.compose.map

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.location.XdgPortalWindow

@OptIn(ExperimentalMaplibreComposeApi::class, ExperimentalTestApi::class)
class NucleusMapPresentationHostTest {

  @Test
  fun calling_outside_a_nucleus_window_throws() = runComposeUiTest {
    assertFailsWith<IllegalStateException> { setContent { rememberNucleusMapPresentationHost() } }
  }

  @Test
  fun x11_portal_window_wraps_positive_window_ids_only() {
    val owner = Any()
    assertEquals(
      XdgPortalWindow.X11(0x42L),
      resolveXdgPortalWindow(owner, isWayland = false, x11WindowId = { 0x42L }) { null },
    )
    assertNull(resolveXdgPortalWindow(owner, isWayland = false, x11WindowId = { 0L }) { null })
    assertNull(resolveXdgPortalWindow(owner, isWayland = false, x11WindowId = { null }) { null })
  }

  @Test
  fun wayland_portal_window_exports_and_closes_foreign_handle() = runTest {
    var closed = false
    val owner = Any()
    val window =
      assertIs<XdgPortalWindow.Wayland>(
        resolveXdgPortalWindow(owner, isWayland = true, x11WindowId = { null }) {
          object : ForeignHandleExport {
            override val handle: String = "abc123"

            override fun close() {
              closed = true
            }
          }
        },
      )

    val result = window.withXdgForeignHandle { handle ->
      assertEquals("abc123", handle)
      assertTrue(!closed)
      "done"
    }
    assertEquals("done", result)
    assertTrue(closed)
  }

  @Test
  fun wayland_portal_window_closes_export_when_action_throws() = runTest {
    var closed = false
    val window =
      assertIs<XdgPortalWindow.Wayland>(
        resolveXdgPortalWindow(Any(), isWayland = true, x11WindowId = { null }) {
          object : ForeignHandleExport {
            override val handle: String = "abc123"

            override fun close() {
              closed = true
            }
          }
        },
      )

    assertFailsWith<IllegalStateException> {
      window.withXdgForeignHandle { error("portal failed") }
    }
    assertTrue(closed)
  }

  @Test
  fun wayland_portal_window_closes_export_when_cancelled_during_acquisition() = runTest {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    var closed = false
    var actionRan = false
    val window =
      assertIs<XdgPortalWindow.Wayland>(
        resolveXdgPortalWindow(Any(), isWayland = true, x11WindowId = { null }) {
          started.complete(Unit)
          assertTrue(release.await(5, TimeUnit.SECONDS))
          object : ForeignHandleExport {
            override val handle: String = "abc123"

            override fun close() {
              closed = true
            }
          }
        },
      )

    val job = launch { window.withXdgForeignHandle { actionRan = true } }
    started.await()
    job.cancel()
    release.countDown()
    job.join()

    assertTrue(!actionRan)
    assertTrue(closed)
  }

  @Test
  fun wayland_portal_window_passes_null_when_compositor_has_no_export() = runTest {
    val window =
      assertIs<XdgPortalWindow.Wayland>(
        resolveXdgPortalWindow(Any(), isWayland = true, x11WindowId = { null }) { null },
      )

    val seen = window.withXdgForeignHandle { it }
    assertNull(seen)
  }

  @Test
  fun wayland_portal_window_equality_follows_owner_identity() {
    val firstOwner = Any()
    val secondOwner = Any()
    val a = resolveXdgPortalWindow(firstOwner, isWayland = true, x11WindowId = { null }) { null }
    val b = resolveXdgPortalWindow(firstOwner, isWayland = true, x11WindowId = { null }) { null }
    val c = resolveXdgPortalWindow(secondOwner, isWayland = true, x11WindowId = { null }) { null }

    assertEquals(a, b)
    assertEquals(a.hashCode(), b.hashCode())
    assertNotEquals(a, c)
  }
}
