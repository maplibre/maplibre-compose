package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.AxisElasticity
import org.maplibre.compose.camera.BearingLimit
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraElasticity
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.camera.GlobePanMode
import org.maplibre.compose.camera.PitchLimit
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest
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
          globePanMode = GlobePanMode.Trackball
          elasticity {
            zoom {
              maxOverscroll = 1.25
              resistance = 0.6
              response = 400.milliseconds
              dampingRatio = 0.9
            }
            pan = AxisElasticity.None
          }
        },
      )

      val applied = assertNotNull(fixture.session.readMap { it.bounds() })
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
      val fixed = assertNotNull(fixture.session.readMap { it.bounds() })
      assertEquals(60.0, assertIs<FfiPitchLimit.Fixed>(fixed.maxPitch).value, 1e-6)
      assertIs<FfiBearingLimit.Free>(fixed.bearing)
      assertEquals(FfiGlobePanMode.TURNTABLE, fixed.globePanMode)
      assertEquals(0.0, fixed.elasticity.zoom.maxOverscroll, 1e-6)
      assertEquals(0.0, fixed.elasticity.pitch.maxOverscroll, 1e-6)
      assertEquals(0.0, fixed.elasticity.bearing.maxOverscroll, 1e-6)
      assertEquals(0.0, fixed.elasticity.pan.maxOverscroll, 1e-6)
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
    assertFailsWith<IllegalArgumentException> { AxisElasticity { maxOverscroll = -0.1 } }
    assertFailsWith<IllegalArgumentException> {
      AxisElasticity {
        maxOverscroll = 1.0
        resistance = 0.0
      }
    }
    assertFailsWith<IllegalArgumentException> {
      AxisElasticity {
        maxOverscroll = 1.0
        response = Duration.ZERO
      }
    }
    assertFailsWith<IllegalArgumentException> {
      AxisElasticity {
        maxOverscroll = 1.0
        dampingRatio = 0.0
      }
    }
    assertEquals(CameraElasticity.None.zoom, AxisElasticity.None)
  }
}
