package org.maplibre.compose.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapRequestTransform
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.runMapTest

class WebMapIntegrationTest {
  @Test
  fun browser_offscreen_snapshotter_renders_expected_pixels(): MapTestResult = runMapTest {
    val runtime = createMapRuntime()
    val snapshotter =
      runtime.createSnapshotter(BaseStyle.Empty) {
        BackgroundLayer("bg") {
          color = const(Color.Red)
        }
      }
    try {
      val image = snapshotter.capture(DpSize(64.dp, 64.dp))
      assertEquals(64, image.width)
      assertEquals(64, image.height)
      val pixels = IntArray(64 * 64)
      image.readPixels(pixels)
      val center = pixels[32 * 64 + 32]
      val actual =
        RgbaPixel(
          red = (center ushr 16) and 0xFF,
          green = (center ushr 8) and 0xFF,
          blue = center and 0xFF,
          alpha = (center ushr 24) and 0xFF,
        )
      assertTrue(actual.isNear(RgbaPixel(255, 0, 0, 255)), "expected red center pixel, got $actual")
    } finally {
      snapshotter.close()
      snapshotter.awaitClosed()
      runtime.close()
      runtime.awaitClosed()
    }
  }

  @Test
  fun request_interceptor_with_headers_installs_without_browser_rejection(): MapTestResult =
    runMapTest {
      captureWarnings { warnings ->
        val runtime = createMapRuntime {
          requestInterceptor = MapRequestInterceptor { request ->
            if (request.url.startsWith("https://tiles.example.test/")) {
              MapRequestTransform(headers = mapOf("X-Test-Token" to "abc"))
            } else {
              null
            }
          }
        }
        val snapshotter =
          runtime.createSnapshotter(BaseStyle.Empty) {
            BackgroundLayer("bg") {
              color = const(Color.Blue)
            }
          }
        try {
          val image = snapshotter.capture(DpSize(32.dp, 32.dp))
          assertEquals(32, image.width)
          assertTrue(
            warnings.none {
              it.contains("header", ignoreCase = true) ||
                it.contains("unsupported", ignoreCase = true)
            },
            "Expected browser HTTP header rules to be accepted, got warnings: $warnings",
          )
        } finally {
          snapshotter.close()
          snapshotter.awaitClosed()
          runtime.close()
          runtime.awaitClosed()
        }
      }
    }
}
