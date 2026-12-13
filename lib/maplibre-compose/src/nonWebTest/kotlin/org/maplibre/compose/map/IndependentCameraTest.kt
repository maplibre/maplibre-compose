package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import org.maplibre.compose.camera.CameraAnchor
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.skipMapTest
import org.maplibre.spatialk.geojson.Position

class IndependentCameraTest {
  @Test
  fun a_queued_camera_assignment_applies_before_a_following_partial_animation() = runMapTest {
    fixture().use { fixture ->
      val state = fixture.state
      val padding = DpPadding(bottom = 80.dp)
      state.setCameraPosition(state.cameraPosition.copy(padding = padding))
      fixture.awaitUntil("the initial padding") { state.cameraPosition.padding == padding }

      state.setCameraPosition(
        state.cameraPosition.copy(center = Position(1.0, 1.0), padding = DpPadding.Zero),
      )
      val animation =
        async(start = CoroutineStart.UNDISPATCHED) {
          state.animateCamera(
            CameraUpdate(center = Position(2.0, 2.0)),
            CameraAnimation.Ease { duration = 100.milliseconds },
          )
        }

      fixture.awaitUntil("the partial animation to finish") { animation.isCompleted }
      animation.await()
      assertEquals(2.0, state.cameraPosition.center.longitude, 0.001)
      assertEquals(2.0, state.cameraPosition.center.latitude, 0.001)
      assertEquals(DpPadding.Zero, state.cameraPosition.padding)
    }
  }

  @Test
  fun an_inset_change_queued_after_replacing_an_anchor_preserves_the_replacement() = runMapTest {
    fixture().use { fixture ->
      val state = fixture.state
      val anchored = async {
        state.animateCameraAround(
          CameraAnchor.Geographic(Position(0.0, 0.0)),
          zoom = 8.0,
          animation = CameraAnimation.Ease { duration = 3.seconds },
        )
      }
      fixture.awaitUntil("the anchor to start") { state.cameraPosition.zoom > 3.1 }
      // Both commands are submitted before main handles another map event.
      val replacement =
        async(start = CoroutineStart.UNDISPATCHED) {
          state.animateCamera(
            CameraUpdate(center = Position(1.0, 1.0), zoom = 6.0),
            CameraAnimation.Ease { duration = 1.seconds },
          )
        }
      fixture.session.setViewportInsets(PaddingValues(top = 24.dp))
      fixture.awaitUntil("the replacement to finish") { replacement.isCompleted }
      replacement.await()
      anchored.await()
      assertEquals(6.0, state.cameraPosition.zoom, 0.001)
    }
  }

  @Test
  fun disjoint_commands_finish_independently_and_cancellation_only_withdraws_the_waiter() =
    runMapTest {
      fixture().use { fixture ->
        val state = fixture.state
        val zoom = async {
          state.animateCamera(
            CameraUpdate(zoom = 8.0),
            CameraAnimation.Ease { duration = 3.seconds },
          )
        }
        fixture.awaitUntil("zoom to start") { state.cameraPosition.zoom > 3.1 }
        val bearing = async {
          state.animateCamera(
            CameraUpdate(bearing = 90.0),
            CameraAnimation.Ease { duration = 300.milliseconds },
          )
        }
        fixture.awaitUntil("bearing to finish independently") { bearing.isCompleted }
        bearing.await()
        assertFalse(zoom.isCompleted)
        assertTrue(state.isCameraMoving)
        assertEquals(90.0, state.cameraPosition.bearing, 0.001)
        assertTrue(state.cameraPosition.zoom < 8.0)
        zoom.cancel()
        fixture.awaitUntil("cancelled waiter to unwind") { zoom.isCompleted }
        fixture.awaitUntil("the abandoned zoom to finish") { state.cameraPosition.zoom >= 7.999 }
        assertEquals(90.0, state.cameraPosition.bearing, 0.001)
        fixture.awaitUntil("all movement to end") { !state.isCameraMoving }
      }
    }

  @Test
  fun replacing_zoom_preserves_the_older_commands_bearing_and_completion() = runMapTest {
    fixture().use { fixture ->
      val state = fixture.state
      val original = async {
        state.animateCamera(
          CameraUpdate(zoom = 8.0, bearing = 90.0),
          CameraAnimation.Ease { duration = 2.seconds },
        )
      }
      fixture.awaitUntil("the original command to start") { state.cameraPosition.bearing > 1.0 }
      val replacement = async {
        state.animateCamera(
          CameraUpdate(zoom = 5.0),
          CameraAnimation.Ease { duration = 100.milliseconds },
        )
      }
      fixture.awaitUntil("the replacement to finish") { replacement.isCompleted }
      replacement.await()
      assertFalse(original.isCompleted)
      assertTrue(state.isCameraMoving)
      assertTrue(state.cameraPosition.bearing < 90.0)
      assertEquals(5.0, state.cameraPosition.zoom, 0.001)
      fixture.awaitUntil("the original bearing to finish") { original.isCompleted }
      original.await()
      assertEquals(5.0, state.cameraPosition.zoom, 0.001)
      assertEquals(90.0, state.cameraPosition.bearing, 0.001)
    }
  }

  @Test
  fun replacing_a_coupled_target_stops_its_zoom_but_preserves_unrelated_bearing() = runMapTest {
    for (anchored in listOf(false, true)) {
      fixture().use { fixture ->
        val state = fixture.state
        val coupled = async {
          if (anchored)
            state.animateCameraAround(
              CameraAnchor.Geographic(Position(0.0, 0.0)),
              zoom = 8.0,
              animation = CameraAnimation.Ease { duration = 3.seconds },
            )
          else
            state.animateCamera(
              CameraUpdate(center = Position(10.0, 10.0), zoom = 8.0),
              CameraAnimation.Fly { duration = 3.seconds },
            )
        }
        fixture.awaitUntil("the coupled animation to start") {
          abs(state.cameraPosition.zoom - 3.0) > 0.1
        }
        val bearing = async {
          state.animateCamera(
            CameraUpdate(bearing = 90.0),
            CameraAnimation.Ease { duration = 1.seconds },
          )
        }
        fixture.awaitUntil("independent bearing to start") { state.cameraPosition.bearing > 1.0 }
        assertFalse(coupled.isCompleted, "bearing must not replace the coupled target/zoom")
        val replacement = async {
          state.animateCamera(
            CameraUpdate(center = Position(1.0, 1.0)),
            CameraAnimation.Ease { duration = 0.milliseconds },
          )
        }
        fixture.awaitUntil("the coupled command to be superseded") {
          coupled.isCompleted && replacement.isCompleted
        }
        coupled.await()
        replacement.await()
        assertFalse(bearing.isCompleted)
        val stoppedZoom = state.cameraPosition.zoom
        fixture.awaitUntil("unrelated bearing to finish") { bearing.isCompleted }
        bearing.await()
        assertEquals(stoppedZoom, state.cameraPosition.zoom, 0.001)
        assertEquals(90.0, state.cameraPosition.bearing, 0.001)
      }
    }
  }

  @Test
  fun an_immediate_partial_move_updates_only_its_fields_and_preserves_independent_animations() =
    runMapTest {
      fixture().use { fixture ->
        val state = fixture.state
        val zoom = async {
          state.animateCamera(
            CameraUpdate(zoom = 8.0),
            CameraAnimation.Ease { duration = 2.seconds },
          )
        }
        fixture.awaitUntil("zoom to start") { state.cameraPosition.zoom > 3.1 }

        val targetCenter = Position(10.0, 20.0)
        state.moveCamera(CameraUpdate(center = targetCenter))
        fixture.awaitUntil("center jump to apply") {
          abs(state.cameraPosition.center.longitude - targetCenter.longitude) < 0.001 &&
            abs(state.cameraPosition.center.latitude - targetCenter.latitude) < 0.001
        }
        assertFalse(zoom.isCompleted, "partial move on center must not stop zoom animation")
        assertTrue(state.isCameraMoving)
        assertTrue(state.cameraPosition.zoom < 8.0)

        fixture.awaitUntil("zoom animation to finish") { zoom.isCompleted }
        zoom.await()
        assertEquals(targetCenter.longitude, state.cameraPosition.center.longitude, 0.001)
        assertEquals(targetCenter.latitude, state.cameraPosition.center.latitude, 0.001)
        assertEquals(8.0, state.cameraPosition.zoom, 0.001)
        fixture.awaitUntil("all movement to end") { !state.isCameraMoving }
      }
    }

  @Test
  fun an_immediate_partial_move_supersedes_matching_fields_and_resolves_the_animation_cleanly() =
    runMapTest {
      fixture().use { fixture ->
        val state = fixture.state
        val zoom = async {
          state.animateCamera(
            CameraUpdate(zoom = 8.0),
            CameraAnimation.Ease { duration = 2.seconds },
          )
        }
        fixture.awaitUntil("zoom to start") { state.cameraPosition.zoom > 3.1 }

        state.moveCamera(CameraUpdate(zoom = 5.0))
        fixture.awaitUntil("superseded zoom animation to finish") { zoom.isCompleted }
        zoom.await()
        assertEquals(5.0, state.cameraPosition.zoom, 0.001)
        fixture.awaitUntil("all movement to end") { !state.isCameraMoving }

        // Multi-field animation: superseding only zoom lets bearing continue and finish.
        val multi = async {
          state.animateCamera(
            CameraUpdate(zoom = 9.0, bearing = 90.0),
            CameraAnimation.Ease { duration = 2.seconds },
          )
        }
        fixture.awaitUntil("multi-field animation to start") { state.cameraPosition.bearing > 1.0 }

        state.moveCamera(CameraUpdate(zoom = 6.0))
        fixture.awaitUntil("zoom jump to apply") { abs(state.cameraPosition.zoom - 6.0) < 0.001 }
        assertFalse(multi.isCompleted, "bearing track must keep running")
        assertTrue(state.isCameraMoving)
        assertTrue(state.cameraPosition.bearing < 90.0)

        fixture.awaitUntil("remaining bearing animation to finish") { multi.isCompleted }
        multi.await()
        assertEquals(6.0, state.cameraPosition.zoom, 0.001)
        assertEquals(90.0, state.cameraPosition.bearing, 0.001)
      }
    }

  @Test
  fun an_immediate_partial_move_stops_coupled_animations_without_stopping_unrelated_fields() =
    runMapTest {
      for (anchored in listOf(false, true)) {
        fixture().use { fixture ->
          val state = fixture.state
          val coupled = async {
            if (anchored)
              state.animateCameraAround(
                CameraAnchor.Geographic(Position(0.0, 0.0)),
                zoom = 8.0,
                animation = CameraAnimation.Ease { duration = 3.seconds },
              )
            else
              state.animateCamera(
                CameraUpdate(center = Position(10.0, 10.0), zoom = 8.0),
                CameraAnimation.Fly { duration = 3.seconds },
              )
          }
          fixture.awaitUntil("the coupled animation to start") {
            abs(state.cameraPosition.zoom - 3.0) > 0.1
          }
          val bearing = async {
            state.animateCamera(
              CameraUpdate(bearing = 90.0),
              CameraAnimation.Ease { duration = 1.seconds },
            )
          }
          fixture.awaitUntil("independent bearing to start") { state.cameraPosition.bearing > 1.0 }

          state.moveCamera(CameraUpdate(center = Position(1.0, 1.0)))
          if (anchored) fixture.session.setViewportInsets(PaddingValues(top = 24.dp))
          fixture.awaitUntil("the coupled command to be superseded") { coupled.isCompleted }
          coupled.await()
          assertFalse(bearing.isCompleted)
          val stoppedZoom = state.cameraPosition.zoom

          fixture.awaitUntil("unrelated bearing to finish") { bearing.isCompleted }
          bearing.await()
          assertEquals(1.0, state.cameraPosition.center.longitude, 0.001)
          assertEquals(1.0, state.cameraPosition.center.latitude, 0.001)
          assertEquals(stoppedZoom, state.cameraPosition.zoom, 0.001)
          assertEquals(90.0, state.cameraPosition.bearing, 0.001)
        }
      }
    }

  private suspend fun fixture(): BridgeMapFixture {
    if (systemAnimatorDurationScale() == 0f) skipMapTest("System animations are disabled")
    return BridgeMapFixture.create().also {
      it.session.setCameraConstraints(CameraConstraints.Fixed)
      it.loadStyle(BaseStyle.Empty)
      it.state.setCameraPosition(CameraPosition(zoom = 3.0))
      it.awaitUntil("the initial camera") { it.state.cameraPosition.zoom == 3.0 }
    }
  }
}
