package org.maplibre.compose.capture

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
    val track =
      cameraTrack(
        listOf(
          Keyframe(0.0, camera(zoom = 12.0, longitude = -74.0, latitude = 40.7)),
          Keyframe(4.0, camera(zoom = 12.0, longitude = 2.3, latitude = 48.9), Easing.Fly),
        ),
      )
    val end = track.camera(4.0, size)
    assertEquals(2.3, end.center.longitude, 1e-6)
    assertEquals(48.9, end.center.latitude, 1e-6)
    assertEquals(12.0, end.zoom, 1e-6)
    assertTrue(track.camera(2.0, size).zoom < 6.0, "A transatlantic fly zooms out midway")
  }

  @Test
  fun moves_take_the_short_way_across_the_antimeridian_and_north() {
    val track =
      cameraTrack(
        listOf(
          Keyframe(0.0, camera(zoom = 3.0, longitude = 170.0, bearing = 350.0)),
          Keyframe(2.0, camera(zoom = 3.0, longitude = -170.0, bearing = 10.0), Easing.Linear),
        ),
      )
    val middle = track.camera(1.0, size)
    assertEquals(180.0, kotlin.math.abs(middle.center.longitude), 1e-6)
    assertEquals(0.0, middle.bearing, 1e-6)
  }

  @Test
  fun smooth_keyframes_pass_through_without_stopping() {
    val track =
      Track(
        listOf(
          Keyframe(0.0, 0.0),
          Keyframe(1.0, 1.0, Easing.Smooth),
          Keyframe(2.0, 2.0, Easing.Smooth),
        ),
      )
    assertEquals(1.0, track.interpolate(1.0), 1e-9)
    val speed = (track.interpolate(1.01) - track.interpolate(0.99)) / 0.02
    assertEquals(1.0, speed, 0.01)
  }

  @Test
  fun scripts_reject_unknown_keys() {
    val error =
      assertFailsWith<IllegalArgumentException> {
        parseCaptureScript("""{"shots": [{"demo": "iridescent-globe", "durration": 2}]}""")
      }
    assertTrue("'durration'" in error.message.orEmpty(), error.message)
  }
}
