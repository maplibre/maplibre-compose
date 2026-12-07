package org.maplibre.compose.location

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

class LocationPuckPluginTest {

  @Test
  fun bundled_plugin_renders_location_puck_at_center(): LocationMapTestResult = runLocationMapTest {
    withLocationTestRuntime(plugins = listOf(LocationPuckPlugin)) { runtime ->
      val snapshotter =
        runtime.createSnapshotter(BlueBackgroundStyle) {
          BasicLocationPuckLayer(
            id = "puck",
            location = Position(0.0, 0.0),
            bearing = Bearing.North,
            accuracyRadius = 50.meters,
            bearingAccuracy = 30.degrees,
          ) {
            style =
              LocationPuckStyle(
                color = Color.Red,
                borderColor = Color.Red,
                borderWidth = 0.dp,
                shadowColor = Color.Transparent,
                radius = 24.dp,
              )
          }
        }
      try {
        val bitmap =
          snapshotter.capture(DpSize(128.dp, 128.dp)) {
            cameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 14.0)
          }
        val center = bitmap.argbAt(64, 64)
        val corner = bitmap.argbAt(4, 4)

        assertTrue(
          red(center) > 200 && blue(center) < 50,
          "Expected red puck at center, got #${center.toUInt().toString(16)}",
        )
        assertTrue(
          blue(corner) > 200 && red(corner) < 50,
          "Expected blue background at corner, got #${corner.toUInt().toString(16)}",
        )
      } finally {
        withContext(NonCancellable) {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
    }
  }

  @Test
  fun puck_layer_with_null_location_draws_nothing(): LocationMapTestResult = runLocationMapTest {
    withLocationTestRuntime(plugins = listOf(LocationPuckPlugin)) { runtime ->
      val snapshotter =
        runtime.createSnapshotter(BlueBackgroundStyle) {
          BasicLocationPuckLayer(id = "puck", location = null) {
            style = LocationPuckStyle(color = Color.Red, radius = 24.dp)
          }
        }
      try {
        val bitmap =
          snapshotter.capture(DpSize(128.dp, 128.dp)) {
            cameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 14.0)
          }
        val center = bitmap.argbAt(64, 64)
        assertTrue(
          blue(center) > 200 && red(center) < 50,
          "Expected blue background when location is null, got #${center.toUInt().toString(16)}",
        )
      } finally {
        withContext(NonCancellable) {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
    }
  }

  private companion object {
    val BlueBackgroundStyle =
      BaseStyle.Json(
        """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#0000ff"}}]}""",
      )

    fun ImageBitmap.argbAt(x: Int, y: Int): Int {
      val pixel = IntArray(1)
      readPixels(buffer = pixel, startX = x, startY = y, width = 1, height = 1)
      return pixel.single()
    }

    fun red(argb: Int): Int = (argb ushr 16) and 0xff

    fun blue(argb: Int): Int = argb and 0xff
  }
}
