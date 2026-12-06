package org.maplibre.compose.map

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.style.BaseStyle

class MapSnapshotterTest {

  @Test
  fun snapshot_requests_reject_invalid_pixel_density_and_font_scale() {
    for (value in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
      assertFailsWith<IllegalArgumentException> {
        MapSnapshotRequest(DpSize(1.dp, 1.dp)) { density = Density(value) }
      }
      assertFailsWith<IllegalArgumentException> {
        MapSnapshotRequest(DpSize(1.dp, 1.dp)) { density = Density(1f, fontScale = value) }
      }
    }
  }

  @Test
  fun snapshot_requests_reject_sizes_that_are_not_finite_and_positive() {
    for (value in listOf(0.dp, (-1).dp, Dp.Unspecified, Dp.Infinity)) {
      val width =
        assertFailsWith<IllegalArgumentException> {
          MapSnapshotRequest(DpSize(value, 1.dp))
        }
      assertEquals("Snapshot width must be finite and positive, was $value", width.message)
      assertFailsWith<IllegalArgumentException> { MapSnapshotRequest(DpSize(1.dp, value)) }
    }
  }

  @Test
  fun snapshot_requests_lay_out_the_map_in_whole_dp() {
    val extent = MapSnapshotRequest(DpSize(31.4.dp, 0.3.dp)) { density = Density(2f) }.extent()

    assertEquals(31, extent.width)
    assertEquals(1, extent.height)
    assertEquals(62, extent.physicalWidth)
    assertEquals(2, extent.physicalHeight)
  }

  @Test
  fun capture_fails_when_the_runtime_cannot_render_snapshots() = runTest {
    // A runtime without an engine, as in an IDE preview.
    val runtime = mapRuntimeForTest(mainDispatcher = testMainDispatcher())
    val snapshotter = runtime.createSnapshotter(BaseStyle.Empty)

    assertFailsWith<MapSnapshotException> { snapshotter.capture(DpSize(1.dp, 1.dp)) }

    snapshotter.close()
    snapshotter.awaitClosed()
    runtime.close()
    runtime.awaitClosed()
  }
}
