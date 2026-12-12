package org.maplibre.compose.layer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expression.dsl.Feature
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.install
import org.maplibre.compose.style.internal.toJsonElement
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.StyleLayerVisibility
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry

/** Covers the native setters for root layer properties. */
class LayerKeyRoundTripTest {

  @Test
  fun the_common_layer_keys_reach_maplibre_before_and_after_attach() = runMapTest {
    val fixture = BridgeMapFixture.create()
    fixture.use {
      it.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(it.style, "Errors: ${it.errors}")
      val source =
        GeoJsonSource(
            id = SourceId,
            data = GeoJsonData.Features(FeatureCollection<Geometry, JsonObject?>()),
          )
          .also { source -> style.install(source) }

      val beforeAttach = TestLayer("before", "symbol", source)
      beforeAttach.sourceLayer = "places"
      beforeAttach.minZoom = 3f
      beforeAttach.maxZoom = 15f
      beforeAttach.visible = false
      beforeAttach.root(
        "filter",
        (Feature["class"].cast<StringValue>() eq const("park")).asLayerProperty(),
      )
      style.install(beforeAttach)

      val afterAttach = TestLayer("after", "symbol", source)
      val afterHandle = style.install(afterAttach)
      afterAttach.sourceLayer = "roads"
      afterAttach.minZoom = 4f
      afterAttach.maxZoom = 16f
      afterAttach.visible = false
      afterAttach.root(
        "filter",
        (Feature["class"].cast<StringValue>() eq const("wood")).asLayerProperty(),
      )
      afterHandle.update(afterAttach.definition())

      val map = style.mapForTest
      val layers = map.listStyleLayers().await().associateBy { it.id }
      val before = assertNotNull(layers["before"])
      assertEquals("places", before.sourceLayer)
      assertEquals(SourceId, before.sourceId)
      assertEquals(3.0, before.minZoom)
      assertEquals(15.0, before.maxZoom)
      assertEquals(StyleLayerVisibility.NONE, before.visibility)
      assertEquals(
        Json.parseToJsonElement("""["==",["get","class"],"park"]"""),
        map.getStyleLayerProperty("before", "filter").await()?.toJsonElement(),
      )

      val after = assertNotNull(layers["after"])
      assertEquals("roads", after.sourceLayer)
      assertEquals(4.0, after.minZoom)
      assertEquals(16.0, after.maxZoom)
      assertEquals(StyleLayerVisibility.NONE, after.visibility)
      assertEquals(
        Json.parseToJsonElement("""["==",["get","class"],"wood"]"""),
        map.getStyleLayerProperty("after", "filter").await()?.toJsonElement(),
      )
      assertEquals(emptyList(), it.errors, "the map should report nothing")
    }
  }

  private companion object {
    const val SourceId = "features"
  }
}
