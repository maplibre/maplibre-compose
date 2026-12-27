package org.maplibre.compose.map

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

/**
 * Coordinate conversion uses the snapshot's frozen projection, including under pitch and bearing,
 * so overlays land where the map draws them.
 */
class ProjectionTest {

  @Test
  fun overlay_placement_observes_the_camera_only_without_a_presented_frame() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val projection = fixture.renderFrameProjection()
      fixture.state.awaitViewport()
      val destination = MapDestination(0, 0, 512, 512)
      val attachment = assertNotNull(fixture.state.currentMapAttachment)

      fun invalidatesPlacement(change: () -> Unit): Boolean {
        val observer = SnapshotStateObserver { it() }
        var invalidated = false
        observer.start()
        try {
          observer.observeReads(Unit, { invalidated = true }) {
            assertNotNull(fixture.state.overlayScreenLocations(listOf(StartCamera.center)))
          }
          Snapshot.withMutableSnapshot(change)
          return invalidated
        } finally {
          observer.stop()
        }
      }

      val size = DpSize(512.dp, 512.dp)
      assertTrue(
        invalidatesPlacement { fixture.session.presentFrame(projection, destination, 1.0) },
      )
      assertFalse(invalidatesPlacement { attachment.updateViewport(Viewport(StartCamera, size)) })
      assertTrue(invalidatesPlacement { fixture.session.presentFrame(null, destination, 1.0) })
      assertTrue(invalidatesPlacement { attachment.updateViewport(Viewport(RotatedCamera, size)) })
    }
  }

  @Test
  fun presented_projection_keeps_the_rendered_camera_and_tracks_texture_geometry() = runMapTest {
    BridgeMapFixture.create(initialExtent = MapExtent.fromLogical(200, 200, 1.0)).use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      val rendered = fixture.renderedFrames
      fixture.session.setCameraPosition(RotatedCamera)
      fixture.awaitUntil("the rotated camera to apply") {
        abs(fixture.session.getCameraPosition().bearing - RotatedCamera.bearing) < 0.01
      }
      fixture.awaitUntil("the rotated camera to render") { fixture.renderedFrames > rendered }
      val oldSnapshot =
        fixture.renderFrameProjection().let { projection ->
          fixture.session.presentFrame(projection, MapDestination(0, 0, 200, 200), 1.0)
          val initial =
            assertNotNull(
              fixture.session.overlayScreenLocations(listOf(RotatedCamera.center))?.single(),
            )
          assertTrue(initial.isNear(DpOffset(100.dp, 100.dp)))

          val movedCamera = StartCamera.copy(center = Position(25.0, 40.0))
          fixture.session.setCameraPosition(movedCamera)
          fixture.awaitUntil("the live camera to advance") {
            abs(fixture.session.getCameraPosition().bearing - StartCamera.bearing) < 0.01
          }
          assertEquals(
            initial,
            fixture.session.overlayScreenLocations(listOf(RotatedCamera.center))?.single(),
          )
          assertTrue(
            !fixture.session.screenLocationFromPosition(RotatedCamera.center).isNear(initial),
          )

          // A retained 200px texture centered in a 300px surface at density 2.
          fixture.session.presentFrame(projection, MapDestination(50, 50, 200, 200), 2.0)
          val expected = DpOffset(75.dp, 75.dp)
          assertTrue(
            fixture.session
              .overlayScreenLocations(listOf(RotatedCamera.center))
              ?.single()
              .isNear(expected),
          )
          assertTrue(fixture.session.screenLocationFromPosition(movedCamera.center).isNear(initial))
          Snapshot.takeSnapshot().also {
            fixture.session.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
          }
        }
      try {
        // A Compose snapshot can outlive the frame whose handle has just been closed.
        oldSnapshot.enter {
          assertNotNull(
            fixture.session.overlayScreenLocations(listOf(StartCamera.center))?.single(),
          )
        }
      } finally {
        oldSnapshot.dispose()
      }
    }
  }

  @Test
  fun a_snapshot_projection_round_trips_under_pitch_and_bearing() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setCameraPosition(RotatedCamera)
      fixture.awaitUntil("the camera target to land on the screen center") {
        val camera = fixture.session.getCameraPosition()
        val projected = fixture.session.screenLocationFromPosition(camera.center)
        abs(camera.bearing - RotatedCamera.bearing) < 0.01 &&
          abs(camera.zoom - RotatedCamera.zoom) < 0.01 &&
          abs(camera.pitch - RotatedCamera.pitch) < 0.01 &&
          projected.isNear(ScreenCenter)
      }

      // Both conversions use the same snapshot projection.
      val camera = fixture.session.getCameraPosition()
      val projected = fixture.session.screenLocationFromPosition(camera.center)
      assertTrue(
        projected.isNear(ScreenCenter),
        "the camera target ${camera.center} should project to $ScreenCenter ± $PixelTolerance, was $projected",
      )

      val roundTrip =
        fixture.session.screenLocationFromPosition(
          assertNotNull(fixture.session.positionFromScreenLocation(ScreenCenter)),
        )
      assertTrue(
        roundTrip.isNear(ScreenCenter),
        "the screen center $ScreenCenter should round-trip, was $roundTrip",
      )
    }
  }

  @Test
  fun consecutive_one_pixel_resizes_keep_the_camera_target() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setCameraPosition(StartCamera)
      fixture.awaitUntil("the starting camera to apply") {
        abs(fixture.session.getCameraPosition().zoom - StartCamera.zoom) < 0.01 &&
          fixture.session.screenLocationFromPosition(StartCamera.center).isNear(ScreenCenter)
      }

      val start = fixture.session.getCameraPosition().center
      for (width in 200..210) {
        val extent = MapExtent.fromLogical(width, 200, scaleFactor = 1.0)
        fixture.extent = extent
        fixture.awaitUntil("the viewport to report ${extent.width}x${extent.height}") {
          fixture.session.getViewport()?.size == DpSize(width.dp, 200.dp)
        }
        val camera = fixture.session.getCameraPosition()
        assertTrue(
          abs(camera.center.latitude - start.latitude) < TargetTolerance &&
            abs(camera.center.longitude - start.longitude) < TargetTolerance,
          "resize to ${extent.width}x${extent.height} moved the camera from $start to ${camera.center}",
        )
        val projected = fixture.session.screenLocationFromPosition(start)
        val expectedCenter = DpOffset((width / 2.0).dp, 100.dp)
        assertTrue(
          projected.isNear(expectedCenter),
          "the camera target should stay at the visual center $expectedCenter ± $PixelTolerance, was $projected",
        )
      }
    }
  }

  @Test
  fun a_resize_reprojects_the_camera_target_to_the_new_center() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setCameraPosition(StartCamera)
      fixture.awaitUntil("the camera target to land on the first screen center") {
        val projected = fixture.session.screenLocationFromPosition(StartCamera.center)
        abs(fixture.session.getCameraPosition().zoom - StartCamera.zoom) < 0.01 &&
          projected.isNear(ScreenCenter)
      }

      fixture.extent = WideExtent
      fixture.awaitUntil("the viewport to report the resized map") {
        fixture.state.viewport?.size == DpSize(640.dp, 512.dp)
      }
      fixture.awaitUntil("the camera target to land on the resized screen center") {
        fixture.session.screenLocationFromPosition(StartCamera.center).isNear(WideScreenCenter)
      }
    }
  }

  @Test
  fun batched_overlay_projection_matches_single_projections_and_respects_globe_occlusion() =
    runMapTest {
      BridgeMapFixture.create(initialExtent = MapExtent.fromLogical(200, 200, 1.0)).use { fixture ->
        fixture.session.setCameraConstraints(CameraConstraints.Fixed)
        fixture.loadStyle(BaseStyle.Empty)
        val near = Position(0.0, 0.0)
        val beside = Position(20.0, 0.0)
        val far = Position(180.0, 0.0)
        val positions = listOf(near, far, far, beside)
        val checkOcclusion = booleanArrayOf(true, true, false, true)

        fixture.session.setCameraPosition(CameraPosition(center = near, zoom = 1.0))
        fixture.awaitUntil("the flat camera to apply") {
          val vp = fixture.session.getViewport()
          vp != null && abs(vp.cameraPosition.zoom - 1.0) < 0.01
        }

        // Flat Mercator: nothing is occluded on either the live snapshot or a presented frame.
        assertEquals(emptyList(), fixture.session.overlayScreenLocations(emptyList()))
        val flatLiveBatch =
          assertNotNull(fixture.session.overlayScreenLocations(positions, checkOcclusion))
        assertEquals(positions.size, flatLiveBatch.size)
        for (index in positions.indices) {
          assertEquals(
            fixture.session.screenLocationFromPosition(positions[index]),
            flatLiveBatch[index],
          )
        }

        fixture.renderFrameProjection().let { projection ->
          fixture.session.presentFrame(projection, MapDestination(0, 0, 200, 200), 1.0)
          val flatFrameBatch =
            assertNotNull(fixture.session.overlayScreenLocations(positions, checkOcclusion))
          assertEquals(positions.size, flatFrameBatch.size)
          for (index in positions.indices) {
            assertEquals(
              fixture.session.screenLocationFromPosition(positions[index]),
              flatFrameBatch[index],
            )
          }
          fixture.session.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
        }

        // Globe: far-side points with checkOcclusion=true yield null; checkOcclusion=false still
        // projects for placedTowards, on both the live snapshot and a presented frame.
        fixture.style?.setProjection(Projection(ProjectionType.VerticalPerspective).toJson())
        fixture.session.setCameraPosition(CameraPosition(center = near, zoom = 1.0))
        fixture.awaitUntil("the globe viewport to report occlusion") {
          fixture.session.overlayScreenLocations(listOf(far), booleanArrayOf(true)) == listOf(null)
        }

        val globeLiveBatch =
          assertNotNull(fixture.session.overlayScreenLocations(positions, checkOcclusion))
        assertEquals(fixture.session.screenLocationFromPosition(near), globeLiveBatch[0])
        assertNull(globeLiveBatch[1])
        assertEquals(fixture.session.screenLocationFromPosition(far), globeLiveBatch[2])
        assertEquals(fixture.session.screenLocationFromPosition(beside), globeLiveBatch[3])
        assertEquals(
          listOf(null),
          fixture.session.overlayScreenLocations(listOf(far), booleanArrayOf(true)),
        )

        fixture.renderFrameProjection().let { projection ->
          fixture.session.presentFrame(projection, MapDestination(0, 0, 200, 200), 1.0)
          val globeFrameBatch =
            assertNotNull(fixture.session.overlayScreenLocations(positions, checkOcclusion))
          assertEquals(fixture.session.screenLocationFromPosition(near), globeFrameBatch[0])
          assertNull(globeFrameBatch[1])
          assertEquals(fixture.session.screenLocationFromPosition(far), globeFrameBatch[2])
          assertEquals(fixture.session.screenLocationFromPosition(beside), globeFrameBatch[3])
          fixture.session.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
        }
      }
    }

  private fun DpOffset?.isNear(other: DpOffset): Boolean =
    this != null &&
      abs(x.value - other.x.value) <= PixelTolerance &&
      abs(y.value - other.y.value) <= PixelTolerance

  private companion object {
    const val PixelTolerance = 1.0

    const val TargetTolerance = 1e-9

    val ScreenCenter = DpOffset(256.dp, 256.dp)

    val WideExtent: MapExtent = MapExtent.fromLogical(width = 640, height = 512, scaleFactor = 1.0)

    val WideScreenCenter = DpOffset(320.dp, 256.dp)

    val StartCamera = CameraPosition(center = Position(11.0, 47.0), zoom = 2.0)

    val RotatedCamera =
      CameraPosition(center = Position(11.0, 47.0), zoom = 5.0, bearing = 45.0, pitch = 40.0)
  }
}
