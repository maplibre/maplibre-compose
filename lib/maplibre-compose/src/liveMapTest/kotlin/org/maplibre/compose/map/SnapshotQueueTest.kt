package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.supervisorScope
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest

/** How a snapshotter orders, cancels, and closes captures, on a real offscreen runtime. */
class SnapshotQueueTest {
  @Test
  fun captures_execute_in_submission_order(): MapTestResult = runMapTest {
    val tiles = HeldTiles(hold = { it.url.startsWith(ZoomZeroTiles) })
    val composed = mutableListOf<DpSize>()
    withTestSnapshotter(
      snapshotTileStyle(),
      tiles.provider,
      content = { recordViewport(composed) },
    ) { _, snapshotter ->
      try {
        val first = async { snapshotter.capture(DpSize(20.dp, 10.dp), zoom = 0.0) }
        val second = async { snapshotter.capture(DpSize(40.dp, 30.dp), zoom = 0.0) }

        // The first capture is rendering; the second has not started.
        tiles.awaitHeld(first)
        assertFalse(DpSize(40.dp, 30.dp) in composed, "composed: $composed")
        assertFalse(second.isCompleted)

        tiles.release.complete(Unit)
        assertEquals(20, first.await().width)
        assertEquals(40, second.await().width)
        assertEquals(listOf(DpSize(20.dp, 10.dp), DpSize(40.dp, 30.dp)), composed)
      } finally {
        tiles.release.complete(Unit)
      }
    }
  }

  @Test
  fun queued_cancellation_removes_only_that_request(): MapTestResult = runMapTest {
    val tiles = HeldTiles(hold = { it.url.startsWith(ZoomZeroTiles) })
    val composed = mutableListOf<DpSize>()
    withTestSnapshotter(
      snapshotTileStyle(),
      tiles.provider,
      content = { recordViewport(composed) },
    ) { _, snapshotter ->
      try {
        val first = async { snapshotter.capture(DpSize(10.dp, 10.dp), zoom = 0.0) }
        val removed = async { snapshotter.capture(DpSize(20.dp, 20.dp), zoom = 0.0) }
        val third = async { snapshotter.capture(DpSize(30.dp, 30.dp), zoom = 0.0) }
        tiles.awaitHeld(first)

        removed.cancelAndJoin()
        tiles.release.complete(Unit)

        assertEquals(10, first.await().width)
        assertEquals(30, third.await().width)
        assertTrue(removed.isCancelled)
        assertEquals(listOf(DpSize(10.dp, 10.dp), DpSize(30.dp, 30.dp)), composed)
      } finally {
        tiles.release.complete(Unit)
      }
    }
  }

  @Test
  fun active_cancellation_unpublishes_the_style_before_a_queued_capture_runs(): MapTestResult =
    runMapTest {
      val tiles = HeldTiles(hold = { it.url.startsWith(ZoomOneTiles) })
      lateinit var observedSnapshotter: MapSnapshotter
      var observedQueuedCompose = false
      var stateAtQueuedCompose: StyleLoadState? = null
      var loadedStyleAtQueuedCompose: StyleBinding? = null
      withTestSnapshotter(
        snapshotTileStyle(),
        tiles.provider,
        content = {
          val zoom = LocalViewport.current?.cameraPosition?.zoom
          SideEffect {
            if (zoom != null && zoom >= 1.5 && !observedQueuedCompose) {
              observedQueuedCompose = true
              stateAtQueuedCompose = observedSnapshotter.style.loadState
              loadedStyleAtQueuedCompose = observedSnapshotter.style.currentLoadedStyle()
            }
          }
        },
      ) { _, snapshotter ->
        observedSnapshotter = snapshotter
        try {
          snapshotter.capture(Size, zoom = 0.0)
          assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)
          val handle = checkNotNull(snapshotter.style.layers["points"])

          // The reused style stays ready while the capture renders.
          val active = async { snapshotter.capture(Size, zoom = 1.0) }
          tiles.awaitHeld(active)
          assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)

          // Queue the successor while the active capture is still held, then cancel the active one.
          val queued =
            async(start = CoroutineStart.UNDISPATCHED) { snapshotter.capture(Size, zoom = 2.0) }
          active.cancelAndJoin()

          val image = queued.await()
          // Terminal cleanup cleared the abandoned style before the queued capture composed.
          assertTrue(observedQueuedCompose)
          assertEquals(StyleLoadState.Loading, stateAtQueuedCompose)
          assertNull(loadedStyleAtQueuedCompose)
          assertNull(handle.getProperty("circle-radius"))
          assertEquals(Background, image.pixelAt(0, 0))
          assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)
        } finally {
          tiles.release.complete(Unit)
        }
      }
    }

  @Test
  fun closure_cancels_queued_and_active_captures_and_rejects_new_ones(): MapTestResult =
    runMapTest {
      val tiles = HeldTiles(hold = { it.url.startsWith(ZoomZeroTiles) })
      withTestSnapshotter(snapshotTileStyle(), tiles.provider) { _, snapshotter ->
        try {
          supervisorScope {
            val active = async { snapshotter.capture(Size, zoom = 0.0) }
            val queued = async { snapshotter.capture(Size, zoom = 0.0) }
            tiles.awaitHeld(active)

            snapshotter.close()

            assertFailsWith<CancellationException> { queued.await() }
            assertFailsWith<CancellationException> { active.await() }
            assertFailsWith<IllegalStateException> { snapshotter.capture(Size, zoom = 0.0) }
            snapshotter.awaitClosed()
          }
        } finally {
          tiles.release.complete(Unit)
        }
      }
    }

  private companion object {
    val Size = DpSize(64.dp, 64.dp)
    val Background = RgbaPixel(red = 51, green = 102, blue = 153, alpha = 255)
    const val ZoomZeroTiles = "$SnapshotTileHost/0/"
    const val ZoomOneTiles = "$SnapshotTileHost/1/"

    suspend fun MapSnapshotter.capture(size: DpSize, zoom: Double) =
      capture(size) { cameraPosition = CameraPosition(zoom = zoom) }

    @Composable
    @MaplibreComposable
    fun recordViewport(composed: MutableList<DpSize>) {
      val size = LocalViewport.current?.size
      SideEffect { if (size != null) composed += size }
    }
  }
}
