package org.maplibre.compose.camera

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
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

  @Test
  fun focusForMarginCentersInsideVisibleAreaLessMargin() {
    val unpadded = Viewport(cameraPosition = CameraPosition(), size = DpSize(400.dp, 800.dp))
    assertEquals(TransformOrigin.Center, unpadded.focusFor(DpPadding.Zero))
    assertEquals(TransformOrigin(0.5f, 0.25f), unpadded.focusFor(DpPadding(bottom = 400.dp)))
    assertEquals(
      TransformOrigin(0.625f, 0.375f),
      unpadded.focusFor(DpPadding(left = 100.dp, bottom = 200.dp)),
    )

    val padded =
      Viewport(
        cameraPosition = CameraPosition(),
        size = DpSize(400.dp, 800.dp),
        insets = DpPadding(left = 40.dp, top = 100.dp, right = 60.dp, bottom = 0.dp),
      )
    val focus = assertNotNull(padded.focusFor(DpPadding(left = 30.dp, bottom = 300.dp)))
    assertEquals(0.55f, focus.pivotFractionX, 1e-5f)
    assertEquals(2f / 7f, focus.pivotFractionY, 1e-5f)
  }

  @Test
  fun focusForMarginReturnsNullWithoutRoomAndRejectsInvalidMargin() {
    val viewport =
      Viewport(
        cameraPosition = CameraPosition(),
        size = DpSize(400.dp, 800.dp),
        insets = DpPadding(top = 100.dp),
      )
    assertNull(viewport.focusFor(DpPadding(bottom = 700.dp)))
    assertNull(viewport.focusFor(DpPadding(bottom = 800.dp)))
    assertNull(viewport.focusFor(DpPadding(left = 200.dp, right = 200.dp)))

    val collapsed =
      Viewport(
        cameraPosition = CameraPosition(),
        size = DpSize(400.dp, 800.dp),
        insets = DpPadding(top = 400.dp, bottom = 400.dp),
      )
    assertNull(collapsed.focusFor(DpPadding.Zero))

    assertFailsWith<IllegalArgumentException> { viewport.focusFor(DpPadding(bottom = (-1).dp)) }
    assertFailsWith<IllegalArgumentException> { viewport.focusFor(DpPadding(top = Dp.Unspecified)) }
    assertFailsWith<IllegalArgumentException> { viewport.focusFor(DpPadding(left = Dp.Infinity)) }
  }

  @Test
  fun focusForOffsetMapsVisibleAreaCoordinatesAndRejectsInvalidOffsets() {
    val viewport =
      Viewport(
        cameraPosition = CameraPosition(),
        size = DpSize(400.dp, 800.dp),
        insets = DpPadding(left = 50.dp, top = 100.dp, right = 50.dp, bottom = 100.dp),
      )
    assertEquals(TransformOrigin(0f, 0f), viewport.focusFor(DpOffset(50.dp, 100.dp)))
    assertEquals(TransformOrigin(1f, 1f), viewport.focusFor(DpOffset(350.dp, 700.dp)))
    assertEquals(TransformOrigin(0.5f, 0.25f), viewport.focusFor(DpOffset(200.dp, 250.dp)))

    assertNull(viewport.focusFor(DpOffset(49.dp, 250.dp)))
    assertNull(viewport.focusFor(DpOffset(200.dp, 701.dp)))

    assertFailsWith<IllegalArgumentException> { viewport.focusFor(DpOffset.Unspecified) }
    assertFailsWith<IllegalArgumentException> { viewport.focusFor(DpOffset(Dp.Infinity, 200.dp)) }
  }
}
