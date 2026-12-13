package org.maplibre.compose.source

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.expression.dsl.asBoolean
import org.maplibre.compose.expression.dsl.branch
import org.maplibre.compose.expression.dsl.case
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.layer.asLayerProperty
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.install
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.pumpUntilPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.dsl.addFeature
import org.maplibre.spatialk.geojson.dsl.buildFeatureCollection

class FeatureStateTest {
  @Test
  fun a_geojson_handle_updates_feature_state_and_the_rendered_style(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BlackStyle)
      fixture.state.moveCamera(
        CameraUpdate(center = Position(0.0, 0.0), zoom = 1.0),
      )
      val binding = checkNotNull(fixture.style)
      val source =
        GeoJsonSource(
          id = "points",
          data =
            GeoJsonData.Features(
              buildFeatureCollection<Geometry, JsonObject?> {
                addFeature(geometry = Point(Position(0.0, 0.0))) { setId(1) }
              },
            ),
        )
      fixture.state.style.sources.add(source)
      binding.install(selectableCircles(source))
      val handle = assertIs<GeoJsonSourceHandle>(fixture.state.style.sources["points"])

      fixture.pumpUntilPixel("the default circle", Center, Center, Blue)
      handle.setFeatureState(
        "1",
        buildJsonObject {
          put("selected", true)
          put("rank", 1)
        },
      )
      handle.setFeatureState("1", buildJsonObject { put("label", "chosen") })
      assertEquals(true, handle.getFeatureState("1")?.get("selected")?.jsonPrimitive?.boolean)
      assertEquals(1, handle.getFeatureState("1")?.get("rank")?.jsonPrimitive?.content?.toInt())
      assertEquals("chosen", handle.getFeatureState("1")?.get("label")?.jsonPrimitive?.content)
      fixture.pumpUntilPixel("the selected circle", Center, Center, Red)

      handle.removeFeatureState("1", "rank")
      assertEquals(null, handle.getFeatureState("1")?.get("rank"))
      assertEquals(true, handle.getFeatureState("1")?.get("selected")?.jsonPrimitive?.boolean)
      handle.removeFeatureState("1")
      assertEquals(JsonObject(emptyMap()), handle.getFeatureState("1"))
      handle.setFeatureState("1", buildJsonObject { put("selected", true) })
      handle.resetFeatureStates()
      fixture.pumpUntilPixel("the reset circle", Center, Center, Blue)
      assertEquals(JsonObject(emptyMap()), handle.getFeatureState("1"))
    }
  }

  @Test
  fun a_promoted_property_identifies_a_feature(): MapTestResult =
    selectsTheFeatureBy("sfo") { promoteId = "code" }

  @Test
  fun a_generated_id_identifies_a_feature(): MapTestResult =
    selectsTheFeatureBy("0") { generateId = true }

  /** Draws one feature whose own `id` is 41 and whose `code` is `sfo`, then selects it. */
  private fun selectsTheFeatureBy(
    featureId: String,
    options: GeoJsonOptions.Builder.() -> Unit,
  ): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BlackStyle)
      fixture.state.moveCamera(
        CameraUpdate(center = Position(0.0, 0.0), zoom = 1.0),
      )
      val binding = checkNotNull(fixture.style)
      val source =
        GeoJsonSource(
          id = "points",
          data =
            GeoJsonData.JsonString(
              """
              {"type":"Feature","id":41,"properties":{"code":"sfo"},
               "geometry":{"type":"Point","coordinates":[0,0]}}
              """
                .trimIndent(),
            ),
          block = options,
        )
      fixture.state.style.sources.add(source)
      binding.install(selectableCircles(source))
      val handle = assertIs<GeoJsonSourceHandle>(fixture.state.style.sources["points"])

      fixture.pumpUntilPixel("the default circle", Center, Center, Blue)
      val rendered = fixture.state.queryRenderedFeatures(DpRect(0.dp, 0.dp, 512.dp, 512.dp))
      assertEquals(setOf<String?>(featureId), rendered.map { it.id?.content }.toSet())
      handle.setFeatureState(featureId, buildJsonObject { put("selected", true) })
      fixture.pumpUntilPixel("the selected circle", Center, Center, Red)
    }
  }

  /**
   * A circle layer that draws features red when their `selected` state is true, and blue if not.
   */
  private fun selectableCircles(source: Source): TestLayer {
    val layer = TestLayer("circles", "circle", source)
    layer.paint("circle-radius", const(48.dp).asLayerProperty())
    layer.paint(
      "circle-color",
      case(
          branch(feature.state("selected").asBoolean(const(false)), const(Color.Red)),
          fallback = const(Color.Blue),
        )
        .asLayerProperty(),
    )
    return layer
  }

  private companion object {
    const val Center = 256
    val Red = RgbaPixel(255, 0, 0, 255)
    val Blue = RgbaPixel(0, 0, 255, 255)
    val BlackStyle =
      BaseStyle.Json(
        """
        {"version":8,"sources":{},"layers":[
          {"id":"background","type":"background","paint":{"background-color":"#000000"}}
        ]}
        """
          .trimIndent(),
      )
  }
}
