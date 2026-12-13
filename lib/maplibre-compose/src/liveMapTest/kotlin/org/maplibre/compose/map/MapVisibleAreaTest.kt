package org.maplibre.compose.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.VisibleBounds
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

/**
 * The visible bounding box must cover the whole viewport, which means covering all four corners of
 * the visible region even when a bearing or pitch moves them off the axis-aligned diagonal. A kept
 * viewport projects the frame it describes.
 */
class MapVisibleAreaTest {

  @Test
  fun the_bounding_box_frames_the_camera_target(): MapTestResult = runMapTest {
    createMapFixture().use {
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      it.state.moveCamera(Camera.toCameraUpdate())
      it.pumpUntil("the camera to apply") { it.session.hasNativeCamera(Camera) }

      val box = assertNotNull(it.state.viewport?.visibleBounds())
      assertContains(box, Camera.center, "the camera target")
      assertTrue(box.northeast.latitude > box.southwest.latitude, "the box should span latitude")
      assertTrue(box.northeast.longitude > box.southwest.longitude, "the box should span longitude")
    }
  }

  @Test
  fun the_bounding_box_covers_a_proper_rotated_and_pitched_region(): MapTestResult = runMapTest {
    createMapFixture().use {
      it.session.setCameraConstraints(CameraConstraints.Fixed)
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      it.state.moveCamera(RotatedCamera.toCameraUpdate())
      it.pumpUntil("the camera to rotate") { it.session.hasNativeCamera(RotatedCamera) }

      val region = assertNotNull(it.state.viewport?.visibleRegion())
      val box = assertNotNull(it.state.viewport?.visibleBounds())
      assertContains(box, region.farLeft, "the far left corner")
      assertContains(box, region.farRight, "the far right corner")
      assertContains(box, region.nearLeft, "the near left corner")
      assertContains(box, region.nearRight, "the near right corner")
      val corners = region.corners()
      assertTrue(
        corners.distinct().size == 4,
        "the corners should be distinct, was $region",
      )
      // Pitch widens the far edge relative to the near edge.
      assertTrue(
        span(region.farLeft, region.farRight) > span(region.nearLeft, region.nearRight),
        "the far edge should be wider than the near edge, was $region",
      )
    }
  }

  @Test
  fun the_bounding_box_stays_narrow_across_the_antimeridian(): MapTestResult = runMapTest {
    createMapFixture().use {
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      it.state.moveCamera(AntimeridianCamera.toCameraUpdate())
      it.pumpUntil("the camera to apply") { it.session.hasNativeCamera(AntimeridianCamera) }

      val box = assertNotNull(it.state.viewport?.visibleBounds())
      // A wrapped hull would span nearly the whole world instead of the short interval, which may
      // extend past ±180.
      assertTrue(
        box.northeast.longitude - box.southwest.longitude < 90.0,
        "the box should span the short way around the antimeridian, was $box",
      )
      assertContains(box, Position(AntimeridianCamera.center.longitude, 47.0), "the target")
      val region = assertNotNull(it.state.viewport?.visibleRegion())
      for (corner in region.corners()) assertContains(box, corner, "an antimeridian corner")
      assertTrue(region.farRight.longitude > 180.0, "the right corner should keep its world copy")
    }
  }

  @Test
  fun visible_corners_and_screen_positions_preserve_repeated_worlds(): MapTestResult = runMapTest {
    val extent = MapExtent.fromLogical(width = 1600, height = 512, scaleFactor = 1.0)
    createMapFixture(extent).use {
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      val camera = CameraPosition(center = Position(179.0, 0.0), zoom = 1.0)
      it.state.moveCamera(camera.toCameraUpdate())
      it.pumpUntil("the repeated-world camera to apply") {
        abs(it.session.getCameraPosition().zoom - camera.zoom) < 0.01 &&
          abs(it.session.getCameraPosition().center.longitude - camera.center.longitude) < 0.01
      }

      val region = assertNotNull(it.state.viewport?.visibleRegion())
      val box = assertNotNull(it.state.viewport?.visibleBounds())
      // At zoom 1 a world is 1024 dp wide. A 1600 dp viewport spans 562.5 degrees.
      val expectedSpan = 360.0 * 1600.0 / 1024.0
      assertEquals(expectedSpan, region.farRight.longitude - region.farLeft.longitude, 1e-5)
      assertEquals(expectedSpan, box.northeast.longitude - box.southwest.longitude, 1e-5)
      assertEquals(camera.center.longitude - expectedSpan / 2, region.farLeft.longitude, 1e-5)
      assertEquals(camera.center.longitude + expectedSpan / 2, region.farRight.longitude, 1e-5)
      for (corner in region.corners()) assertContains(box, corner, "a repeated-world corner")

      val right =
        assertNotNull(it.state.viewport?.positionFromScreenLocation(DpOffset(1600.dp, 0.dp)))
      assertEquals(region.farRight.longitude, right.longitude, 1e-5)
    }
  }

  @Test
  fun camera_constraints_keep_the_visible_region_inside_the_bounding_box(): MapTestResult =
    runMapTest {
      val bounds = BoundingBox(west = -10.0, south = 40.0, east = 40.0, north = 70.0)
      createMapFixture().use {
        it.loadStyle(BaseStyle.Empty)
        it.awaitMapReady()
        // A camera centered on the west edge, then bounds that exclude its left half.
        it.state.moveCamera(
          CameraPosition(center = Position(-10.0, 56.0), zoom = 4.0).toCameraUpdate(),
        )
        it.settle()
        it.session.setCameraConstraints(CameraConstraints { boundingBox = bounds })
        it.settle()
        assertRegionInside(bounds, it.session, "after the bounds apply")

        // Too far out for the bounds to fill the view: the zoom stops where they do.
        it.state.moveCamera(
          CameraPosition(center = Position(15.0, 55.0), zoom = 1.0).toCameraUpdate(),
        )
        it.settle()
        assertTrue(it.session.getCameraPosition().zoom > 2.0, "the zoom should be raised")
        assertRegionInside(bounds, it.session, "after zooming out")
      }
    }

  @Test
  fun a_viewport_keeps_projecting_its_frame_after_the_camera_moves(): MapTestResult = runMapTest {
    createMapFixture().use {
      it.session.setCameraConstraints(CameraConstraints.Fixed)
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      it.state.moveCamera(RotatedCamera.toCameraUpdate())
      it.pumpUntil("the camera to rotate") { it.session.hasNativeCamera(RotatedCamera) }
      val viewport = assertNotNull(it.state.viewport)
      val center = viewport.cameraPosition.center
      val origin = DpOffset(0.dp, 0.dp)
      val corner = assertNotNull(viewport.positionFromScreenLocation(origin))
      val screenCenter = DpOffset(viewport.size.width / 2, viewport.size.height / 2)

      val moved = Camera.copy(center = Position(25.0, 40.0), zoom = 7.0)
      it.state.moveCamera(moved.toCameraUpdate())
      it.pumpUntil("the camera to move") { it.session.hasNativeCamera(moved) }

      assertNear(screenCenter, viewport.screenLocationFromPosition(center), "the kept center")
      assertNear(origin, viewport.screenLocationFromPosition(corner), "the kept pitched corner")
      assertNear(corner, viewport.positionFromScreenLocation(origin), "the kept pitched corner")
      val groundScale = assertNotNull(viewport.metersPerDpAtLatitude(center.latitude))
      val centerScale = assertNotNull(viewport.metersPerDpAtCenter())
      assertTrue(
        abs(groundScale - centerScale) <= centerScale * 1e-9,
        "the kept ground scale should be $centerScale, was $groundScale",
      )
      assertEquals(null, viewport.copy().positionFromScreenLocation(screenCenter))
      assertNull(viewport.copy().visibleBounds())
      assertNull(viewport.copy().visibleRegion())
      assertNull(viewport.copy().metersPerDpAtCenter())
    }
  }

  @Test
  fun retained_viewport_returns_null_geometry_after_map_release(): MapTestResult = runMapTest {
    createMapFixture().use {
      it.loadStyle(BaseStyle.Empty)
      it.awaitMapReady()
      it.state.moveCamera(Camera.toCameraUpdate())
      it.pumpUntil("the camera to apply") { it.session.hasNativeCamera(Camera) }
      val first = assertNotNull(it.state.viewport)
      val next = Camera.copy(zoom = 7.0)
      it.state.moveCamera(next.toCameraUpdate())
      it.pumpUntil("the second camera to apply") { it.session.hasNativeCamera(next) }
      it.state.close()
      it.state.awaitClosed()
      assertNull(first.visibleBounds())
      assertNull(first.visibleRegion())
      assertNull(first.metersPerDpAtCenter())
    }
  }

  private companion object {
    val Camera = CameraPosition(center = Position(11.0, 47.0), zoom = 5.0)
    val AntimeridianCamera = CameraPosition(center = Position(179.9, 47.0), zoom = 5.0)
    val RotatedCamera =
      CameraPosition(center = Position(11.0, 47.0), zoom = 5.0, bearing = 45.0, pitch = 40.0)

    const val Tolerance = 1e-6

    /**
     * Camera, bounding box, and region update together after native applies a position. Wait for a
     * zoomed-in box so the assertions read that snapshot rather than the startup viewport.
     */
    fun MapSession.hasNativeCamera(camera: CameraPosition): Boolean {
      if (abs(getCameraPosition().zoom - camera.zoom) >= 0.01) return false
      if (abs(getCameraPosition().bearing - camera.bearing) >= 0.01) return false
      val box = getViewport()?.visibleBounds() ?: return false
      val latSpan = box.northeast.latitude - box.southwest.latitude
      return latSpan > 0.01 && latSpan < 40.0
    }

    fun VisibleRegion.corners() = listOf(farLeft, farRight, nearLeft, nearRight)

    fun span(a: Position, b: Position) = abs(a.longitude - b.longitude)

    fun assertRegionInside(bounds: BoundingBox, session: MapSession, what: String) {
      val region = assertNotNull(session.getViewport()?.visibleRegion())
      for (corner in region.corners()) {
        assertTrue(
          corner.longitude in (bounds.west - 1e-4)..(bounds.east + 1e-4) &&
            corner.latitude in (bounds.south - 1e-4)..(bounds.north + 1e-4),
          "$what, the visible region should stay inside $bounds, was $region",
        )
      }
    }

    fun assertNear(expected: DpOffset, actual: DpOffset?, what: String) {
      assertTrue(
        actual != null &&
          abs(actual.x.value - expected.x.value) <= 1f &&
          abs(actual.y.value - expected.y.value) <= 1f,
        "$what should project to $expected ± 1 dp, was $actual",
      )
    }

    fun assertNear(expected: Position, actual: Position?, what: String) {
      assertTrue(
        actual != null &&
          abs(actual.longitude - expected.longitude) <= Tolerance &&
          abs(actual.latitude - expected.latitude) <= Tolerance,
        "$what should unproject to $expected, was $actual",
      )
    }

    fun assertContains(box: VisibleBounds, position: Position, what: String) {
      assertTrue(
        position.longitude in
          (box.southwest.longitude - Tolerance)..(box.northeast.longitude + Tolerance) &&
          position.latitude in
            (box.southwest.latitude - Tolerance)..(box.northeast.latitude + Tolerance),
        "the bounding box should contain $what: $position was outside $box",
      )
    }
  }
}
