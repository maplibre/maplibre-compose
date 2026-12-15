package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.map.internal.checkSnapshotterBackends
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.withTestMapRuntime
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.dsl.addFeature
import org.maplibre.spatialk.geojson.dsl.buildFeatureCollection

class EngineSnapshotterTest {
  @Test
  fun snapshotter_rejects_a_runtime_without_an_offscreen_backend() {
    assertFailsWith<MapSnapshotException> { checkSnapshotterBackends(Result.success(emptySet())) }
  }

  @Test
  fun snapshotter_reports_why_the_native_runtime_failed_to_load() {
    val loadFailure = IllegalStateException("maplibre-native-ffi is not packaged")

    val failure =
      assertFailsWith<MapSnapshotException> {
        checkSnapshotterBackends(Result.failure(loadFailure))
      }

    assertSame(loadFailure, failure.cause)
  }

  @Test
  fun composed_source_and_layer_render_into_an_offscreen_snapshot(): MapTestResult = runMapTest {
    withTestMapRuntime { runtime ->
      val snapshotter = runtime.createSnapshotter(BackgroundStyle, content = pointComposition())
      try {
        val densityOne =
          snapshotter.capture(DpSize(Size.dp, Size.dp)) {
            cameraPosition =
              CameraPosition(
                center = Position(longitude = 0.0, latitude = 0.0),
                zoom = 2.0,
                // The middle of the map less 24 dp on the left and 16 dp at the bottom.
                focus = TransformOrigin((44.0 / Size).toFloat(), (24.0 / Size).toFloat()),
              )
          }
        val densityTwo =
          snapshotter.capture(DpSize(Size.dp, Size.dp)) {
            density = Density(2f)
            cameraPosition =
              CameraPosition(
                center = Position(longitude = 0.0, latitude = 0.0),
                zoom = 2.0,
                // The middle of the map less 24 dp on the left and 16 dp at the bottom.
                focus = TransformOrigin((44.0 / Size).toFloat(), (24.0 / Size).toFloat()),
              )
          }

        assertEquals(Size, densityOne.width)
        assertEquals(Size, densityOne.height)
        assertEquals(Size * 2, densityTwo.width)
        assertEquals(Size * 2, densityTwo.height)
        assertEquals(Background, densityOne.readPixel(6, Size / 2))
        assertEquals(Background, densityTwo.readPixel(12, Size))
        assertEquals(Green, densityOne.readPixel(Size - 6, Size / 2 - 8))
        assertEquals(Green, densityTwo.readPixel(Size * 2 - 12, Size - 16))
      } finally {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }

  /**
   * A cancelled capture leaves its still image pending, so the snapshotter replaces its engine.
   * Each later capture must still render its own image, wherever the cancelled one stopped.
   */
  @Test
  fun an_abandoned_capture_leaves_the_next_capture_able_to_render(): MapTestResult = runMapTest {
    val request =
      MapSnapshotRequest(DpSize(Size.dp, Size.dp)) {
        cameraPosition =
          CameraPosition(center = Position(longitude = 0.0, latitude = 0.0), zoom = 2.0)
      }
    withTestMapRuntime { runtime ->
      val snapshotter = runtime.createSnapshotter(BackgroundStyle, content = pointComposition())
      try {
        for (delayMillis in listOf(0L, 1L, 5L, 20L, 50L)) {
          val abandoned = launch {
            snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }
          }
          delay(delayMillis)
          abandoned.cancelAndJoin()

          val image = snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }
          assertEquals(Background, image.readPixel(6, Size / 2), "after $delayMillis ms")
          assertEquals(Green, image.readPixel(Size / 2, Size / 2), "after $delayMillis ms")
        }
      } finally {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }

  @Test
  fun returning_to_an_equal_base_style_creates_a_fresh_style_identity(): MapTestResult =
    runMapTest {
      withTestMapRuntime { runtime ->
        val snapshotter = runtime.createSnapshotter(BackgroundStyle, content = pointComposition())
        try {
          val request =
            MapSnapshotRequest(DpSize(Size.dp, Size.dp)) {
              cameraPosition = CameraPosition(zoom = 2.0)
            }
          snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }

          snapshotter.style.asMutable!!.baseStyle = AlternateStyle
          snapshotter.style.asMutable!!.baseStyle = BackgroundStyle
          val captured =
            snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }

          assertEquals(Green, captured.readPixel(Size / 2, Size / 2))
        } finally {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
    }

  @Test
  fun a_rejected_inline_style_cannot_fail_the_next_capture(): MapTestResult = runMapTest {
    withTestMapRuntime { runtime ->
      val snapshotter = runtime.createSnapshotter(BaseStyle.Json("{not json}"))
      try {
        val rejected = runCatching { snapshotter.capture(DpSize(Size.dp, Size.dp)) }
        assertTrue(rejected.isFailure)

        snapshotter.style.asMutable!!.baseStyle = BackgroundStyle
        val captured = snapshotter.capture(DpSize(Size.dp, Size.dp))

        assertEquals(Background, captured.readPixel(0, 0))
      } finally {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }

  @Test
  fun invalid_initial_geojson_fails_capture_and_corrected_data_renders(): MapTestResult =
    runMapTest {
      val data = mutableStateOf<GeoJsonData>(GeoJsonData.JsonString("{not json}"))
      withTestMapRuntime { runtime ->
        val snapshotter =
          runtime.createSnapshotter(BackgroundStyle, content = pointComposition { data.value })
        try {
          val request =
            MapSnapshotRequest(DpSize(Size.dp, Size.dp)) {
              cameraPosition = CameraPosition(zoom = 2.0)
            }
          assertFailsWith<MapSnapshotException> {
            snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }
          }
          assertFailsWith<MapSnapshotException> {
            snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }
          }

          data.value = PointData
          val captured =
            snapshotter.capture(request.size) { cameraPosition = request.cameraPosition }

          assertEquals(Green, captured.readPixel(Size / 2, Size / 2))
        } finally {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
    }

  @OptIn(ExperimentalMaplibreComposeApi::class)
  @Test
  fun snapshotter_viewport_reflects_projection_override_and_clears_back_to_base(): MapTestResult =
    runMapTest {
      val seenViewports = mutableListOf<Viewport>()
      val captureCamera =
        CameraPosition(center = Position(longitude = 0.0, latitude = 0.0), zoom = 1.0)
      val sample = Position(longitude = 45.0, latitude = 45.0)
      withTestMapRuntime { runtime ->
        val baselineSnapshotter =
          runtime.createSnapshotter(baseStyle = BackgroundStyle) {
            seenViewports += assertNotNull(LocalViewport.current)
          }
        val baselineMercatorOffset =
          try {
            baselineSnapshotter.capture(DpSize(Size.dp, Size.dp)) {
              cameraPosition = captureCamera
            }
            seenViewports.last().screenLocationFromPosition(sample)
          } finally {
            baselineSnapshotter.close()
            baselineSnapshotter.awaitClosed()
          }

        val snapshotter =
          runtime.createSnapshotter(
            baseStyle = BackgroundStyle,
            styleOptions = StyleOptions { projection = Projection(ProjectionType.Globe) },
          ) {
            seenViewports += assertNotNull(LocalViewport.current)
          }
        try {
          // First capture composes against Globe (override), not base Mercator.
          snapshotter.capture(DpSize(Size.dp, Size.dp)) { cameraPosition = captureCamera }
          val globeOffset = seenViewports.last().screenLocationFromPosition(sample)
          assertNotEquals(baselineMercatorOffset, globeOffset)

          // Clearing styleOptions back to Standard composes against base Mercator.
          snapshotter.style.asMutable!!.styleOptions = StyleOptions()
          snapshotter.capture(DpSize(Size.dp, Size.dp)) { cameraPosition = captureCamera }
          val restoredMercatorOffset = seenViewports.last().screenLocationFromPosition(sample)
          assertEquals(baselineMercatorOffset, restoredMercatorOffset)
        } finally {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
    }

  @OptIn(ExperimentalMaplibreComposeApi::class)
  @Test
  fun style_options_projection_ownership_and_imperative_fallback(): MapTestResult = runMapTest {
    var failComposition = false
    withTestMapRuntime { runtime ->
      val snapshotter =
        runtime.createSnapshotter(baseStyle = BackgroundStyle) {
          if (failComposition) error("boom")
        }
      try {
        // Imperative projection stays intact across a failed capture when styleOptions leaves it
        // unset.
        snapshotter.capture(DpSize(Size.dp, Size.dp))
        snapshotter.style.projection.set(Projection(ProjectionType.Globe))
        assertEquals(JsonPrimitive("globe"), snapshotter.style.projection.getProperty("type"))

        failComposition = true
        assertFailsWith<MapSnapshotException> { snapshotter.capture(DpSize(Size.dp, Size.dp)) }
        failComposition = false
        snapshotter.capture(DpSize(Size.dp, Size.dp))
        assertEquals(JsonPrimitive("globe"), snapshotter.style.projection.getProperty("type"))

        // Setting styleOptions.projection blocks imperative writes immediately before capture.
        snapshotter.style.asMutable!!.styleOptions = StyleOptions {
          projection = Projection(ProjectionType.Mercator)
        }
        assertFailsWith<IllegalStateException> {
          snapshotter.style.projection.set(Projection(ProjectionType.Globe))
        }
        snapshotter.capture(DpSize(Size.dp, Size.dp))
        assertEquals(JsonPrimitive("mercator"), snapshotter.style.projection.getProperty("type"))

        // Clearing styleOptions keeps blocking imperative writes until capture clears the engine
        // override, after which imperative writes succeed again.
        snapshotter.style.asMutable!!.styleOptions = StyleOptions()
        assertFailsWith<IllegalStateException> {
          snapshotter.style.projection.set(Projection(ProjectionType.Globe))
        }
        snapshotter.capture(DpSize(Size.dp, Size.dp))
        snapshotter.style.projection.set(Projection(ProjectionType.Globe))
        assertEquals(JsonPrimitive("globe"), snapshotter.style.projection.getProperty("type"))
      } finally {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }

  private fun pointComposition(
    data: () -> GeoJsonData = { PointData },
  ): @Composable @MaplibreComposable () -> Unit {
    return {
      val points =
        GeoJsonSource(
          id = "points",
          data = data(),
        )
      CircleLayer(id = "composed-circle", source = points) {
        color = const(Color.Green)
        radius = const(20.dp)
      }
    }
  }

  private fun androidx.compose.ui.graphics.ImageBitmap.readPixel(x: Int, y: Int): RgbaPixel {
    val pixel = IntArray(1)
    readPixels(
      buffer = pixel,
      startX = x,
      startY = y,
      width = 1,
      height = 1,
    )
    return pixel.single().toRgbaPixel()
  }

  private fun Int.toRgbaPixel() =
    RgbaPixel(
      red = this ushr 16 and 0xff,
      green = this ushr 8 and 0xff,
      blue = this and 0xff,
      alpha = this ushr 24 and 0xff,
    )

  private companion object {
    const val Size = 64
    val Background = RgbaPixel(red = 51, green = 102, blue = 153, alpha = 255)
    val Green = RgbaPixel(red = 0, green = 255, blue = 0, alpha = 255)
    val PointData =
      GeoJsonData.Features(
        buildFeatureCollection<Geometry, JsonObject?> {
          addFeature(geometry = Point(Position(longitude = 0.0, latitude = 0.0)))
        },
      )
    val BackgroundStyle =
      BaseStyle.Json(
        """
        {"version":8,"sources":{},"layers":[
          {"id":"base-background","type":"background","paint":{"background-color":"#336699"}}
        ]}
        """
          .trimIndent(),
      )
    val AlternateStyle =
      BaseStyle.Json(
        """{"version":8,"sources":{},"layers":[{"id":"alternate","type":"background"}]}""",
      )
  }
}
