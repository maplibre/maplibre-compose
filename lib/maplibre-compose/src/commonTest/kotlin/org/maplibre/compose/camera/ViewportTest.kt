package org.maplibre.compose.camera

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.maplibre.spatialk.geojson.Position

class ViewportTest {
  @Test
  fun visibleAreaAndCenterScaleRunOnlyWhenQueriedAndReturnNullWithoutProjection() {
    var boundsCalls = 0
    var regionCalls = 0
    var scaleCalls = 0
    val bounds = VisibleBounds(Position(-1.0, -2.0), Position(3.0, 4.0))
    val region =
      VisibleRegion(
        farLeft = Position(-1.0, 4.0),
        farRight = Position(3.0, 4.0),
        nearLeft = Position(-1.0, -2.0),
        nearRight = Position(3.0, -2.0),
      )
    val projection =
      object : ViewportProjection {
        override fun visibleBounds(size: DpSize): VisibleBounds {
          boundsCalls++
          return bounds
        }

        override fun visibleRegion(size: DpSize): VisibleRegion {
          regionCalls++
          return region
        }

        override fun screenLocationFromPosition(position: Position): DpOffset? = null

        override fun positionFromScreenLocation(offset: DpOffset): Position? = null

        override fun metersPerDpAtLatitude(latitude: Double): Double {
          scaleCalls++
          return 42.5
        }
      }

    val viewport =
      Viewport(
          cameraPosition = CameraPosition(center = Position(1.0, 1.0), zoom = 5.0),
          size = DpSize(400.dp, 800.dp),
        )
        .withProjection(projection)

    assertEquals(5.0, viewport.cameraPosition.zoom)
    assertEquals(DpSize(400.dp, 800.dp), viewport.size)
    assertEquals(0, boundsCalls)
    assertEquals(0, regionCalls)
    assertEquals(0, scaleCalls)

    assertEquals(42.5, viewport.metersPerDpAtCenter())
    assertEquals(0, boundsCalls)
    assertEquals(0, regionCalls)
    assertEquals(1, scaleCalls)

    assertEquals(bounds, viewport.visibleBounds())
    assertEquals(region, viewport.visibleRegion())
    assertEquals(1, boundsCalls)
    assertEquals(1, regionCalls)

    val copied = viewport.copy()
    assertNull(copied.visibleBounds())
    assertNull(copied.visibleRegion())
    assertNull(copied.metersPerDpAtCenter())
  }
}
