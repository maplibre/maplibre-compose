package org.maplibre.compose.camera

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.maplibre.spatialk.geojson.Position

class ViewportTest {
  @Test
  fun area_is_projected_once_on_first_read() {
    var projections = 0
    val viewport =
      Viewport(CameraPosition(zoom = 3.0), DpSize(100.dp, 200.dp)) {
        projections++
        Area
      }

    assertEquals(0, projections)
    assertEquals(Area.visibleBounds, viewport.visibleBounds)
    assertEquals(Area.visibleRegion, viewport.visibleRegion)
    assertEquals(2.0, viewport.metersPerDpAtCenter)
    assertEquals(1, projections)
  }

  @Test
  fun equality_compares_camera_and_size_without_projecting() {
    val size = DpSize(100.dp, 200.dp)
    val first = Viewport(CameraPosition(zoom = 3.0), size) { error("projected for equality") }
    val same = Viewport(CameraPosition(zoom = 3.0), size) { error("projected for equality") }
    val moved = Viewport(CameraPosition(zoom = 4.0), size) { error("projected for equality") }

    assertEquals(first, same)
    assertEquals(first.hashCode(), same.hashCode())
    assertNotEquals(first, moved)
  }

  private companion object {
    val Area =
      ViewportArea(
        VisibleBounds(Position(-1.0, -1.0), Position(1.0, 1.0)),
        VisibleRegion(
          farLeft = Position(-1.0, 1.0),
          farRight = Position(1.0, 1.0),
          nearLeft = Position(-1.0, -1.0),
          nearRight = Position(1.0, -1.0),
        ),
        metersPerDpAtCenter = 2.0,
      )
  }
}
