package org.maplibre.compose.map

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.internal.GroundScaleGlobalState
import org.maplibre.compose.style.internal.groundScale
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.setImage
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.dsl.addFeature
import org.maplibre.spatialk.geojson.dsl.buildFeatureCollection
import org.maplibre.spatialk.geojson.dsl.featureCollectionOf

class SnapshotCompositionTest {
  @Test
  fun repeated_captures_update_declared_content_and_release_its_ids(): MapTestResult = runMapTest {
    val source = GeoJsonSource("features", GeoJsonData.Features(featureCollectionOf()))
    val bitmap = ImageBitmap(1, 1)
    var declared by mutableStateOf(true)
    var layerVisible by mutableStateOf(true)
    withTestSnapshotter(
      EmptyStyle,
      content = {
        if (declared)
          SymbolLayer("pin", source) {
            visible = layerVisible
            iconImage = image(bitmap)
          }
      },
    ) { _, snapshotter ->
      val style = snapshotter.style
      snapshotter.capture(Request)
      val sourceHandle = assertNotNull(style.sources[source])
      val layerHandle = assertNotNull(style.layers["pin"])
      val iconImage = assertIs<JsonArray>(layerHandle.getProperty("icon-image"))
      val imageId = iconImage[1].jsonPrimitive.content
      val imageHandle = assertNotNull(style.images[imageId])
      // Declared content belongs to the composition, not to imperative commands.
      assertNull(sourceHandle.asMutable)
      assertNull(layerHandle.asMutable)
      assertNull(imageHandle.asMutable)
      assertFailsWith<IllegalStateException> { style.sources.add(source) }
      assertFailsWith<IllegalStateException> { style.images.remove(imageId) }
      assertFailsWith<IllegalStateException> { style.setImage(imageId, bitmap) }

      snapshotter.capture(Request)
      assertSame(sourceHandle, style.sources[source])
      assertSame(layerHandle, style.layers["pin"])
      layerVisible = false
      snapshotter.capture(Request)
      assertEquals(JsonPrimitive("none"), style.layers["pin"]?.getProperty("visibility"))

      declared = false
      snapshotter.capture(Request)
      assertNull(style.sources[source])
      assertNull(style.layers["pin"])
      assertNull(style.images[imageId])
      // Handles of released content expire: they do nothing rather than throw.
      sourceHandle.resetFeatureStates()
      assertNull(layerHandle.getProperty("visibility"))
      assertNull(imageHandle.asMutable)
      // The released IDs are free for imperative commands.
      assertNotNull(style.sources.add(source))
      style.setImage(imageId, bitmap)
    }
  }

  @Test
  fun a_capture_writes_the_ground_scale_of_its_camera(): MapTestResult = runMapTest {
    withTestSnapshotter(EmptyStyle) { _, snapshotter ->
      snapshotter.capture(Request.size) {
        cameraPosition = CameraPosition(center = Position(0.0, 60.0))
      }

      // Read back from the engine, which stores the number in its own precision.
      val written = snapshotter.style.globalStateValues()?.get(GroundScaleGlobalState)
      assertEquals(
        groundScale(latitude = 60.0).toDouble(),
        assertNotNull(written, "No ground scale was written").jsonPrimitive.double,
        absoluteTolerance = 0.01,
      )
    }
  }

  @Test
  fun a_throwing_anchor_predicate_fails_the_capture(): MapTestResult = runMapTest {
    var throwing by mutableStateOf(true)
    withTestSnapshotter(
      backgroundStyle(Blue),
      content = {
        Anchor.Above({ if (throwing) error("bad predicate") else it.id == "base" }) {
          BackgroundLayer("over") {
            color = const(Color.Green)
          }
        }
      },
    ) { _, snapshotter ->
      val thrown = assertFailsWith<MapSnapshotException> { snapshotter.capture(Request) }
      // Coroutines on the JVM can rethrow a copy that has the original exception as its cause.
      assertTrue(
        generateSequence<Throwable>(thrown) { it.cause }
          .any { it is IllegalStateException && it.message == "bad predicate" },
        "Thrown: ${thrown.stackTraceToString()}",
      )

      // The failure leaves the snapshotter usable, with the anchored layer in place once it works.
      throwing = false
      val image = snapshotter.capture(Request)
      assertEquals(listOf("base", "over"), snapshotter.style.layers.map { it.id })
      assertEquals(GreenPixel, image.pixelAt(0, 0))
    }
  }

  @Test
  fun snapshot_disposes_style_effects_without_holding_resource_commands(): MapTestResult =
    runMapTest {
      val cleanup = CompletableDeferred<Result<Unit>>()
      lateinit var snapshotter: MapSnapshotter
      lateinit var runtime: MapRuntime
      withTestSnapshotter(
        EmptyStyle,
        content = {
          val scope = rememberCoroutineScope()
          DisposableEffect(Unit) {
            val job =
              scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                  awaitCancellation()
                } finally {
                  withContext(NonCancellable + runtime.mainDispatcher) {
                    cleanup.complete(
                      runCatching {
                        withTimeout(5_000) {
                          snapshotter.style.globalState.get()
                          Unit
                        }
                      },
                    )
                  }
                }
              }
            onDispose { job.cancel() }
          }
        },
      ) { testRuntime, testSnapshotter ->
        runtime = testRuntime
        snapshotter = testSnapshotter
        snapshotter.capture(Request)
        cleanup.await().getOrThrow()
      }
    }

  @Test
  fun snapshot_waits_for_painter_pixels_and_the_compiled_image_property(): MapTestResult =
    runMapTest {
      val source =
        GeoJsonSource(
          "features",
          GeoJsonData.Features(
            buildFeatureCollection<Geometry, JsonObject?> {
              addFeature(geometry = Point(Position(longitude = 0.0, latitude = 0.0)))
            },
          ),
        )
      val painter = ColorPainter(Color.Red)
      withTestSnapshotter(
        backgroundStyle(Blue),
        content = {
          SymbolLayer(id = "pin", source = source) {
            iconImage = image(painter, size = DpSize(16.dp, 16.dp))
            iconAllowOverlap = const(true)
          }
        },
      ) { _, snapshotter ->
        val bitmap = snapshotter.capture(Request)

        val iconImage =
          assertIs<JsonArray>(snapshotter.style.layers["pin"]?.getProperty("icon-image"))
        assertEquals("image", iconImage[0].jsonPrimitive.content)
        assertNotNull(snapshotter.style.images[iconImage[1].jsonPrimitive.content])
        val center = Request.extent().width / 2
        assertEquals(RedPixel, bitmap.pixelAt(center, center))
        assertEquals(BluePixel, bitmap.pixelAt(0, 0))
      }
    }

  @Test
  fun each_capture_composes_current_state_in_its_own_environment(): MapTestResult = runMapTest {
    data class Evaluation(
      val value: String,
      val viewport: DpSize?,
      val density: Density,
      val direction: LayoutDirection,
      val mapState: MapState? = null,
    )

    var value by mutableStateOf("first")
    var observed: Evaluation? = null
    withTestSnapshotter(
      EmptyStyle,
      content = {
        val evaluation =
          Evaluation(
            value,
            LocalViewport.current?.size,
            LocalDensity.current,
            LocalLayoutDirection.current,
            LocalMapState.current,
          )
        SideEffect { observed = evaluation }
      },
    ) { _, snapshotter ->
      snapshotter.capture(DpSize(30.dp, 20.dp)) {
        density = Density(2f, 1.5f)
        layoutDirection = LayoutDirection.Rtl
      }
      assertEquals(
        Evaluation("first", DpSize(30.dp, 20.dp), Density(2f, 1.5f), LayoutDirection.Rtl),
        observed,
      )

      value = "second"
      snapshotter.capture(DpSize(10.dp, 40.dp)) {
        density = Density(3f, 2f)
        layoutDirection = LayoutDirection.Ltr
      }
      assertEquals(
        Evaluation("second", DpSize(10.dp, 40.dp), Density(3f, 2f), LayoutDirection.Ltr),
        observed,
      )
    }
  }

  @Test
  fun captures_a_pitch_above_the_default_map_limit(): MapTestResult = runMapTest {
    var pitch: Double? = null
    withTestSnapshotter(
      EmptyStyle,
      content = {
        val viewport = LocalViewport.current
        SideEffect { pitch = viewport?.cameraPosition?.pitch }
      },
    ) { _, snapshotter ->
      snapshotter.capture(DpSize(40.dp, 40.dp)) {
        cameraPosition = CameraPosition(zoom = 10.0, pitch = 75.0)
      }
      assertEquals(75.0, checkNotNull(pitch), absoluteTolerance = 1e-9)
    }
  }

  private suspend fun MapSnapshotter.capture(request: MapSnapshotRequest): ImageBitmap =
    capture(request.size) { cameraPosition = request.cameraPosition }

  private companion object {
    const val Blue = "#0000ff"
    val BluePixel = RgbaPixel(red = 0, green = 0, blue = 255, alpha = 255)
    val GreenPixel = RgbaPixel(red = 0, green = 255, blue = 0, alpha = 255)
    val RedPixel = RgbaPixel(red = 255, green = 0, blue = 0, alpha = 255)
    val EmptyStyle = backgroundStyle("#ffffff")
    val Request =
      MapSnapshotRequest(DpSize(32.dp, 32.dp)) {
        cameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 1.0)
      }
  }
}
