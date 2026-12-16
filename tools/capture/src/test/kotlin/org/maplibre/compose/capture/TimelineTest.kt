package org.maplibre.compose.capture

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position

class TimelineTest {
  private val size = DpSize(1280.dp, 720.dp)

  private fun camera(
    zoom: Double,
    longitude: Double,
    latitude: Double = 0.0,
    bearing: Double = 0.0,
  ) = CameraPosition(center = Position(longitude, latitude), zoom = zoom, bearing = bearing)

  @Test
  fun fly_ends_on_its_keyframes_and_zooms_out_between_distant_ones() {
    val track = cameraTrack {
      at(0.0, camera(zoom = 12.0, longitude = -74.0, latitude = 40.7))
      at(4.0, camera(zoom = 12.0, longitude = 2.3, latitude = 48.9), Easing.Fly)
    }
    val end = track(4.0, size)
    assertEquals(2.3, end.center.longitude, 1e-6)
    assertEquals(48.9, end.center.latitude, 1e-6)
    assertEquals(12.0, end.zoom, 1e-6)
    assertTrue(track(2.0, size).zoom < 6.0, "A transatlantic fly zooms out midway")
  }

  @Test
  fun moves_take_the_short_way_across_the_antimeridian_and_north() {
    val track = cameraTrack {
      at(0.0, camera(zoom = 3.0, longitude = 170.0, bearing = 350.0))
      at(2.0, camera(zoom = 3.0, longitude = -170.0, bearing = 10.0), Easing.Linear)
    }
    val middle = track(1.0, size)
    assertEquals(180.0, abs(middle.center.longitude), 1e-6)
    assertEquals(0.0, middle.bearing, 1e-6)
  }

  @Test
  fun smooth_keyframes_pass_through_without_stopping() {
    val track = numberTrack {
      at(0.0, 0.0)
      at(1.0, 1.0, Easing.Smooth)
      at(2.0, 2.0, Easing.Smooth)
    }
    assertEquals(1.0, track(1.0), 1e-9)
    val speed = (track(1.01) - track(0.99)) / 0.02
    assertEquals(1.0, speed, 0.01)
  }

  @Test
  fun rejects_duplicate_keyframe_timestamps() {
    assertFailsWith<IllegalArgumentException> {
      numberTrack {
        at(1.0, 0.0)
        at(1.0, 5.0)
      }
    }
  }

  @Test
  fun rejects_fly_easing_on_numeric_tracks() {
    assertFailsWith<IllegalArgumentException> {
      numberTrack {
        at(0.0, 0.0)
        at(1.0, 1.0, Easing.Fly)
      }
    }
  }

  @Test
  fun parses_camera_hashes_and_sizes() {
    val full = parseCamera("#12.5/45.99/7.70/215/76")
    assertEquals(12.5, full.zoom, 1e-9)
    assertEquals(45.99, full.center.latitude, 1e-9)
    assertEquals(7.70, full.center.longitude, 1e-9)
    assertEquals(215.0, full.bearing, 1e-9)
    assertEquals(76.0, full.pitch, 1e-9)

    val minimal = parseCamera("3/10/-20")
    assertEquals(0.0, minimal.bearing, 1e-9)
    assertEquals(0.0, minimal.pitch, 1e-9)

    assertEquals(DpSize(960.dp, 540.dp), parseSize("960x540"))
    assertFailsWith<IllegalArgumentException> { parseCamera("12/NaN/7") }
    assertFailsWith<IllegalArgumentException> { parseSize("0x540") }
  }

  @Test
  fun preserves_polar_latitude_on_stationary_and_keyframe_cameras() {
    val polar = parseCamera("3/89/0")
    assertEquals(89.0, polar.asTrack()(0.0, size).center.latitude, 1e-9)

    val track = cameraTrack {
      at(0.0, polar)
      at(2.0, parseCamera("3/-89/0"), Easing.Linear)
    }
    assertEquals(89.0, track(0.0, size).center.latitude, 1e-9)
    assertEquals(-89.0, track(2.0, size).center.latitude, 1e-9)
  }

  @Test
  fun interpolates_camera_focus_between_keyframes() {
    val track = cameraTrack {
      at(0.0, camera(zoom = 5.0, longitude = 0.0).copy(focus = TransformOrigin(0.25f, 0.75f)))
      at(
        2.0,
        camera(zoom = 5.0, longitude = 10.0).copy(focus = TransformOrigin(0.75f, 0.25f)),
        Easing.Linear,
      )
    }
    val quarter = track(0.5, size)
    assertEquals(0.375f, quarter.focus.pivotFractionX, 1e-6f)
    assertEquals(0.625f, quarter.focus.pivotFractionY, 1e-6f)
  }
}
