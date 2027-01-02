package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.NorthDirection
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapViewportExtents
import org.maplibre.compose.map.internal.toDpOffset
import org.maplibre.compose.map.internal.toLatLng
import org.maplibre.compose.map.internal.toPosition
import org.maplibre.compose.map.internal.toScreenPoint
import org.maplibre.compose.map.internal.unprojectedCorners
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.skipMapTest
import org.maplibre.nativeffi.CameraProjection as FfiCameraProjection
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.Focus
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapOptions
import org.maplibre.nativeffi.ObliqueProjection
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.nativeffi.ViewLocationInfoField
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.International.Meters

class MapViewportTest {
  @Test
  fun viewport_reads_reuse_the_snapshot_until_the_camera_changes() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitRendered()
      val session = fixture.session
      val previous = assertNotNull(session.getViewport())
      assertEquals(previous, fixture.state.awaitViewport())
      assertSame(previous, session.getViewport())
      val nextCamera = previous.cameraPosition.copy(zoom = previous.cameraPosition.zoom + 1.0)
      session.setCameraPosition(nextCamera)
      fixture.awaitUntil("the changed viewport") {
        session.getViewport()?.cameraPosition == nextCamera
      }
      val next = assertNotNull(session.getViewport())
      assertNotSame(previous, next)
      assertSame(next, session.getViewport())
      assertEquals(next, fixture.state.awaitViewport())
      assertEquals(nextCamera, next.cameraPosition)
    }
  }

  @Test
  fun ground_scale_uses_the_native_projection_in_logical_pixels() = runMapTest {
    BridgeMapFixture.create(initialExtent = BridgeMapFixture.RetinaExtent).use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setCameraPosition(CameraPosition(center = Position(10.0, 60.0), zoom = 9.0))
      fixture.awaitUntil("the requested viewport") {
        fixture.session.getViewport()?.cameraPosition?.zoom == 9.0
      }
      val session = fixture.session
      val viewport = assertNotNull(session.getViewport())
      val expected =
        assertNotNull(
          session.readMap { map ->
            val view = map.getSnapshot().view
            val lon = viewport.cameraPosition.center.longitude
            listOf(viewport.cameraPosition.center.latitude, -90.0, 90.0).map { lat ->
              assertNotNull(
                map
                  .getLocationInfo(view, LatLng(lat, lon), ViewLocationInfoField.METERS_PER_PIXEL)
                  .metersPerPixel,
              )
            }
          },
        )
      assertEquals(expected[0], assertNotNull(session.getViewport()).metersPerDpAtCenter())
      assertEquals(
        expected[0],
        viewport.metersPerDpAtLatitude(viewport.cameraPosition.center.latitude),
      )
      assertEquals(expected[1], viewport.metersPerDpAtLatitude(-100.0))
      assertEquals(expected[2], viewport.metersPerDpAtLatitude(100.0))
    }
  }

  @Test
  fun viewport_insets_do_not_stop_an_unanchored_camera_animation() = runMapTest {
    if (systemAnimatorDurationScale() == 0f) skipMapTest("System animations are disabled")
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.loadStyle(BaseStyle.Empty)
      val start = CameraPosition(zoom = 3.0, focus = TransformOrigin(0.5f, 0.6f))
      state.moveCamera(start.toCameraUpdate())
      fixture.awaitUntil("the starting camera") {
        fixture.session.getCameraPosition().zoom == start.zoom
      }
      val target = start.copy(zoom = 8.0, bearing = 90.0)
      val animation = async {
        state.animateCamera(target.toCameraUpdate(), CameraAnimation.Ease { duration = 2.seconds })
      }
      fixture.awaitUntil("the camera animation to advance") {
        fixture.session.getCameraPosition().zoom > start.zoom + 0.1
      }
      assertFalse(animation.isCompleted, "the inset update must happen during the animation")
      val before = fixture.session.getCameraPosition()
      fixture.session.setViewportInsets(PaddingValues(top = 24.dp))
      fixture.awaitFrames(frames = 2)
      assertFalse(animation.isCompleted, "changing insets must not finish unrelated tracks")
      assertTrue(
        state.cameraMotion.inProgress,
        "ending the inset command must not report the camera idle",
      )
      fixture.awaitUntil("the camera animation to finish after changing insets") {
        animation.isCompleted
      }
      animation.await()
      assertFalse(state.cameraMotion.inProgress, "the final camera completion must report idle")
      val after = fixture.session.getCameraPosition()
      assertTrue(after.zoom > before.zoom, "zoom stopped at the inset update")
      assertTrue(after.bearing > before.bearing, "bearing stopped at the inset update")
      assertEquals(target.zoom, after.zoom, 0.0001)
      assertEquals(target.bearing, after.bearing, 0.0001)
      assertEquals(start.focus, after.focus)
      assertEquals(24.0, fixture.session.readMap { it.viewportPadding().top })
    }
  }

  @Test
  fun camera_position_tracks_applied_viewport_across_reentrant_requests() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitSettled()
      fixture.renderingPaused = true
      val state = fixture.state
      val first = CameraPosition(zoom = 4.0)
      val next = CameraPosition(zoom = 7.0)
      var requested = false
      var atFirstEnd: CameraPosition? = null
      val collector =
        launch(Dispatchers.Unconfined) {
          state.events.collect { event ->
            if (!requested && event is MapEvent.CameraMoveStarted) {
              requested = true
              state.moveCamera(next.toCameraUpdate())
            }
            if (event is MapEvent.CameraMoveEnded && atFirstEnd == null) {
              atFirstEnd = state.cameraPosition
            }
          }
        }

      state.moveCamera(first.toCameraUpdate())
      fixture.awaitUntil("the second camera to apply without rendering", timeout = 3.seconds) {
        state.viewport?.cameraPosition?.zoom == next.zoom
      }
      collector.cancel()
      assertEquals(first, atFirstEnd)
      assertEquals(next, state.cameraPosition)
    }
  }

  @Test
  fun detach_retains_last_applied_camera_position() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitSettled()
      val state = fixture.state
      val applied = CameraPosition(zoom = 6.5)

      state.moveCamera(applied.toCameraUpdate())
      fixture.awaitUntil("the camera to apply") { state.cameraPosition.zoom == applied.zoom }
      state.attachmentAuthority.clearPresentation()

      assertEquals(applied, state.cameraPosition)
    }
  }

  @Test
  fun pre_viewport_write_observer_cannot_reverse_camera_command_order() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      val targetCenter = Position(1.0, 2.0)
      val first = CameraPosition(center = targetCenter, zoom = 4.0)
      fixture.session.detachPresentation()
      state.attachmentAuthority.clearPresentation()
      state.attachmentAuthority.commitPresentation(
        org.maplibre.compose.map.MapPresentationToken(1L),
        fixture.session,
      )
      kotlin.test.assertNull(state.viewport)

      var nestedIssued = false
      val observer =
        androidx.compose.runtime.snapshots.Snapshot.takeMutableSnapshot(
          writeObserver = {
            if (!nestedIssued) {
              nestedIssued = true
              state.moveCamera(CameraUpdate(zoom = 9.0))
            }
          },
        )
      try {
        observer.enter { state.moveCamera(first.toCameraUpdate()) }
        observer.apply().check()
      } finally {
        observer.dispose()
      }
      assertEquals(targetCenter, state.cameraPosition.center)
      assertEquals(9.0, state.cameraPosition.zoom, 0.0001)
      val engineCamera = requireNotNull(fixture.session.readMap { it.camera() })
      assertEquals(targetCenter.longitude, engineCamera.center.longitude, 0.0001)
      assertEquals(targetCenter.latitude, engineCamera.center.latitude, 0.0001)
      assertEquals(9.0, engineCamera.zoom, 0.0001)
    }
  }

  @Test
  fun move_camera_cancels_pending_fit_waiting_for_viewport() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyleBeforeRendering(BaseStyle.Empty)
      kotlin.test.assertNull(state.viewport)
      val fitJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
          state.fitCameraToBounds(
            org.maplibre.spatialk.geojson.BoundingBox(
              southwest = Position(-10.0, -10.0),
              northeast = Position(10.0, 10.0),
            ),
          )
        }
      assertTrue(fitJob.isActive)

      val target = Position(11.0, 47.0)
      state.moveCamera(CameraUpdate(center = target, zoom = 8.0))
      fitJob.join()
      assertTrue(fitJob.isCancelled)

      // Pending animateCameraToBounds waiting for a viewport is also cancelled by moveCamera.
      val animateFitJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
          state.animateCameraToBounds(
            org.maplibre.spatialk.geojson.BoundingBox(
              southwest = Position(-10.0, -10.0),
              northeast = Position(10.0, 10.0),
            ),
          )
        }
      assertTrue(animateFitJob.isActive)
      state.moveCamera(CameraUpdate(center = target, zoom = 8.0))
      animateFitJob.join()
      assertTrue(animateFitJob.isCancelled)

      // Pending animateCamera waiting for a viewport is also cancelled by moveCamera.
      val animateZoomJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
          state.animateCamera(CameraUpdate(zoom = 12.0))
        }
      assertTrue(animateZoomJob.isActive)
      state.moveCamera(CameraUpdate(center = target, zoom = 8.0))
      animateZoomJob.join()
      assertTrue(animateZoomJob.isCancelled)

      fixture.renderingPaused = false
      fixture.awaitUntil("moved camera to apply after viewport arrives") {
        val current = state.viewport?.cameraPosition ?: return@awaitUntil false
        fixture.hasRendered &&
          abs(current.center.longitude - target.longitude) < 1e-4 &&
          abs(current.center.latitude - target.latitude) < 1e-4 &&
          abs(current.zoom - 8.0) < 1e-4
      }
      val applied = requireNotNull(state.viewport?.cameraPosition)
      assertEquals(target.longitude, applied.center.longitude, 1e-4)
      assertEquals(target.latitude, applied.center.latitude, 1e-4)
      assertEquals(8.0, applied.zoom, 1e-4)
    }
  }

  @Test
  fun move_camera_with_focus_keeps_viewport_insets_and_preserves_other_fields() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setViewportInsets(PaddingValues(start = 40.dp, top = 24.dp))
      val start =
        CameraPosition(
          center = Position(1.0, 2.0),
          zoom = 5.0,
          bearing = 30.0,
          focus = TransformOrigin(0.5f, 0.4f),
        )
      val insets = EdgeInsets(top = 24.0, left = 40.0, bottom = 0.0, right = 0.0)
      state.moveCamera(start.toCameraUpdate())
      fixture.awaitUntil("the starting camera") {
        state.cameraPosition.zoom == start.zoom &&
          state.cameraPosition.focus == start.focus &&
          fixture.session.readMap { it.viewportPadding() } == insets
      }

      val updatedFocus = TransformOrigin(0.25f, 0.75f)
      state.moveCamera(CameraUpdate(focus = updatedFocus))
      fixture.awaitUntil("the focus move to apply") {
        state.cameraPosition.focus == updatedFocus &&
          fixture.session.readMap { it.camera().focus } == Focus(0.25, 0.75)
      }
      assertEquals(insets, fixture.session.readMap { it.viewportPadding() })
      assertEquals(start.center.longitude, state.cameraPosition.center.longitude, 0.001)
      assertEquals(start.center.latitude, state.cameraPosition.center.latitude, 0.001)
      assertEquals(start.zoom, state.cameraPosition.zoom, 0.001)
      assertEquals(start.bearing, state.cameraPosition.bearing, 0.001)

      // A follow-up move without a focus keeps both the focus and the viewport insets.
      state.moveCamera(CameraUpdate(zoom = 7.0))
      fixture.awaitUntil("the zoom move to apply") { abs(state.cameraPosition.zoom - 7.0) < 0.001 }
      assertEquals(updatedFocus, state.cameraPosition.focus)
      assertEquals(insets, fixture.session.readMap { it.viewportPadding() })
    }
  }

  @Test
  fun move_camera_before_viewport_merges_fields_and_applies_on_attach() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyleBeforeRendering(BaseStyle.Empty)
      fixture.session.setViewportInsets(PaddingValues(top = 24.dp))

      val targetCenter = Position(-74.006, 40.7128)
      val targetFocus = TransformOrigin(0.5f, 0.75f)
      state.moveCamera(CameraUpdate(center = targetCenter))
      state.moveCamera(CameraUpdate(zoom = 8.0, focus = targetFocus))
      state.moveCamera(CameraUpdate(pitch = 30.0))

      assertEquals(targetCenter, state.cameraPosition.center)
      assertEquals(8.0, state.cameraPosition.zoom, 0.0001)
      assertEquals(30.0, state.cameraPosition.pitch, 0.0001)
      assertEquals(targetFocus, state.cameraPosition.focus)

      fixture.renderingPaused = false
      fixture.awaitUntil("the merged pre-viewport camera to apply on attach") {
        fixture.hasRendered &&
          state.viewport != null &&
          fixture.session.readMap { it.viewportPadding() } ==
            EdgeInsets(top = 24.0, left = 0.0, bottom = 0.0, right = 0.0)
      }
      assertEquals(targetCenter.longitude, state.cameraPosition.center.longitude, 0.001)
      assertEquals(targetCenter.latitude, state.cameraPosition.center.latitude, 0.001)
      assertEquals(8.0, state.cameraPosition.zoom, 0.001)
      assertEquals(30.0, state.cameraPosition.pitch, 0.001)
      assertEquals(targetFocus, state.cameraPosition.focus)
    }
  }

  @Test
  fun move_camera_while_detached_merges_fields_and_applies_on_attach() = runMapTest {
    BridgeMapFixture.create(present = false).use { fixture ->
      val state = fixture.state
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      val initial = CameraPosition(center = Position(1.0, 2.0), zoom = 6.0, bearing = 45.0)
      state.moveCamera(initial.toCameraUpdate())

      val movedCenter = Position(10.0, 20.0)
      state.moveCamera(CameraUpdate(center = movedCenter))
      state.moveCamera(CameraUpdate(pitch = 25.0))
      assertEquals(initial.copy(center = movedCenter, pitch = 25.0), state.cameraPosition)

      val token = state.reservePresentation()
      fixture.session.beginPresentationAttachment()
      state.publishPresentation(token, fixture.session)
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitUntil("the detached moves to apply on attach") {
        val pos = state.viewport?.cameraPosition
        pos != null &&
          abs(pos.center.longitude - movedCenter.longitude) < 0.001 &&
          abs(pos.center.latitude - movedCenter.latitude) < 0.001 &&
          abs(pos.pitch - 25.0) < 0.001
      }
      assertEquals(initial.zoom, state.cameraPosition.zoom, 0.001)
      assertEquals(initial.bearing, state.cameraPosition.bearing, 0.001)
      assertEquals(25.0, state.cameraPosition.pitch, 0.001)
    }
  }

  @Test
  fun camera_events_describe_the_snapshot_camera() = runMapTest {
    if (systemAnimatorDurationScale() == 0f) skipMapTest("System animations are disabled")
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.loadStyle(BaseStyle.Empty)
      val start = CameraPosition(zoom = 3.0)
      state.moveCamera(start.toCameraUpdate())
      fixture.awaitUntil("the starting camera") { state.cameraPosition.zoom == start.zoom }
      fixture.awaitSettled()
      val moved = mutableListOf<CameraPosition>()
      var ended: CameraPosition? = null
      // An unconfined collector runs at the emission, so it reads the camera that event published.
      val collector =
        launch(Dispatchers.Unconfined) {
          state.events.collect { event ->
            if (event == MapEvent.CameraMoved) moved += state.cameraPosition
            if (event is MapEvent.CameraMoveEnded) ended = state.cameraPosition
          }
        }

      val target = start.copy(zoom = 6.0, bearing = 45.0)
      val animation = async {
        state.animateCamera(
          target.toCameraUpdate(),
          CameraAnimation.Ease { duration = 500.milliseconds },
        )
      }
      fixture.awaitUntil("the camera animation to finish") { animation.isCompleted }
      animation.await()
      fixture.awaitFrames(frames = 2)
      collector.cancel()

      assertTrue(
        moved.any { it.zoom > start.zoom && it.zoom < target.zoom },
        "a move event must see the camera between its start and target: ${moved.map { it.zoom }}",
      )
      val last = assertNotNull(ended)
      assertEquals(target.zoom, last.zoom, 0.0001)
      assertEquals(target.bearing, last.bearing, 0.0001)
    }
  }

  @Test
  fun inset_changes_before_the_first_frame_preserve_the_requested_camera() = runMapTest {
    checkInitialInsets(pitch = 0.0, cameraAfterInsets = false)
  }

  @Test
  fun a_camera_set_before_the_first_frame_does_not_apply_pending_insets_to_the_bootstrap_size() =
    runMapTest {
      checkInitialInsets(pitch = 30.0, cameraAfterInsets = true)
    }

  @Test
  fun an_animation_requested_before_the_first_viewport_reaches_its_target() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.loadStyleBeforeRendering(BaseStyle.Empty)
      fixture.session.setViewportInsets(PaddingValues(top = 24.dp))
      val target = CameraPosition(center = Position(-74.006, 40.7128), zoom = 5.0)
      val animation =
        async(start = CoroutineStart.UNDISPATCHED) {
          state.animateCamera(
            target.toCameraUpdate(),
            CameraAnimation.Fly { duration = 200.milliseconds },
          )
        }
      fixture.renderingPaused = false
      fixture.awaitUntil("the startup animation to finish") { animation.isCompleted }
      animation.await()
      assertEquals(target.zoom, fixture.session.getCameraPosition().zoom, 0.0001)
    }
  }

  @Test
  fun raw_platform_map_access_that_changes_the_transform_refreshes_the_viewport() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      val state = fixture.state
      fixture.bindState(state)
      fixture.loadStyle(BaseStyle.Empty)
      val camera = CameraPosition(center = Position(-74.006, 40.7128), zoom = 9.0, pitch = 45.0)
      state.moveCamera(camera.toCameraUpdate())
      fixture.awaitUntil("the starting viewport") {
        fixture.session.getCameraPosition().zoom == camera.zoom &&
          fixture.session.getViewport() != null
      }
      val before = fixture.session.getViewport()?.visibleRegion()

      // A projection mode change moves the viewport's corners without a camera event.
      state
        .withMapHandle {
          map.setOptions(
            MapOptions(
              cameraProjection =
                FfiCameraProjection.Oblique(ObliqueProjection(ScreenPoint(0.5, -0.5))),
            ),
          )
        }
        .await()
      val engineRegion = fixture.session.readMap { map -> map.visibleRegion() }
      assertNotEquals(before, engineRegion, "the raw access must move the viewport")

      fixture.awaitUntil("the viewport to reflect the raw access", timeout = 10.seconds) {
        fixture.session.getViewport()?.visibleRegion() == engineRegion
      }
      assertEquals(engineRegion, fixture.session.getViewport()?.visibleRegion())
    }
  }

  @Test
  fun viewport_reports_north_direction_bearing_for_heading_and_globe_occlusion() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      val rotated = CameraPosition(center = Position(0.0, 0.0), zoom = 6.0, bearing = 30.0)
      fixture.session.setCameraPosition(rotated)
      fixture.awaitUntil("the rotated viewport") {
        val bearing = fixture.session.getViewport()?.cameraPosition?.bearing
        bearing != null && abs(bearing - 30.0) < 0.01
      }

      val mercatorViewport = assertNotNull(fixture.session.getViewport())
      val north = mercatorViewport.northDirection as? NorthDirection.Angle
      assertNotNull(north)
      assertEquals(-30.0, north.angleDegrees, 0.01)
      val northAtCenter = mercatorViewport.northDirectionAt(rotated.center) as? NorthDirection.Angle
      assertNotNull(northAtCenter)
      assertEquals(-30.0, northAtCenter.angleDegrees, 0.01)
      assertEquals(0.0, assertNotNull(mercatorViewport.bearingForHeading(0.0)), 0.01)
      assertEquals(90.0, assertNotNull(mercatorViewport.bearingForHeading(90.0)), 0.01)
      assertFalse(mercatorViewport.isPositionOccluded(Position(180.0, 0.0)))
      assertEquals(null, mercatorViewport.terrainElevation(rotated.center))

      fixture.style?.setProjection(Projection(ProjectionType.VerticalPerspective).toJson())
      fixture.session.setCameraPosition(CameraPosition(center = Position(0.0, 0.0), zoom = 1.0))
      fixture.awaitUntil("the globe viewport") {
        val vp = fixture.session.getViewport()
        vp != null && vp.cameraPosition.zoom == 1.0 && vp.isPositionOccluded(Position(180.0, 0.0))
      }
      val globeViewport = assertNotNull(fixture.session.getViewport())
      assertFalse(globeViewport.isPositionOccluded(Position(0.0, 0.0)))
      assertTrue(globeViewport.isPositionOccluded(Position(180.0, 0.0)))
    }
  }

  @Test
  fun viewport_projections_match_the_engine_for_each_camera() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)

      val moves =
        listOf(
          CameraPosition(
            center = Position(-122.4194, 37.7749),
            zoom = 10.0,
            bearing = 35.0,
            pitch = 25.0,
            focus = TransformOrigin(0.6f, 0.55f),
          ),
          CameraPosition(
            center = Position(139.6917, 35.6895),
            zoom = 12.5,
            bearing = 140.0,
            pitch = 45.0,
            focus = TransformOrigin(0.45f, 0.4f),
          ),
          CameraPosition(center = Position(2.3522, 48.8566), zoom = 8.0),
        )

      for ((index, target) in moves.withIndex()) {
        fixture.session.setCameraPosition(target)
        fixture.awaitUntil("camera move $index to apply") {
          val current = fixture.session.getViewport()?.cameraPosition ?: return@awaitUntil false
          abs(current.zoom - target.zoom) < 1e-4 &&
            abs(current.center.longitude - target.center.longitude) < 1e-4 &&
            abs(current.center.latitude - target.center.latitude) < 1e-4 &&
            abs(current.bearing - target.bearing) < 1e-4 &&
            abs(current.pitch - target.pitch) < 1e-4 &&
            current.focus == target.focus
        }

        val viewport = assertNotNull(fixture.session.getViewport())
        val samplePoint = DpOffset(90.dp, 140.dp)
        val bounds = assertNotNull(viewport.visibleBounds())
        val region = assertNotNull(viewport.visibleRegion())
        val metersPerDp = assertNotNull(viewport.metersPerDpAtCenter())
        val projectedCenter = assertNotNull(viewport.screenLocationFromPosition(target.center))
        val unprojectedPoint = assertNotNull(viewport.positionFromScreenLocation(samplePoint))
        // Direct MapViewport queries convert in the same view.
        assertEquals(projectedCenter, fixture.session.screenLocationFromPosition(target.center))
        assertEquals(unprojectedPoint, fixture.session.positionFromScreenLocation(samplePoint))

        // Every result must match the engine's conversions in the same snapshot's view.
        fixture.session.readMap { map ->
          val view = map.getSnapshot().view
          val expectedExtents = MapViewportExtents(map.unprojectedCorners(view, viewport.size))
          assertEquals(expectedExtents.bounds, bounds)
          assertEquals(expectedExtents.region, region)
          assertEquals(
            map.getLocationInfo(view, null, ViewLocationInfoField.METERS_PER_PIXEL).metersPerPixel,
            metersPerDp,
          )
          assertEquals(
            map
              .pixelsForLatLngs(view, listOf(target.center.toLatLng()))
              .single()
              .point
              .toDpOffset(),
            projectedCenter,
          )
          assertEquals(
            map
              .latLngsForPixels(view, listOf(samplePoint.toScreenPoint()), wrapped = false)
              .single()
              .toPosition(),
            unprojectedPoint,
          )
        }
      }

      // A camera across the antimeridian converts in its own copy of the world.
      fixture.session.setCameraConstraints(
        CameraConstraints {
          boundingBox =
            BoundingBox(southwest = Position(170.0, -20.0), northeast = Position(220.0, 20.0))
        },
      )
      val antimeridian = CameraPosition(center = Position(195.0, 10.0), zoom = 6.0)
      fixture.session.setCameraPosition(antimeridian)
      fixture.awaitUntil("antimeridian camera to apply") {
        val current = fixture.session.getViewport()?.cameraPosition ?: return@awaitUntil false
        abs(current.center.longitude - antimeridian.center.longitude) < 1e-4 &&
          abs(current.center.latitude - antimeridian.center.latitude) < 1e-4
      }
      val antimeridianViewport = assertNotNull(fixture.session.getViewport())
      val antimeridianPos =
        assertNotNull(antimeridianViewport.positionFromScreenLocation(DpOffset(100.dp, 100.dp)))
      assertTrue(
        antimeridianPos.longitude > 180.0,
        "Expected unwrapped longitude > 180°, got $antimeridianPos",
      )
      val antimeridianBounds = assertNotNull(antimeridianViewport.visibleBounds())
      fixture.session.readMap { map ->
        assertEquals(
          MapViewportExtents(
              map.unprojectedCorners(map.getSnapshot().view, antimeridianViewport.size),
            )
            .bounds,
          antimeridianBounds,
        )
      }
    }
  }

  @Test
  fun stationary_viewport_observes_terrain_ground_after_dem_tile_renders() = runMapTest {
    val releaseTile = CompletableDeferred<Unit>()
    val provider =
      MapResourceProvider(
        accepts = { it.url.startsWith("https://dem.test/") },
        load = {
          releaseTile.await()
          MapResourceLoad.Bytes(TerrariumDemTile1024m)
        },
      )
    BridgeMapFixture.create(resourceConfig = MapResourceConfig(provider = provider)).use { fixture
      ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      val center = Position(0.0, 0.0)
      fixture.loadStyle(
        BaseStyle.Json(
          """
          {
            "version": 8,
            "sources": {
              "dem": {
                "type": "raster-dem",
                "encoding": "terrarium",
                "tiles": ["https://dem.test/{z}/{x}/{y}.png"],
                "minzoom": 0,
                "maxzoom": 0
              }
            },
            "terrain": { "source": "dem", "exaggeration": 1.0 },
            "layers": []
          }
          """
            .trimIndent(),
        ),
      )
      fixture.session.setCameraPosition(CameraPosition(center = center, zoom = 2.0))
      fixture.awaitUntil("the terrain viewport to apply") {
        val vp = fixture.session.getViewport() ?: return@awaitUntil false
        abs(vp.cameraPosition.zoom - 2.0) < 1e-4
      }
      fixture.awaitRendered()
      val stationaryViewport = assertNotNull(fixture.session.getViewport())
      val beforeDem = stationaryViewport.terrainElevation(center)
      assertTrue(
        beforeDem == null || abs(beforeDem.toDouble(Meters)) < 1.0,
        "Expected flat/missing elevation before DEM tile loads, got $beforeDem",
      )

      releaseTile.complete(Unit)
      fixture.awaitUntil("the rendered DEM tile to publish ground elevation") {
        val elevation = stationaryViewport.terrainElevation(center)
        elevation != null && abs(elevation.toDouble(Meters) - 1024.0) < 5.0
      }
    }
  }

  @Test
  fun retained_viewport_stays_isolated_across_moves_threads_and_close() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      val cameraA =
        CameraPosition(center = Position(11.0, 47.0), zoom = 6.0, bearing = 30.0, pitch = 20.0)
      fixture.session.setCameraPosition(cameraA)
      fixture.awaitUntil("camera A") {
        val current = fixture.session.getViewport()?.cameraPosition ?: return@awaitUntil false
        abs(current.zoom - cameraA.zoom) < 1e-4 && abs(current.bearing - cameraA.bearing) < 1e-4
      }
      val viewportA = assertNotNull(fixture.session.getViewport())
      val boundsA = assertNotNull(viewportA.visibleBounds())

      val cameraB =
        CameraPosition(center = Position(-74.0, 40.7), zoom = 11.0, bearing = 120.0, pitch = 50.0)
      fixture.session.setCameraPosition(cameraB)
      fixture.awaitUntil("camera B") {
        val current = fixture.session.getViewport()?.cameraPosition ?: return@awaitUntil false
        abs(current.zoom - cameraB.zoom) < 1e-4 && abs(current.bearing - cameraB.bearing) < 1e-4
      }
      val viewportB = assertNotNull(fixture.session.getViewport())
      assertNotEquals(boundsA, viewportB.visibleBounds())

      // Converting in a view that is no longer current can differ in the last bits.
      withContext(Dispatchers.Default) {
        val retained = assertNotNull(viewportA.visibleBounds())
        assertEquals(boundsA.southwest.longitude, retained.southwest.longitude, 1e-9)
        assertEquals(boundsA.southwest.latitude, retained.southwest.latitude, 1e-9)
        assertEquals(boundsA.northeast.longitude, retained.northeast.longitude, 1e-9)
        assertEquals(boundsA.northeast.latitude, retained.northeast.latitude, 1e-9)
      }

      assertNotNull(viewportA.metersPerDpAtCenter())

      fixture.session.close()
      fixture.session.awaitClosed()
      assertNull(viewportA.visibleBounds())
      assertNull(viewportA.metersPerDpAtCenter())
    }
  }

  @Test
  fun projection_extent_and_style_changes_reach_the_viewport() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.loadStyle(BaseStyle.Empty)
      val startCamera = CameraPosition(center = Position(0.0, 0.0), zoom = 8.0, pitch = 45.0)
      fixture.session.setCameraPosition(startCamera)
      fixture.awaitUntil("the starting camera") {
        val vp = fixture.session.getViewport() ?: return@awaitUntil false
        abs(vp.cameraPosition.zoom - startCamera.zoom) < 1e-4 &&
          abs(vp.cameraPosition.pitch - startCamera.pitch) < 1e-4
      }
      val perspectiveRegion = assertNotNull(fixture.session.getViewport()?.visibleRegion())

      // A camera projection change reaches the viewport.
      fixture.session.setRenderSettings(
        RenderOptions { cameraProjection = CameraProjection.Oblique(0.5, -0.5) },
      )
      fixture.awaitUntil("oblique projection to apply") {
        fixture.session.getViewport()?.visibleRegion() != perspectiveRegion
      }
      val obliqueRegion = assertNotNull(fixture.session.getViewport()?.visibleRegion())
      assertEquals(fixture.session.readMap { it.visibleRegion() }, obliqueRegion)

      // So does a resize.
      fixture.extent = MapExtent.fromLogical(width = 640, height = 360, scaleFactor = 1.0)
      fixture.awaitUntil("resized extent to apply") {
        fixture.session.getViewport()?.size == DpSize(640.dp, 360.dp)
      }
      val resizedRegion = assertNotNull(fixture.session.getViewport()?.visibleRegion())
      assertNotEquals(obliqueRegion, resizedRegion)
      assertEquals(fixture.session.readMap { it.visibleRegion() }, resizedRegion)

      // So does a switch of the style's projection to the globe.
      fixture.style?.setProjection(Projection(ProjectionType.VerticalPerspective).toJson())
      fixture.session.setCameraPosition(CameraPosition(center = Position(0.0, 0.0), zoom = 1.0))
      fixture.awaitUntil("globe projection to apply") {
        val vp = fixture.session.getViewport() ?: return@awaitUntil false
        abs(vp.cameraPosition.zoom - 1.0) < 1e-4 && vp.isPositionOccluded(Position(180.0, 0.0))
      }

      // And the viewport keeps converting after a style reload.
      fixture.loadStyle(BaseStyle.Json("""{"version":8,"sources":{},"layers":[]}"""))
      assertNotNull(fixture.session.getViewport()?.visibleBounds())
    }
  }

  @Test
  fun viewport_exposes_applied_insets_and_focusFor_places_center_in_inset_frame() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitRendered()

      val appliedInsets = DpPadding(left = 40.dp, top = 60.dp, right = 20.dp, bottom = 10.dp)
      fixture.session.setViewportInsets(appliedInsets)
      fixture.awaitUntil("applied viewport insets") {
        fixture.session.getViewport()?.insets == appliedInsets
      }

      val viewport = assertNotNull(fixture.session.getViewport())
      assertEquals(appliedInsets, viewport.insets)

      val sheetMargin = DpPadding(bottom = 180.dp, right = 30.dp)
      val focus = assertNotNull(viewport.focusFor(sheetMargin))
      val center = Position(10.0, 50.0)
      fixture.session.setCameraPosition(CameraPosition(center = center, zoom = 12.0, focus = focus))
      fixture.awaitUntil("camera with focusFor margin") {
        fixture.session.getViewport()?.cameraPosition?.focus == focus
      }

      val updated = assertNotNull(fixture.session.getViewport())
      val projected = assertNotNull(updated.screenLocationFromPosition(center))
      val expectedX =
        appliedInsets.left.value +
          sheetMargin.left.value +
          (updated.size.width.value -
            appliedInsets.left.value -
            appliedInsets.right.value -
            sheetMargin.left.value -
            sheetMargin.right.value) / 2f
      val expectedY =
        appliedInsets.top.value +
          sheetMargin.top.value +
          (updated.size.height.value -
            appliedInsets.top.value -
            appliedInsets.bottom.value -
            sheetMargin.top.value -
            sheetMargin.bottom.value) / 2f
      assertEquals(expectedX, projected.x.value, 0.5f)
      assertEquals(expectedY, projected.y.value, 0.5f)
    }
  }

  private suspend fun MapHandle.visibleRegion(): VisibleRegion {
    val extent = size()
    val view = getSnapshot().view
    return MapViewportExtents(
        unprojectedCorners(view, DpSize(extent.width.toInt().dp, extent.height.toInt().dp)),
      )
      .region
  }

  private suspend fun checkInitialInsets(pitch: Double, cameraAfterInsets: Boolean) {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyleBeforeRendering(BaseStyle.Empty)
      val camera =
        CameraPosition(
          center = Position(-74.006, 40.7128),
          zoom = 9.5,
          pitch = pitch,
          focus = TransformOrigin(0.5f, 0.4f),
        )
      if (!cameraAfterInsets) fixture.session.setCameraPosition(camera, null)
      fixture.session.setViewportInsets(PaddingValues(start = 392.dp, top = 28.dp))
      fixture.session.setCameraConstraints(CameraConstraints.Standard)
      fixture.session.setViewportInsets(PaddingValues(start = 392.dp, top = 24.dp))
      if (cameraAfterInsets) fixture.session.setCameraPosition(camera, null)
      // Let the map run the configuration while it still has its bootstrap size, without drawing.
      fixture.session.readMap { it.camera() }
      fixture.renderingPaused = false
      val insets = EdgeInsets(top = 24.0, left = 392.0, bottom = 0.0, right = 0.0)
      fixture.awaitUntil("the initial insets to reach the real viewport") {
        fixture.hasRendered && fixture.session.readMap { it.viewportPadding() } == insets
      }
      assertEquals(pitch, fixture.session.getCameraPosition().pitch, 0.0001)
      assertEquals(camera.focus, fixture.session.getCameraPosition().focus)
    }
  }
}

/** 4x4 RGB Terrarium DEM tile encoding a uniform +1024 m elevation (R=132, G=0, B=0). */
private val TerrariumDemTile1024m =
  Base64.decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR42mNoYWCAIwbiOADe9AhBHH4YgwAAAABJRU5ErkJggg==",
  )
