package org.maplibre.compose.layer

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogger
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.install
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry

/**
 * A layer update writes each changed property on its own, so a value MapLibre Native refuses must
 * not escape into the Compose applier or hold back the writes after it.
 */
class RejectedLayerPropertyTest {

  private val previousLogger = MapLogging.logger

  @BeforeTest
  fun captureWarnings() {
    Captured.clear()
    MapLogging.logger = MapLogger { record ->
      if (record.level >= MapLogLevel.Warning) Captured += record.message
      previousLogger?.log(record)
    }
  }

  @AfterTest
  fun restoreLogger() {
    MapLogging.logger = previousLogger
  }

  @Test
  fun a_refused_value_keeps_the_previous_value_and_later_writes_still_apply() = runMapTest {
    val fixture = BridgeMapFixture.create()
    fixture.use {
      it.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(it.style, "Errors: ${it.errors}")
      val source =
        GeoJsonSource(
            id = "features",
            data = GeoJsonData.Features(FeatureCollection<Geometry, JsonObject?>()),
          )
          .also { style.install(it) }

      val layer = TestLayer("labels", "symbol", source)
      layer.layout("text-rotation-alignment", JsonPrimitive("map"))
      val handle = style.install(layer)

      layer.layout("text-rotation-alignment", JsonPrimitive("sideways"))
      layer.paint("text-opacity", JsonPrimitive(0.75))
      handle.update(layer.definition())
      assertEquals(JsonPrimitive(0.75), style.layerProperty("labels", "text-opacity"))
      assertEquals(
        JsonPrimitive("map"),
        style.layerProperty("labels", "text-rotation-alignment"),
        "the layer should have kept the value MapLibre accepted",
      )
      fixture.awaitUntil("the rejected property warning") {
        Captured.any { "'labels' property 'text-rotation-alignment'" in it && "sideways" in it }
      }
      assertEquals(emptyList(), it.errors, "the map should report nothing")
    }
  }

  private companion object {
    /** Warnings the library logged. */
    val Captured = RecordingList<String>()
  }
}
