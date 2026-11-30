package org.maplibre.compose.camera

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeout
import org.maplibre.compose.camera.internal.inputPanBy
import org.maplibre.compose.camera.internal.inputPanByAwaitingTransition
import org.maplibre.compose.camera.internal.inputRotateAndPitchBy
import org.maplibre.compose.camera.internal.inputRotateAndPitchByAwaitingTransition
import org.maplibre.compose.camera.internal.inputScaleByAwaitingTransition
import org.maplibre.compose.interaction.CameraBuilder
import org.maplibre.compose.interaction.internal.CameraConfiguration
import org.maplibre.compose.interaction.internal.GestureInputSession
import org.maplibre.compose.interaction.internal.Glide
import org.maplibre.compose.interaction.internal.GlideDecay
import org.maplibre.compose.interaction.internal.MomentumDefaults
import org.maplibre.compose.interaction.internal.ReleaseVelocity
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.InputFrameClock
import org.maplibre.compose.testing.MapFixture
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.gestures
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

class CameraInputIntegrationTest {
  @Test
  fun stopping_revokes_active_gestures_and_their_momentum(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        for (momentum in listOf(false, true)) {
          fixture.state.setCameraPosition(CameraPosition(zoom = 5.0))
          fixture.settle()
          val input = GestureInputSession(this, fixture.gestures)
          fixture.gestures.inputPanBy(20.0, 0.0, gestureToken = input.token)
          fixture.settle()
          if (momentum) {
            input.scope.launch(start = CoroutineStart.UNDISPATCHED) {
              fixture.gestures.inputPanByAwaitingTransition(500.0, 0.0, 30.seconds, input.token)
            }
            input.end()
            fixture.pump(frames = 3)
          }
          fixture.state.stopCameraMovement()
          fixture.pumpUntil("the gesture to stop") { !fixture.state.isCameraMoving }
          assertFalse(input.token.acceptsCommands)
          val stopped = fixture.state.cameraPosition
          fixture.gestures.inputPanBy(100.0, 0.0, gestureToken = input.token)
          input.end()
          fixture.pump(frames = 10)
          assertEquals(stopped, fixture.state.cameraPosition)
          assertEquals(stopped, fixture.session.getCameraPosition())
        }
      }
    }
  }

  @Test
  fun a_gesture_released_after_holding_still_leaves_the_camera_at_rest(): MapTestResult =
    runMapTest {
      coroutineScope {
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitMapReady()
          fixture.state.setCameraPosition(CameraPosition(zoom = 5.0))
          fixture.settle()
          val input = GestureInputSession(this, fixture.gestures)
          fixture.gestures.inputPanBy(20.0, 0.0, gestureToken = input.token)
          fixture.settle()
          assertTrue(fixture.state.isCameraMoving)
          input.end()
          input.scope.coroutineContext[Job]!!.join()
          fixture.pumpUntil("the released gesture to rest") { !fixture.state.isCameraMoving }
          assertEquals(CameraMoveReason.Gesture, fixture.state.cameraMoveReason)
        }
      }
    }

  @Test
  fun haptic_feedback_tracks_applied_rotation_and_its_settlement(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.state.gestureAuthority.updateConfiguration(
          CameraBuilder(CameraConfiguration())
            .apply {
              rotate {
                snapping()
                haptics { notch(spacing = 360.0) }
              }
            }
            .build(),
        )
        fixture.state.setCameraPosition(CameraPosition(zoom = 5.0, bearing = 355.0))
        fixture.settle()
        val ticks = mutableListOf<HapticFeedbackType>()
        val input =
          GestureInputSession(this + InputFrameClock, fixture.gestures, onHaptic = { ticks += it })
        fixture.gestures.inputRotateAndPitchBy(10.0, 0.0, gestureToken = input.token)
        fixture.pumpUntil("a haptic crossing after applied rotation") { ticks.isNotEmpty() }
        assertEquals(listOf(HapticFeedbackType.SegmentTick), ticks)
        // Haptics drop a tick within 50 ms of the last one. With animations off, as under Android
        // instrumentation, the settle is instant, so wait out that window before releasing.
        val firstTick = TimeSource.Monotonic.markNow()
        fixture.pumpUntil("the haptic repeat window to pass") {
          firstTick.elapsedNow() > 100.milliseconds
        }
        fixture.gestures.inputRotateAndPitchBy(
          -10.0,
          0.0,
          gestureToken = input.token,
          feedback = false,
        )
        input.end()
        fixture.awaitWhileRendering("settlement onto the notch") {
          input.scope.coroutineContext[Job]!!.join()
        }
        // The silent rotation left the notch, so settling back onto it ticks again.
        assertEquals(listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.SegmentTick), ticks)
        assertEquals(0.0, fixture.state.cameraPosition.bearing, 1e-6)
      }
    }
  }

  @Test
  fun rotation_settles_after_queued_movement_and_momentum_preserving_other_components():
    MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.session.setViewportInsets(PaddingValues(start = 65.dp, top = 25.dp, end = 10.dp))
        fixture.state.gestureAuthority.updateConfiguration(
          CameraBuilder(CameraConfiguration())
            .apply {
              rotate {
                snapping {
                  spacing = 90.0
                  offset = 32.0
                }
              }
            }
            .build(),
        )
        for (momentum in listOf(false, true)) {
          val before =
            CameraPosition(center = Position(3.0, 45.0), zoom = 5.0, bearing = 20.0, pitch = 30.0)
          fixture.state.setCameraPosition(before)
          fixture.settle()
          fixture.awaitWhileRendering("rotation settlement") {
            val input = GestureInputSession(this + InputFrameClock, fixture.gestures)
            fixture.gestures.inputRotateAndPitchBy(8.0, 0.0, gestureToken = input.token)
            if (momentum)
              input.scope.launch {
                fixture.gestures.inputRotateAndPitchByAwaitingTransition(
                  3.0,
                  0.0,
                  0.1.seconds,
                  input.token,
                )
              }
            input.end()
            input.scope.coroutineContext[Job]!!.join()
          }
          val after = fixture.state.cameraPosition
          assertEquals(32.0, after.bearing, 1e-6)
          assertEquals(before.center.longitude, after.center.longitude, 1e-6)
          assertEquals(before.center.latitude, after.center.latitude, 1e-6)
          assertEquals(before.zoom, after.zoom, 1e-6)
          assertEquals(before.pitch, after.pitch, 1e-6)
          assertFalse(fixture.state.isCameraMoving)
        }
      }
    }
  }

  @Test
  fun an_animated_gesture_zoom_settles_onto_its_snap(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.state.gestureAuthority.updateConfiguration(
          CameraBuilder(CameraConfiguration()).apply { zoom { snapping() } }.build(),
        )
        fixture.state.setCameraPosition(CameraPosition(zoom = 4.2))
        fixture.settle()
        // A double tap zooms with one animated command, then releases without momentum.
        fixture.awaitWhileRendering("the zoom to settle") {
          val input = GestureInputSession(this + InputFrameClock, fixture.gestures)
          fixture.gestures.inputScaleByAwaitingTransition(2.0, null, 0.1.seconds, input.token)
          input.end()
          input.scope.coroutineContext[Job]!!.join()
        }
        assertEquals(5.0, fixture.state.cameraPosition.zoom, 1e-6)
      }
    }
  }

  @Test
  fun a_released_fling_glides_as_part_of_the_gesture(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.startFrictionPans()
        val before = fixture.screenX()
        val input = GestureInputSession(this + InputFrameClock, fixture.gestures)
        fixture.gestures.inputPanBy(10.0, 0.0, gestureToken = input.token)
        input.end(ReleaseVelocity(pan = Offset(1000f, 0f)))
        fixture.pumpUntil("the glide to carry the content past the drag") {
          fixture.screenX() - before > 20.0
        }
        assertTrue(fixture.state.isCameraMoving, "the gesture ended before its glide")
        assertEquals(CameraMoveReason.Gesture, fixture.state.cameraMoveReason)
        fixture.awaitWhileRendering("the glide to end the gesture") {
          input.scope.coroutineContext[Job]!!.join()
        }
        fixture.pumpUntil("the camera to rest") { !fixture.state.isCameraMoving }
        assertEquals(CameraMoveReason.Gesture, fixture.state.cameraMoveReason)
        assertFalse(input.token.acceptsFeedback)
        val glide = checkNotNull(Glide.plan(1000.0, Pan))
        assertEquals(10.0 + glide.distance, fixture.screenX() - before, 1.0)
      }
    }
  }

  @Test
  fun new_input_stops_a_glide_and_a_flick_carries_it_on(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.startFrictionPans()
        val before = fixture.screenX()
        val gliding = GestureInputSession(this + InputFrameClock, fixture.gestures)
        fixture.gestures.inputPanBy(10.0, 0.0, gestureToken = gliding.token)
        gliding.end(ReleaseVelocity(pan = Offset(2000f, 0f)))
        fixture.pumpUntil("the glide to start") { fixture.screenX() - before > 50.0 }

        val newer = GestureInputSession(this + InputFrameClock, fixture.gestures)
        fixture.awaitWhileRendering("the stopped glide to end its input") {
          gliding.scope.coroutineContext[Job]!!.join()
        }
        fixture.pump(frames = 3)
        val stopped = fixture.screenX()
        fixture.pump(frames = 10)
        assertEquals(stopped, fixture.screenX(), 1e-3, "the glide outlived newer input")
        assertTrue(stopped - before < 10.0 + checkNotNull(Glide.plan(2000.0, Pan)).distance)

        val momentum = newer.token.momentum(ReleaseVelocity(pan = Offset(500f, 0f)))
        val pan = checkNotNull(momentum?.pan)
        assertTrue(pan.velocityX > 500.0, "the flick lost the stopped glide's speed")
        newer.cancel()
      }
    }
  }

  private suspend fun MapFixture.startFrictionPans() {
    loadStyle(BaseStyle.Empty)
    awaitMapReady()
    state.gestureAuthority.updateConfiguration(
      CameraBuilder(CameraConfiguration()).apply { pan { momentum { friction() } } }.build(),
    )
    state.setCameraPosition(CameraPosition(center = Position(0.0, 0.0), zoom = 5.0))
    settle()
  }

  /** Where the content that started at the center sits on the screen, in dp. */
  private fun MapFixture.screenX(): Double =
    checkNotNull(session.screenLocationFromPosition(Position(0.0, 0.0))).x.value.toDouble()

  @Test
  fun snapping_does_not_follow_pan_or_override_programmatic_takeover(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.state.gestureAuthority.updateConfiguration(
          CameraBuilder(CameraConfiguration())
            .apply {
              rotate { snapping { duration = 30.seconds } }
            }
            .build(),
        )
        fixture.state.setCameraPosition(CameraPosition(zoom = 5.0, bearing = 3.0))
        fixture.settle()
        fixture.awaitWhileRendering("pan without rotation") {
          val input = GestureInputSession(this, fixture.gestures)
          fixture.gestures.inputPanBy(10.0, 0.0, input.token)
          input.end()
          input.scope.coroutineContext[Job]!!.join()
        }
        assertEquals(3.0, fixture.state.cameraPosition.bearing, 1e-6)
        val input = GestureInputSession(this + InputFrameClock, fixture.gestures)
        fixture.gestures.inputRotateAndPitchBy(1.0, 0.0, gestureToken = input.token)
        input.end()
        fixture.pumpUntil("settling to start") { fixture.state.isCameraMoving }
        fixture.state.setCameraPosition(CameraPosition(zoom = 5.0, bearing = 42.0))
        fixture.awaitWhileRendering("takeover to cancel settlement") {
          input.scope.coroutineContext[Job]!!.join()
        }
        fixture.settle()
        assertEquals(42.0, fixture.state.cameraPosition.bearing, 1e-6)
      }
    }
  }

  @Test
  fun recognized_input_stops_programmatic_motion_before_its_first_delta(): MapTestResult =
    runMapTest {
      coroutineScope {
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitMapReady()
          // Exercise backend interruption even when Android system animations are disabled.
          val animation =
            launch(start = CoroutineStart.UNDISPATCHED) {
              fixture.session.animateCamera(
                CameraPosition(zoom = 8.0).toCameraUpdate(),
                CameraAnimation.Fly { duration = 30.seconds },
              )
            }
          fixture.pumpUntil("the programmatic animation to start") { fixture.state.isCameraMoving }
          val input = GestureInputSession(this, fixture.gestures)
          try {
            fixture.awaitWhileRendering("recognition to stop the animation") { animation.join() }
            assertTrue(input.token.acceptsCommands)
            assertTrue(fixture.state.cameraPosition.zoom < 8.0)
          } finally {
            input.end()
          }
        }
      }
    }

  @Test
  fun the_sessions_job_completes_after_its_camera_events_are_delivered(): MapTestResult =
    runMapTest {
      coroutineScope {
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitMapReady()
          fixture.state.setCameraPosition(CameraPosition(zoom = 3.0))
          fixture.settle()
          val input = GestureInputSession(this, fixture.gestures)
          fixture.gestures.scaleBy(2.0, null, gestureToken = input.token)
          var completedCamera: CameraPosition? = null
          var movingAtCompletion: Boolean? = null
          val job = input.scope.coroutineContext[Job]!!
          job.invokeOnCompletion {
            completedCamera = fixture.state.cameraPosition
            movingAtCompletion = fixture.state.isCameraMoving
          }
          input.end()
          fixture.awaitWhileRendering("built-in input completion") {
            job.join()
          }
          assertEquals(4.0, checkNotNull(completedCamera).zoom, 1e-6)
          assertEquals(false, movingAtCompletion)
          assertEquals(completedCamera, fixture.state.cameraPosition)
          assertFalse(fixture.state.isCameraMoving)
        }
      }
    }

  @Test
  fun programmatic_takeover_cancels_the_built_in_ease_and_delivers_its_cancellation():
    MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        val cancelled = CompletableDeferred<Unit>()
        val input = GestureInputSession(this, fixture.gestures) { cancelled.complete(Unit) }
        val ease =
          input.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.gestures.scaleByAwaitingTransition(4.0, null, 30.seconds, input.token)
          }
        fixture.pumpUntil("the built-in ease to start") { fixture.state.isCameraMoving }
        assertFalse(ease.isCompleted)
        fixture.state.setCameraPosition(CameraPosition(zoom = 5.0))
        fixture.awaitWhileRendering("built-in takeover cancellation") { cancelled.await() }
        assertTrue(ease.isCancelled)
        fixture.settle()
        assertEquals(5.0, fixture.state.cameraPosition.zoom, 1e-6)
        assertEquals(CameraMoveReason.Programmatic, fixture.state.cameraMoveReason)
      }
    }
  }

  @Test
  fun detaching_delivers_built_in_cancellation_without_further_frames(): MapTestResult =
    runMapTest {
      coroutineScope {
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitMapReady()
          val cancelled = CompletableDeferred<Unit>()
          val input = GestureInputSession(this, fixture.gestures) { cancelled.complete(Unit) }
          fixture.gestures.inputPanBy(10.0, 0.0, gestureToken = input.token)
          fixture.closeSession()
          withTimeout(5.seconds) { cancelled.await() }
          assertFalse(input.token.acceptsCommands)
        }
      }
    }

  @Test
  fun centered_rotation_preserves_the_padded_camera_target(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitMapReady()
      fixture.session.setViewportInsets(PaddingValues(start = 65.dp, top = 25.dp, end = 10.dp))
      fixture.state.setCameraPosition(
        CameraPosition(center = Position(3.0, 45.0), zoom = 5.0, bearing = 20.0, pitch = 30.0),
      )
      fixture.settle()
      val before = fixture.state.cameraPosition
      fixture.awaitWhileRendering("centered rotation") {
        val input = GestureInputSession(this, fixture.gestures)
        fixture.gestures.inputRotateAndPitchByAwaitingTransition(
          20.0,
          5.0,
          Duration.ZERO,
          input.token,
        )
        input.end()
        input.scope.coroutineContext[Job]!!.join()
      }
      val after = fixture.state.cameraPosition
      assertEquals(before.center.longitude, after.center.longitude, 1e-6)
      assertEquals(before.center.latitude, after.center.latitude, 1e-6)
      assertTrue(after.bearing > before.bearing)
      assertTrue(after.pitch > before.pitch)
    }
  }

  @Test
  fun pan_lock_preserves_padded_target_even_when_input_requests_an_anchor(): MapTestResult =
    runMapTest {
      coroutineScope {
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitMapReady()
          fixture.session.setViewportInsets(PaddingValues(start = 65.dp, top = 25.dp, end = 10.dp))
          fixture.state.setCameraPosition(
            CameraPosition(center = Position(3.0, 45.0), zoom = 5.0, bearing = 20.0, pitch = 30.0),
          )
          fixture.settle()
          val before = fixture.state.cameraPosition
          fixture.state.gestureAuthority.updateConfiguration(
            CameraBuilder(CameraConfiguration())
              .apply {
                pan { enabled = false }
              }
              .build(),
          )
          fixture.awaitWhileRendering("centered scope zoom") {
            val input = GestureInputSession(this, fixture.gestures)
            fixture.gestures.inputPanBy(20.0, 10.0, input.token)
            fixture.gestures.inputScaleByAwaitingTransition(
              2.0,
              DpOffset(5.dp, 5.dp),
              Duration.ZERO,
              input.token,
            )
            fixture.gestures.inputRotateAndPitchByAwaitingTransition(
              15.0,
              0.0,
              Duration.ZERO,
              input.token,
              DpOffset(5.dp, 5.dp),
            )
            input.end()
            input.scope.coroutineContext[Job]!!.join()
          }
          val after = fixture.state.cameraPosition
          assertEquals(before.center.longitude, after.center.longitude, 1e-6)
          assertEquals(before.center.latitude, after.center.latitude, 1e-6)
          assertEquals(before.zoom + 1.0, after.zoom, 1e-6)
          assertEquals(before.bearing + 15.0, after.bearing, 1e-6)
          assertEquals(before.pitch, after.pitch, 1e-6)
        }
      }
    }

  @Test
  fun zero_duration_awaiting_commands_finish_and_close_the_session(): MapTestResult = runMapTest {
    coroutineScope {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.state.setCameraPosition(CameraPosition(zoom = 4.0))
        fixture.settle()
        fixture.awaitWhileRendering("zero duration gesture commands") {
          val input = GestureInputSession(this, fixture.gestures)
          fixture.gestures.inputScaleByAwaitingTransition(2.0, null, Duration.ZERO, input.token)
          fixture.gestures.inputRotateAndPitchByAwaitingTransition(
            10.0,
            5.0,
            Duration.ZERO,
            input.token,
          )
          fixture.gestures.inputPanByAwaitingTransition(10.0, 0.0, Duration.ZERO, input.token)
          input.end()
          input.scope.coroutineContext[Job]!!.join()
        }
        assertTrue(
          abs(fixture.state.cameraPosition.center.longitude) > 1e-6,
          "pan did not move the target",
        )
        assertEquals(5.0, fixture.state.cameraPosition.zoom, 1e-6)
        assertEquals(10.0, fixture.state.cameraPosition.bearing, 1e-6)
        assertEquals(5.0, fixture.state.cameraPosition.pitch, 1e-6)
        assertFalse(fixture.state.isCameraMoving)
      }
    }
  }

  private companion object {
    val Pan = GlideDecay.Friction(MomentumDefaults.PanFriction)
  }
}
