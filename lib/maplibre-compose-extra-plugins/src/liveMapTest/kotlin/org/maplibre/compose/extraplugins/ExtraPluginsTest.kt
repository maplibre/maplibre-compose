package org.maplibre.compose.extraplugins

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

class ExtraPluginsTest {

  @Test
  fun bundled_extra_plugins_render_ngon_with_mix_color(): ExtraPluginsMapTestResult =
    runExtraPluginsMapTest {
      withExtraPluginsTestRuntime(plugins = listOf(ExtraPlugins)) { runtime ->
        val snapshotter =
          runtime.createSnapshotter(BlueBackgroundStyle) {
            val point =
              rememberGeoJsonSource(
                GeoJsonData.Features(Feature(Point(Position(0.0, 0.0)), JsonObject(emptyMap()))),
              )
            NgonLayer(id = "ngon", source = point) {
              radius = const(24.dp)
              corners = const(6f)
              color = mixColor(const(Color.Red), const(Color.Red), const(0.5f))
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
            "Expected red ngon at center, got #${center.toUInt().toString(16)}",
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
