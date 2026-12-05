package org.maplibre.compose.layers

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.ast.ExpressionContext
import org.maplibre.compose.expressions.ast.compile
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.install
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

class LocationPuckRenderingTest {
  @Test
  fun the_bearing_sector_draws_alike_on_both_engines() = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(
        BaseStyle.Json(
          """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"black"}}]}""",
        ),
      )
      fixture.state.setCameraPosition(CameraPosition(center = Position(0.0, 0.0), zoom = 0.0))
      val layer = TestLayer("puck", LocationPuckLayerType)
      fun number(name: String, value: Double) = layer.paint(name, JsonPrimitive(value))
      layer.paint("puck-position", JsonArray(listOf(JsonPrimitive(0.0), JsonPrimitive(0.0))))
      layer.paint("puck-bearing-visible", JsonPrimitive(true))
      // Only the sector draws: the puck and the arrow have no size.
      number("puck-radius", 0.0)
      number("puck-border-width", 0.0)
      number("puck-bearing-radius", 0.0)
      number("puck-bearing", 0.0)
      number("puck-bearing-accuracy", 15.0)
      number("puck-bearing-accuracy-radius", 80.0)
      layer.paint(
        "puck-bearing-accuracy-color",
        const(Color.Red).compile(ExpressionContext.None).asLayerProperty(),
      )
      layer.paintTransition("puck-bearing", TransitionOptions(Duration.ZERO))
      layer.paintTransition("puck-bearing-accuracy", TransitionOptions(Duration.ZERO))
      val handle = checkNotNull(fixture.style).install(layer)
      fun update() = checkNotNull(fixture.style).run { handle.update(layer.definition()) }

      fixture.pumpUntil("a north-pointing sector") { fixture.readPixel(256, 236).red > 150 }
      val near = fixture.readPixel(256, 236)
      val far = fixture.readPixel(256, 196)
      assertTrue(near.red > far.red && far.red > 15, "the sector fades outward: $near, $far")
      assertTrue(fixture.readPixel(276, 216).red < 5, "15 is a half-angle, not a full circle")
      assertTrue(fixture.readPixel(256, 276).red < 5, "nothing behind the bearing")
      assertTrue(
        fixture.state.queryRenderedFeatures(DpOffset(256.dp, 236.dp), setOf("puck")).isEmpty(),
        "sector pixels are not hit targets",
      )

      number("puck-bearing", 90.0)
      update()
      fixture.pumpUntil("an east-pointing sector") { fixture.readPixel(276, 256).red > 150 }
      assertTrue(fixture.readPixel(256, 236).red < 5)

      number("puck-bearing-accuracy", 180.0)
      update()
      fixture.pumpUntil("a full circle") { fixture.readPixel(236, 256).red > 150 }

      number("puck-bearing-accuracy-radius", 0.0)
      update()
      fixture.pumpUntil("a zero radius to hide the sector") {
        fixture.readPixel(276, 256).red < 5
      }
      assertTrue(fixture.errors.isEmpty(), fixture.errors.toString())
    }
  }
}
