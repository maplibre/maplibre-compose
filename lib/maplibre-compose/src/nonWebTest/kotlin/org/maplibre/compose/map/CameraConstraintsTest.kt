package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.BearingLimit
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.camera.PitchLimit
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.GlobePanMode
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.BearingLimit as FfiBearingLimit
import org.maplibre.nativeffi.GlobePanMode as FfiGlobePanMode
import org.maplibre.nativeffi.PitchLimit as FfiPitchLimit

class CameraConstraintsTest {

  @Test
  fun pitch_bearing_globe_pan_and_elasticity_limits_reach_the_map() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)

      fixture.session.setCameraConstraints(
        CameraConstraints {
          maxPitch = PitchLimit.Curve {
            lowZoom = 4.0
            highZoom = 14.0
            lowPitch = 5.0
            highPitch = 75.0
            easing = CubicBezier.Linear
          }
          bearingLimit = BearingLimit.LockedBelow(minZoom = 6.0, bearing = 15.0)
        },
      )
      fixture.applyGestureOptions(
        GestureOptions {
          pan {
            globeMode = GlobePanMode.Trackball
            elasticity { enabled = false }
          }
          zoom {
            elasticity {
              maxOverscroll = 1.25
              resistance = 0.6
              response = 400.milliseconds
              dampingRatio = 0.9
            }
          }
        },
      )

      val applied = assertNotNull(fixture.session.readMap { it.cameraSettings() })
      val pitchCurve = assertIs<FfiPitchLimit.Curve>(applied.maxPitch)
      assertEquals(4.0, pitchCurve.value.lowZoom, 1e-6)
      assertEquals(14.0, pitchCurve.value.highZoom, 1e-6)
      assertEquals(5.0, pitchCurve.value.lowPitch, 1e-6)
      assertEquals(75.0, pitchCurve.value.highPitch, 1e-6)

      val bearingLocked = assertIs<FfiBearingLimit.LockedBelow>(applied.bearing)
      assertEquals(6.0, bearingLocked.value.minZoom, 1e-6)
      assertEquals(15.0, bearingLocked.value.bearing, 1e-6)

      assertEquals(FfiGlobePanMode.TRACKBALL, applied.globePanMode)

      assertEquals(1.25, applied.elasticity.zoom.maxOverscroll, 1e-6)
      assertEquals(0.6, applied.elasticity.zoom.resistance, 1e-6)
      assertEquals(400uL, applied.elasticity.zoom.responseMs)
      assertEquals(0.9, applied.elasticity.zoom.dampingRatio, 1e-6)
      assertEquals(0.0, applied.elasticity.pan.maxOverscroll, 1e-6)

      fixture.session.setCameraConstraints(CameraConstraints.Fixed)
      fixture.applyGestureOptions(GestureOptions.Standard)
      val fixed = assertNotNull(fixture.session.readMap { it.cameraSettings() })
      assertEquals(60.0, assertIs<FfiPitchLimit.Fixed>(fixed.maxPitch).value, 1e-6)
      assertIs<FfiBearingLimit.Free>(fixed.bearing)
      assertEquals(FfiGlobePanMode.TURNTABLE, fixed.globePanMode)
      assertEquals(0.75, fixed.elasticity.zoom.maxOverscroll, 1e-6)
      assertEquals(12.0, fixed.elasticity.pitch.maxOverscroll, 1e-6)
      assertEquals(15.0, fixed.elasticity.bearing.maxOverscroll, 1e-6)
      assertEquals(120.0, fixed.elasticity.pan.maxOverscroll, 1e-6)
    }
  }

  @Test
  fun initial_attachment_at_low_zoom_preserves_pitch_and_bearing_under_fixed_constraints() =
    runMapTest {
      BridgeMapFixture.create(present = false).use { fixture ->
        val initialCamera = CameraPosition(zoom = 3.0, pitch = 30.0, bearing = 45.0)
        val token = fixture.state.reservePresentation()
        fixture.state.moveCamera(initialCamera.toCameraUpdate())
        fixture.session.setCameraConstraints(CameraConstraints.Fixed)
        fixture.session.setCameraPosition(initialCamera)
        fixture.session.beginPresentationAttachment()
        fixture.state.publishPresentation(token, fixture.session)
        fixture.loadStyle(BaseStyle.Empty)

        val actual = assertNotNull(fixture.session.readMap { it.camera() })
        assertEquals(3.0, actual.zoom, 1e-3)
        assertEquals(30.0, actual.pitch, 1e-3)
        assertEquals(45.0, actual.bearing, 1e-3)
      }
    }

  @Test
  fun invalid_limit_and_elasticity_parameters_are_rejected() {
    assertFailsWith<IllegalArgumentException> { PitchLimit.Fixed(-1.0) }
    assertFailsWith<IllegalArgumentException> { PitchLimit.Fixed(181.0) }
    assertFailsWith<IllegalArgumentException> { PitchLimit.Fixed(Double.NaN) }
    assertFailsWith<IllegalArgumentException> {
      PitchLimit.Curve {
        lowZoom = 10.0
        highZoom = 10.0
      }
    }
    assertFailsWith<IllegalArgumentException> {
      PitchLimit.Curve {
        lowPitch = 50.0
        highPitch = 40.0
      }
    }
    assertFailsWith<IllegalArgumentException> { BearingLimit.Locked(Double.NaN) }
    assertFailsWith<IllegalArgumentException> {
      BearingLimit.LockedBelow(minZoom = Double.POSITIVE_INFINITY)
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions { zoom { elasticity { maxOverscroll = -0.1 } } }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions {
        zoom {
          elasticity {
            maxOverscroll = 1.0
            resistance = 0.0
          }
        }
      }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions {
        zoom {
          elasticity {
            maxOverscroll = 1.0
            response = Duration.ZERO
          }
        }
      }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions {
        zoom {
          elasticity {
            maxOverscroll = 1.0
            response = 500.microseconds
          }
        }
      }
    }
    assertFailsWith<IllegalArgumentException> {
      GestureOptions {
        zoom {
          elasticity {
            maxOverscroll = 1.0
            dampingRatio = 0.0
          }
        }
      }
    }
  }
}

/**
 * Gives the map [options] as a presentation does. They reach the engine before the input they
 * shape, so a tick sends them.
 */
private fun BridgeMapFixture.applyGestureOptions(options: GestureOptions) {
  state.gestureAuthority.updateGestureOptions(options)
  session.handleGesture(GestureInput.Tick, session.gestureTime())
}
