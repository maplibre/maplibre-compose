package org.maplibre.compose.layer

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.dsl.Feature
import org.maplibre.compose.expression.dsl.bearing
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.format
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.interpolateHcl
import org.maplibre.compose.expression.dsl.interpolateLab
import org.maplibre.compose.expression.dsl.interpolateOklab
import org.maplibre.compose.expression.dsl.interpolateOklch
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.pitch
import org.maplibre.compose.expression.dsl.span
import org.maplibre.compose.expression.dsl.textOffset
import org.maplibre.compose.expression.dsl.textVariableAnchorOffset
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.LayerBlend
import org.maplibre.compose.expression.value.SymbolAnchor
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.source.RasterTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.install
import org.maplibre.compose.style.internal.LayerInstallation
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.compose.testing.MapFixture
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.composeStyle
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.readLayerProperty
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.dsl.featureCollectionOf

/** Representative values crossing the JSON insertion and live-property engine APIs. */
class LayerPropertyRoundTripTest {
  @Test
  fun property_values_survive_layer_insertion_and_live_updates(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(fixture.style)
      val source =
        GeoJsonSource(
          "features",
          GeoJsonData.Features(featureCollectionOf()),
        )
      style.install(source)
      for ((index, case) in Cases.withIndex()) {
        val before = TestLayer("before-$index", "symbol", source)
        case.apply(before)
        style.install(before)
        assertProperty(fixture, before.id, case)

        val after = TestLayer("after-$index", "symbol", source)
        val installation = style.install(after)
        case.apply(after)
        style.run { installation.update(after.definition()) }
        assertProperty(fixture, after.id, case)
      }
      assertEquals(emptyList(), fixture.errors)
    }
  }

  @Test
  fun zoom_bounds_update_independently_and_omitted_bounds_reset(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(fixture.style)
      val layer =
        TestLayer("background", "background").apply {
          minZoom = 3f
          maxZoom = 15f
        }
      val installation = style.install(layer)
      layer.minZoom = 4f
      style.run {
        installation.update(layer.definition())
      }
      assertTrue(fixture.readLayerProperty(layer.id, "minzoom")!!.equivalentTo(JsonPrimitive(4)))
      assertTrue(fixture.readLayerProperty(layer.id, "maxzoom")!!.equivalentTo(JsonPrimitive(15)))

      layer.maxZoom = 16f
      style.run {
        installation.update(layer.definition())
      }
      assertTrue(fixture.readLayerProperty(layer.id, "minzoom")!!.equivalentTo(JsonPrimitive(4)))
      assertTrue(fixture.readLayerProperty(layer.id, "maxzoom")!!.equivalentTo(JsonPrimitive(16)))

      layer.root("minzoom", JsonNull)
      layer.root("maxzoom", JsonNull)
      style.run {
        installation.update(layer.definition())
      }
      assertTrue(fixture.readLayerProperty(layer.id, "minzoom")!!.equivalentTo(JsonPrimitive(0)))
      assertTrue(fixture.readLayerProperty(layer.id, "maxzoom")!!.equivalentTo(JsonPrimitive(24)))

      assertEquals(emptyList(), fixture.errors)
    }
  }

  @Test
  fun filters_update_and_clear_through_the_filter_api(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(fixture.style)
      val source =
        GeoJsonSource(
          "features",
          GeoJsonData.Features(featureCollectionOf()),
        )
      style.install(source)
      val layer = TestLayer("filtered", "circle", source)
      val original = Json.parseToJsonElement("""["==",["get","class"],"park"]""")
      layer.root("filter", original)
      val installation = style.install(layer)
      assertEquals(original, fixture.readLayerProperty(layer.id, "filter"))
      val updated = Json.parseToJsonElement("""["==",["get","class"],"wood"]""")
      layer.root("filter", updated)
      style.run { installation.update(layer.definition()) }
      assertEquals(updated, fixture.readLayerProperty(layer.id, "filter"))
      layer.root("filter", JsonNull)
      style.run { installation.update(layer.definition()) }
      val cleared = fixture.readLayerProperty(layer.id, "filter")
      assertNull(cleared, "cleared filter: $cleared")
      assertEquals(emptyList(), fixture.errors)
    }
  }

  @Test
  fun transitions_install_update_and_return_to_the_global_timing(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(fixture.style)
      val layer = TestLayer("timed", "background")
      layer.paintTransition(
        "background-color",
        TransitionOptions(700.milliseconds, 50.milliseconds),
      )
      val scale = systemAnimatorDurationScale()
      val installation = style.run { LayerInstallation(style, layer.definition(), "", scale) }
      suspend fun assertTiming(duration: Double, delay: Double) {
        val written =
          assertNotNull(fixture.readLayerProperty(layer.id, "background-color-transition"))
        val expected =
          Json.parseToJsonElement("""{"duration":${duration * scale},"delay":${delay * scale}}""")
        assertTrue(written.equivalentTo(expected), "expected $expected, got $written")
      }
      assertTiming(700.0, 50.0)
      layer.paintTransition("background-color", TransitionOptions(200.milliseconds))
      style.run { installation.update(layer.definition(), scale) }
      assertTiming(200.0, 0.0)
      layer.paintTransition("background-color", null)
      style.run { installation.update(layer.definition(), scale) }
      val cleared = fixture.readLayerProperty(layer.id, "background-color-transition")
      // MapLibre reports no transition once it is cleared, so the layer falls back to the style's.
      assertNull(cleared, "cleared transition: $cleared")
      assertEquals(emptyList(), fixture.errors)
    }
  }

  @Test
  fun blend_modes_rounded_corners_multidirectional_hillshade_and_geojson_options_install_cleanly():
    MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(fixture.style)

      val geoJson =
        GeoJsonSource(
          id = "filtered-features",
          data = GeoJsonData.Features(featureCollectionOf()),
        ) {
          filter = Feature["active"].cast<BooleanValue>()
          generateId = true
          promoteId = "external_id"
        }
      val raster =
        RasterTileSource("raster", tiles = listOf("https://example.invalid/{z}/{x}/{y}.png")) {
          volatile = true
        }
      val dem =
        RasterDemTileSource("dem", tiles = listOf("https://example.invalid/{z}/{x}/{y}.png")) {
          volatile = true
        }

      val composed = composeStyle {
        FillLayer("fill-blend", geoJson) {
          layerBlend = const(LayerBlend.Multiply)
          roundedCornerDistance = const(4f)
          color =
            interpolateOklab(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue))
        }
        LineLayer("line-blend", geoJson) {
          layerBlend = const(LayerBlend.Screen)
          color =
            interpolateOklch(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue))
          opacity = interpolate(linear(), pitch(), 0f to const(1f), 60f to const(0.5f))
        }
        RasterLayer("raster-blend", raster) { layerBlend = const(LayerBlend.Overlay) }
        HillshadeLayer("hillshade-multi", dem) {
          shadowColor = const(listOf(Color.Black, Color.DarkGray))
          highlightColor = const(listOf(Color.White, Color.LightGray))
        }
        SymbolLayer("symbol-bearing", geoJson) {
          iconRotate = bearing()
        }
      }

      fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, composed.revision)

      assertEquals(
        JsonPrimitive("multiply"),
        fixture.readLayerProperty("fill-blend", "fill-layer-blend"),
      )
      assertTrue(
        fixture
          .readLayerProperty("fill-blend", "fill-rounded-corner-distance")!!
          .equivalentTo(
            JsonPrimitive(4.0),
          ),
      )
      assertEquals(
        JsonPrimitive("screen"),
        fixture.readLayerProperty("line-blend", "line-layer-blend"),
      )
      assertEquals(
        JsonPrimitive("overlay"),
        fixture.readLayerProperty("raster-blend", "raster-layer-blend"),
      )
      assertNotNull(fixture.readLayerProperty("hillshade-multi", "hillshade-shadow-color"))
      assertEquals(emptyList(), fixture.errors)
    }
  }

  private suspend fun assertProperty(fixture: MapFixture, id: String, case: Case) {
    val actual = assertNotNull(fixture.readLayerProperty(id, case.property), "$id ${case.property}")
    val expected = Json.parseToJsonElement(case.expected)
    assertTrue(
      actual.equivalentTo(expected),
      "$id ${case.property}: expected $expected, got $actual",
    )
  }

  /** Allows numeric round-off and differences in how platforms format color channels. */
  private fun JsonElement.equivalentTo(expected: JsonElement): Boolean =
    when {
      this is JsonPrimitive && expected is JsonPrimitive -> {
        val actualNumber = doubleOrNull
        val expectedNumber = expected.doubleOrNull
        if (!isString && !expected.isString && actualNumber != null && expectedNumber != null) {
          abs(actualNumber - expectedNumber) <= 1e-5
        } else if (
          isString &&
            expected.isString &&
            content.startsWith("rgba(") &&
            expected.content.startsWith("rgba(")
        ) {
          // Compose Color channels are Float values on Wasm and Native, and JS numbers on JS.
          val actualChannels = content.removePrefix("rgba(").removeSuffix(")").split(',')
          val expectedChannels = expected.content.removePrefix("rgba(").removeSuffix(")").split(',')
          actualChannels.size == 4 &&
            expectedChannels.size == 4 &&
            actualChannels.zip(expectedChannels).all { (actual, wanted) ->
              abs(actual.trim().toDouble() - wanted.trim().toDouble()) <= 1e-5
            }
        } else this == expected
      }
      this is JsonArray && expected is JsonArray ->
        size == expected.size &&
          zip(expected).all { (actual, wanted) -> actual.equivalentTo(wanted) }
      this is JsonObject && expected is JsonObject ->
        keys == expected.keys &&
          all { (key, actual) -> actual.equivalentTo(expected.getValue(key)) }
      else -> this == expected
    }

  private class Case(val property: String, val expected: String, val apply: (TestLayer) -> Unit)

  private companion object {
    val Cases =
      listOf<Case>(
        Case("symbol-spacing", "30.0") {
          it.layout("symbol-spacing", const(30.dp).asLayerProperty())
        },
        Case("symbol-sort-key", """["number",["get","rank"]]""") {
          it.layout("symbol-sort-key", Feature["rank"].cast<FloatValue>().asLayerProperty())
        },
        Case("icon-allow-overlap", "true") {
          it.layout("icon-allow-overlap", const(true).asLayerProperty())
        },
        Case(
          "icon-text-fit-padding",
          "[-2.5,0.1,-7.1,2.5]",
        ) {
          it.layout(
            "icon-text-fit-padding",
            const(DpPadding(2.5.dp, (-2.5).dp, 0.1.dp, (-7.1).dp)).asLayerProperty(),
          )
        },
        Case("icon-image", """["image","marker"]""") {
          it.layout("icon-image", image("marker").asLayerProperty())
        },
        Case("text-field", """["format","Hello",{}]""") {
          it.layout("text-field", format(span("Hello")).asLayerProperty())
        },
        Case(
          "text-variable-anchor-offset",
          """["top",[0.0,1.0],"bottom",[0.0,-2.0]]""",
        ) {
          it.layout(
            "text-variable-anchor-offset",
            textVariableAnchorOffset(
                SymbolAnchor.Top to textOffset(0.sp, 16.sp),
                SymbolAnchor.Bottom to textOffset(0.em, (-2).em),
              )
              .compile(
                object : ExpressionContext by ExpressionContext.None {
                  override val spScale = const(0.0625f)
                  override val emScale = const(1f)
                },
              ),
          )
        },
        Case("text-opacity", """["interpolate",["linear"],["zoom"],0.0,0.0,10.0,1.0]""") {
          it.paint(
            "text-opacity",
            interpolate(linear(), zoom(), 0f to const(0f), 10f to const(1f))
              .cast<FloatValue>()
              .asLayerProperty(),
          )
        },
        Case("text-color", "\"rgba(17, 34, 51, 0.5019607843137255)\"") {
          it.paint("text-color", const(Color(0x80112233)).asLayerProperty())
        },
        Case(
          "text-halo-color",
          """["interpolate-hcl",["linear"],["zoom"],0.0,["rgba",255.0,0.0,0.0,1.0],10.0,["rgba",0.0,0.0,255.0,1.0]]""",
        ) {
          it.paint(
            "text-halo-color",
            interpolateHcl(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue))
              .asLayerProperty(),
          )
        },
        Case(
          "icon-color",
          """["interpolate-lab",["linear"],["zoom"],0.0,["rgba",255.0,0.0,0.0,1.0],10.0,["rgba",0.0,0.0,255.0,1.0]]""",
        ) {
          it.paint(
            "icon-color",
            interpolateLab(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue))
              .asLayerProperty(),
          )
        },
      )
  }
}
