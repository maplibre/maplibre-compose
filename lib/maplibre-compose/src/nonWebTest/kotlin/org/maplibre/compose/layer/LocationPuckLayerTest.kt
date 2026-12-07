package org.maplibre.compose.layer

import androidx.compose.ui.graphics.Color
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.install
import org.maplibre.compose.testing.runMapTest

class LocationPuckLayerTest {
  // TODO(#2011): re-enable once org.maplibre.location-puck is shipped and loaded via loadPlugin.
  @Ignore
  @Test
  fun puck_properties_reach_maplibre() = runMapTest {
    BridgeMapFixture.create().use {
      it.loadStyle(BaseStyle.Empty)
      val style = assertNotNull(it.style, "Errors: ${it.errors}")

      val layer = TestLayer("puck", LocationPuckLayerType)
      layer.paintTransition("puck-position", TransitionOptions(500.milliseconds))
      layer.paint("puck-position", JsonArray(listOf(JsonPrimitive(11.0), JsonPrimitive(48.0))))
      layer.paint("puck-bearing", JsonPrimitive(45.0))
      layer.paint("puck-bearing-visible", JsonPrimitive(true))
      layer.paint("puck-accuracy-radius", JsonPrimitive(20.0))
      layer.paint(
        "puck-color",
        const(Color.Red).asLayerProperty(),
      )
      val handle = style.install(layer)
      it.awaitSettled()

      assertTrue(style.layerSummaries().any { it.id == "puck" }, "the layer should have been added")
      val transition = style.layerProperty("puck", "puck-position-transition") as? JsonObject
      assertEquals(500.0, (transition?.get("duration") as? JsonPrimitive)?.doubleOrNull)
      assertEquals(
        JsonArray(listOf(JsonPrimitive(11.0), JsonPrimitive(48.0))),
        style.layerProperty("puck", "puck-position"),
        "the position should read back as [longitude, latitude]",
      )
      assertEquals(
        45.0,
        (style.layerProperty("puck", "puck-bearing") as? JsonPrimitive)?.doubleOrNull,
      )
      assertNotNull(style.layerProperty("puck", "puck-color"))

      // A property set on the live layer takes effect too.
      layer.paint("puck-position", JsonArray(listOf(JsonPrimitive(-122.0), JsonPrimitive(37.0))))
      handle.update(layer.definition())
      assertEquals(
        JsonArray(listOf(JsonPrimitive(-122.0), JsonPrimitive(37.0))),
        style.layerProperty("puck", "puck-position"),
      )
      assertEquals(emptyList(), it.errors, "the map should report nothing")
    }
  }
}
