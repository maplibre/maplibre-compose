package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.interaction.internal.RecognizedMapInput
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.testing.InputFrameClock
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GesturePointer
import org.maplibre.nativeffi.GesturePointerDown
import org.maplibre.nativeffi.GesturePointerFlag
import org.maplibre.nativeffi.PointerKind
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.spatialk.geojson.Position

class GestureTest {
  @Test
  fun a_drag_pans_the_camera_and_reports_one_gesture_through_its_glide() = runMapTest {
    withGestureMap { fixture ->
      val starts = mutableListOf<String>()
      var gestureStartEvents = 0
      val collector =
        launch(Dispatchers.Unconfined) {
          fixture.state.events.collect { if (it is MapEvent.GestureStarted) gestureStartEvents++ }
        }
      try {
        fixture.state.gestureAuthority.updateGestureCallbacks(
          MapInteractions {
            onGestureStart { starts += "gesture" }
            onPanStart { starts += "pan" }
            onZoomStart { starts += "zoom" }
          }
            .gestureCallbacks,
        )
        val session = fixture.session
        val before = session.getCameraPosition().center
        val y = session.viewportSize.height.value / 2.0

        // A fast drag to the right, released while it still moves, so it glides on.
        val start = session.gestureTime()
        val down = GesturePointerDown(1u, PointerKind.TOUCH, ScreenPoint(20.0, y))
        assertNotNull(session.handleGesture(GestureInput.PointerDown(down), start))
        for (step in 1..5) {
          val moved = GesturePointer(1u, ScreenPoint(20.0 + step * 10.0, y))
          session.handleGesture(GestureInput.PointerMove(moved), start + step * 10.0)
        }
        val up = GesturePointer(1u, ScreenPoint(70.0, y))
        session.handleGesture(GestureInput.PointerUp(up), start + 50.0)

        fixture.awaitUntil("the glide to start") {
          fixture.state.cameraMotion.gestureInProgress &&
            fixture.state.cameraMotion.animationInProgress
        }
        assertEquals(listOf("gesture", "pan"), starts)
        assertEquals(1, gestureStartEvents)

        // Interrupting the glide with a second drag keeps gestureInProgress true across the new
        // press, and must still report a fresh gesture start.
        val secondStart = session.gestureTime()
        assertNotNull(
          session.handleGesture(
            GestureInput.PointerDown(
              GesturePointerDown(2u, PointerKind.TOUCH, ScreenPoint(20.0, y)),
            ),
            secondStart,
          ),
        )
        for (step in 1..5) {
          session.handleGesture(
            GestureInput.PointerMove(GesturePointer(2u, ScreenPoint(20.0 + step * 10.0, y))),
            secondStart + step * 10.0,
          )
        }
        session.handleGesture(
          GestureInput.PointerUp(GesturePointer(2u, ScreenPoint(70.0, y))),
          secondStart + 50.0,
        )

        fixture.awaitUntil("the second drag and its glide to end") {
          !fixture.state.cameraMotion.inProgress
        }
        assertEquals(listOf("gesture", "pan", "gesture", "pan"), starts)
        assertEquals(2, gestureStartEvents)
        // The content moved right, so the camera moved west, and farther than the drag alone.
        val after = session.getCameraPosition().center
        assertTrue(after.longitude < before.longitude, "the camera moved from $before to $after")
      } finally {
        collector.cancel()
      }
    }
  }

  @Test
  fun a_tap_does_not_report_a_gesture_start() = runMapTest {
    withGestureMap { fixture ->
      val starts = mutableListOf<String>()
      var gestureStartEvents = 0
      val collector =
        launch(Dispatchers.Unconfined) {
          fixture.state.events.collect { if (it is MapEvent.GestureStarted) gestureStartEvents++ }
        }
      try {
        fixture.state.gestureAuthority.updateGestureCallbacks(
          MapInteractions { onGestureStart { starts += "gesture" } }.gestureCallbacks,
        )
        val session = fixture.session
        val point =
          ScreenPoint(
            session.viewportSize.width.value / 2.0,
            session.viewportSize.height.value / 2.0,
          )
        val t = session.gestureTime()
        assertNotNull(
          session.handleGesture(
            GestureInput.PointerDown(GesturePointerDown(1u, PointerKind.TOUCH, point)),
            t,
          ),
        )
        fixture.awaitUntil("the press to register") { fixture.state.cameraMotion.gestureInProgress }
        session.handleGesture(GestureInput.PointerUp(GesturePointer(1u, point)), t + 20.0)
        fixture.awaitUntil("the tap to end") { !fixture.state.cameraMotion.inProgress }
        fixture.awaitFrames()
        assertEquals(emptyList(), starts)
        assertEquals(0, gestureStartEvents)
      } finally {
        collector.cancel()
      }
    }
  }

  @Test
  fun a_gesture_start_reaches_map_events_without_map_interactions() = runMapTest {
    withGestureMap { fixture ->
      var gestureStartEvents = 0
      val collector =
        launch(Dispatchers.Unconfined) {
          fixture.state.events.collect { if (it is MapEvent.GestureStarted) gestureStartEvents++ }
        }
      try {
        val session = fixture.session
        val y = session.viewportSize.height.value / 2.0
        val t = session.gestureTime()
        assertNotNull(
          session.handleGesture(
            GestureInput.PointerDown(
              GesturePointerDown(1u, PointerKind.TOUCH, ScreenPoint(20.0, y)),
            ),
            t,
          ),
        )
        for (step in 1..5) {
          session.handleGesture(
            GestureInput.PointerMove(GesturePointer(1u, ScreenPoint(20.0 + step * 10.0, y))),
            t + step * 10.0,
          )
        }
        session.handleGesture(
          GestureInput.PointerUp(GesturePointer(1u, ScreenPoint(70.0, y))),
          t + 50.0,
        )
        fixture.awaitUntil("the drag to report a gesture start") { gestureStartEvents == 1 }
        fixture.awaitUntil("the drag to end") { !fixture.state.cameraMotion.inProgress }
        assertEquals(1, gestureStartEvents)
      } finally {
        collector.cancel()
      }
    }
  }

  @Test
  fun a_pitched_pan_glides_on_in_its_release_direction_without_changing_the_pose() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      val start = CameraPosition(center = Position(0.0, 0.0), zoom = 12.0, pitch = 60.0)
      val x = session.viewportSize.width.value / 2.0
      val y = session.viewportSize.height.value / 2.0

      // Drags 64 dp up or down at 2 dp per ms and returns where the start's center ends up.
      suspend fun drag(direction: Double, glides: Boolean): Double {
        fixture.useGestureOptions(
          GestureOptions {
            pan {
              momentum {
                enabled = glides
                // A short glide: farther from the center, the tilt stretches its travel.
                friction { halfLife = 16.milliseconds }
              }
            }
          },
        )
        session.setCameraPosition(start)
        fixture.awaitUntil("the camera to reset") {
          val camera = session.getCameraPosition()
          abs(camera.center.latitude) < 1e-9 &&
            abs(camera.center.longitude) < 1e-9 &&
            abs(camera.pitch - start.pitch) < 1e-6
        }
        val t = session.gestureTime()
        val down = GesturePointerDown(1u, PointerKind.TOUCH, ScreenPoint(x, y))
        session.handleGesture(GestureInput.PointerDown(down), t)
        for (step in 1..4) {
          val moved = GesturePointer(1u, ScreenPoint(x, y + direction * 16.0 * step))
          session.handleGesture(GestureInput.PointerMove(moved), t + step * 8.0)
        }
        val up = GesturePointer(1u, ScreenPoint(x, y + direction * 64.0))
        session.handleGesture(GestureInput.PointerUp(up), t + 32.0)
        fixture.awaitUntil("the drag and its glide to end") {
          session.getCameraPosition().center != start.center &&
            !fixture.state.cameraMotion.inProgress
        }
        val camera = session.getCameraPosition()
        assertEquals(start.zoom, camera.zoom, 1e-6)
        assertEquals(start.bearing, camera.bearing, 1e-6)
        assertEquals(start.pitch, camera.pitch, 1e-6)
        return assertNotNull(session.screenLocationFromPosition(start.center)).y.value.toDouble()
      }

      for (direction in listOf(-1.0, 1.0)) {
        val without = drag(direction, glides = false)
        val with = drag(direction, glides = true)
        val extra = direction * (with - without)
        assertTrue(extra > 5.0, "the release added $extra dp in direction $direction")
      }
    }
  }

  @Test
  fun a_host_fling_glides_as_a_gesture() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      val before = session.getCameraPosition().center
      withHostInput(session) { input ->
        // Fast enough to glide, short of half the world at zoom 0.
        input.fling(DpOffset(400.dp, 0.dp))

        fixture.awaitUntil("the glide to end") {
          session.getCameraPosition().center.longitude < before.longitude &&
            !fixture.state.cameraMotion.inProgress
        }
        val after = session.getCameraPosition().center
        assertTrue(after.longitude < before.longitude, "the camera moved from $before to $after")
      }
    }
  }

  @Test
  fun a_host_zoom_without_an_anchor_holds_the_camera_center_inside_insets() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      // The camera center sits right of the surface's middle, in the visible area.
      session.setViewportInsets(PaddingValues(start = 200.dp))
      val center = Position(0.0, 0.0)
      fixture.state.moveCamera(CameraPosition(center = center, zoom = 4.0).toCameraUpdate())
      fixture.awaitUntil("the camera to settle") { session.getCameraPosition().zoom == 4.0 }
      withHostInput(session) { input ->
        input.scale(2.0, anchor = null)
        fixture.awaitUntil("the zoom to land") { session.getCameraPosition().zoom > 4.99 }
        val after = session.getCameraPosition().center
        assertEquals(center.longitude, after.longitude, 1e-6)
        assertEquals(center.latitude, after.latitude, 1e-6)
      }
    }
  }

  @Test
  fun quick_zoom_steps_add_up_into_one_ease() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      fixture.state.moveCamera(CameraUpdate(zoom = 4.0))
      fixture.awaitUntil("the camera to settle") { session.getCameraPosition().zoom == 4.0 }
      withHostInput(session) { input ->
        input.zoomStep(1.0)
        input.zoomStep(1.0)
        fixture.awaitUntil("both steps to land") {
          session.getCameraPosition().zoom > 5.0 && !fixture.state.cameraMotion.inProgress
        }
        assertEquals(6.0, session.getCameraPosition().zoom, 1e-6)
      }
    }
  }

  @Test
  fun host_gestures_follow_the_maps_camera_settings() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      withHostInput(session) { input ->
        val before = session.getCameraPosition().center
        fixture.state.gestureAuthority.updateGestureOptions(
          GestureOptions { pan { enabled = false } },
        )
        input.pan(DpOffset(100.dp, 0.dp))
        fixture.awaitFrames()
        assertEquals(before, session.getCameraPosition().center, "a locked pan moved the camera")

        fixture.state.gestureAuthority.updateGestureOptions(GestureOptions.Standard)
        input.pan(DpOffset(100.dp, 0.dp))
        fixture.awaitUntil("the pan to move the camera") {
          session.getCameraPosition().center != before
        }
      }
    }
  }

  @Test
  fun an_animation_takes_the_camera_from_a_held_pointer() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      var cancelled = 0
      session.onGestureCancelled = { cancelled++ }
      val token = session.acquireGesture()
      assertTrue(token.acceptsCommands, "the fixture's map took no gesture")

      val animation =
        async(start = CoroutineStart.UNDISPATCHED) {
          fixture.state.animateCamera(CameraUpdate(zoom = 3.0), CameraAnimation.Ease.Standard)
        }
      fixture.awaitUntil("the held pointer to be cancelled") { cancelled == 1 }
      animation.cancel()
    }
  }

  @Test
  fun a_jump_leaves_a_held_drag_moving_the_camera() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      fixture.state.moveCamera(
        CameraPosition(center = Position(0.0, 0.0), zoom = 4.0).toCameraUpdate(),
      )
      var cancelled = 0
      session.onGestureCancelled = { cancelled++ }
      val token = session.acquireGesture()
      assertTrue(token.acceptsCommands, "the fixture's map took no gesture")
      val y = session.viewportSize.height.value / 2.0
      val t = session.gestureTime()
      val down = GesturePointerDown(1u, PointerKind.TOUCH, ScreenPoint(20.0, y))
      session.handleGesture(GestureInput.PointerDown(down), t)
      session.handleGesture(
        GestureInput.PointerMove(GesturePointer(1u, ScreenPoint(60.0, y))),
        t + 50,
      )

      val jumped = Position(10.0, 0.0)
      fixture.state.moveCamera(CameraUpdate(center = jumped))
      assertTrue(token.acceptsCommands, "the jump revoked the held gesture")
      // The content follows the pointer right, so the camera moves west of where it jumped.
      session.handleGesture(
        GestureInput.PointerMove(GesturePointer(1u, ScreenPoint(100.0, y))),
        t + 100,
      )
      fixture.awaitUntil("the drag to move the camera on from the jump") {
        session.getCameraPosition().center.longitude < jumped.longitude - 0.1
      }
      assertEquals(0, cancelled, "the jump cancelled the held pointer")
      session.handleGesture(
        GestureInput.PointerUp(GesturePointer(1u, ScreenPoint(100.0, y))),
        t + 400,
      )
      token.complete()
    }
  }

  @Test
  fun only_options_that_turn_a_gesture_off_cancel_a_held_pointer() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session
      var cancelled = 0
      session.onGestureCancelled = { cancelled++ }
      val authority = fixture.state.gestureAuthority
      val token = session.acquireGesture()
      assertTrue(token.acceptsCommands, "the fixture's map took no gesture")

      authority.updateGestureOptions(
        GestureOptions { pinch { zoomAnchor = GestureAnchor.CameraCenter } },
      )
      authority.updateGestureOptions(GestureOptions.Standard)
      assertTrue(token.acceptsCommands, "an anchor change revoked the held gesture")

      authority.updateGestureOptions(GestureOptions { pan { enabled = false } })
      assertTrue(!token.acceptsCommands, "turning panning off kept the held gesture")
      fixture.awaitUntil("the held pointer to be cancelled") { cancelled == 1 }
    }
  }

  @Test
  fun pinch_pitch_rate_takes_effect_in_the_recognizer() = runMapTest {
    withGestureMap { fixture ->
      val session = fixture.session

      // Invert two-finger pitch (positive rate tilts up when dragging down).
      fixture.useGestureOptions(
        GestureOptions {
          pitch { momentum { enabled = false } }
          pinch {
            pitchDegreesPerDp = 0.5
            pitchStartSlop = 8.dp
          }
        },
      )

      val cx = session.viewportSize.width.value / 2.0
      val cy = session.viewportSize.height.value / 2.0
      val t1 = session.gestureTime()
      session.handleGesture(
        GestureInput.PointerDown(
          GesturePointerDown(
            20u,
            PointerKind.TOUCH,
            ScreenPoint(cx - 40.0, cy),
            flags = GesturePointerFlag.ALLOW_PINCH,
          ),
        ),
        t1,
      )
      session.handleGesture(
        GestureInput.PointerDown(
          GesturePointerDown(
            21u,
            PointerKind.TOUCH,
            ScreenPoint(cx + 40.0, cy),
            flags = GesturePointerFlag.ALLOW_PINCH,
          ),
        ),
        t1 + 5.0,
      )
      for (step in 1..4) {
        val dy = step * 10.0
        session.handleGesture(
          GestureInput.PointerMove(GesturePointer(20u, ScreenPoint(cx - 40.0, cy + dy))),
          t1 + 10.0 * step,
        )
        session.handleGesture(
          GestureInput.PointerMove(GesturePointer(21u, ScreenPoint(cx + 40.0, cy + dy))),
          t1 + 10.0 * step,
        )
      }
      session.handleGesture(
        GestureInput.PointerUp(GesturePointer(20u, ScreenPoint(cx - 40.0, cy + 40.0))),
        t1 + 50.0,
      )
      session.handleGesture(
        GestureInput.PointerUp(GesturePointer(21u, ScreenPoint(cx + 40.0, cy + 40.0))),
        t1 + 50.0,
      )
      fixture.awaitUntil("two-finger downward drag to tilt up") {
        session.getCameraPosition().pitch > 5.0
      }
    }
  }
}

/**
 * Runs [block] on a new map with an empty style and fixed camera constraints, once it takes
 * gestures.
 */
private suspend fun withGestureMap(block: suspend (BridgeMapFixture) -> Unit) =
  BridgeMapFixture.create().use { fixture ->
    fixture.loadStyle(BaseStyle.Empty)
    fixture.awaitRendered()
    fixture.bindState(fixture.state)
    fixture.session.setCameraConstraints(CameraConstraints.Fixed)
    fixture.session.reconcileStyleRevision(StyleSnapshot.Empty)
    fixture.awaitUntil("the map to take gestures") { fixture.session.isGestureReady }
    block(fixture)
  }

/**
 * Runs [block] with host input on [session]. Its click queue and glide ticks run until [block]
 * returns, as a presentation's do.
 */
private suspend fun CoroutineScope.withHostInput(
  session: MapSession,
  block: suspend (RecognizedMapInput) -> Unit,
) {
  val job = Job(coroutineContext[Job])
  try {
    block(
      RecognizedMapInput(session, { null }, { MapInteractions.None }, this + job + InputFrameClock),
    )
  } finally {
    job.cancel()
  }
}

/** Gives the map [options], as a presentation does; they reach the engine with the next input. */
private fun BridgeMapFixture.useGestureOptions(options: GestureOptions) {
  state.gestureAuthority.updateGestureOptions(options)
}
