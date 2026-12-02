package org.maplibre.compose.layers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.scaledBy
import org.maplibre.compose.style.systemAnimatorDurationScale
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest

class LayerHandlePropertyTest {
  @Test
  fun a_layer_handle_updates_and_reads_a_paint_property(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(Style)
      val handle = assertNotNull(fixture.state.style.layers["background"])

      handle.asMutable!!.setPaintProperty("background-opacity", JsonPrimitive(0.25))

      assertEquals(JsonPrimitive(0.25), handle.getProperty("background-opacity"))
    }
  }

  /**
   * The typed pair folds the engines' two cleared shapes into one answer: MapLibre Native reports
   * nothing for a cleared transition and MapLibre GL JS reports an empty object.
   */
  @Test
  fun a_layer_handle_writes_and_reads_a_typed_paint_transition(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(Style)
      val handle = assertNotNull(fixture.state.style.layers["background"])
      val timing = TransitionOptions(700.milliseconds, 50.milliseconds)

      handle.asMutable!!.setPaintTransition("background-color", timing)

      assertEquals(
        timing.scaledBy(systemAnimatorDurationScale()),
        handle.getPaintTransition("background-color"),
      )

      handle.asMutable!!.setPaintTransition("background-color", null)

      assertNull(handle.getPaintTransition("background-color"))
    }
  }

  /** A posted write returns before the engine sees it, so its rejection arrives as a warning. */
  @Test
  fun a_rejected_layer_property_is_logged_and_keeps_the_previous_value(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(Style)
        val handle = assertNotNull(fixture.state.style.layers["background"])
        handle.asMutable!!.setPaintProperty("background-opacity", JsonPrimitive(0.25))

        captureWarnings { warnings ->
          handle.asMutable!!.setPaintProperty("background-opacity", JsonPrimitive("opaque"))

          // The ordered read observes the rejected write; native logging can arrive separately.
          assertEquals(JsonPrimitive(0.25), handle.getProperty("background-opacity"))
          fixture.pumpUntil("the property rejection warning") { warnings.isNotEmpty() }
          assertTrue(warnings.isNotEmpty(), "Expected a rejection warning, got $warnings")
        }
      }
    }

  @Test
  fun root_properties_are_readable_and_rejected_writes_are_logged(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(Style)
      val handle = assertNotNull(fixture.state.style.layers["background"])
      val circle = assertNotNull(fixture.state.style.layers["points"])

      assertEquals("background", handle.type)
      assertNull(handle.source)
      assertNull(handle.sourceLayer)
      assertEquals("circle", circle.type)
      assertEquals("points-source", circle.source)
      assertEquals("points-layer", circle.sourceLayer)
      assertEquals(JsonPrimitive("background"), handle.getProperty("id"))
      assertEquals(JsonPrimitive("background"), handle.getProperty("type"))
      assertEquals(2.0, handle.getProperty("minzoom")?.jsonPrimitive?.double)
      assertEquals(JsonPrimitive("points-source"), circle.getProperty("source"))
      assertEquals(JsonPrimitive("points-layer"), circle.getProperty("source-layer"))
      handle.asMutable!!.setRootProperty("minzoom", JsonPrimitive(3.0))
      assertEquals(3.0, handle.getProperty("minzoom")?.jsonPrimitive?.double)

      captureWarnings { warnings ->
        handle.asMutable!!.setRootProperty("minzoom", JsonPrimitive("4"))
        assertEquals(3.0, handle.getProperty("minzoom")?.jsonPrimitive?.double)
        fixture.pumpUntil("the root property rejection warning") { warnings.isNotEmpty() }
        assertEquals(1, warnings.size, "Warnings: $warnings")
      }
      assertFailsWith<IllegalArgumentException> {
        circle.asMutable!!.setRootProperty("source-layer", JsonPrimitive("replacement"))
      }
      assertFailsWith<IllegalArgumentException> {
        circle.asMutable!!.setRootProperty("source", JsonPrimitive("x"))
      }
      assertEquals("points-layer", circle.sourceLayer)
      assertEquals(JsonPrimitive("points-layer"), circle.getProperty("source-layer"))
    }
  }

  private companion object {
    // The circle layer is hidden so no frame loads a tile from the empty tileset; MapLibre Native
    // reports that load as a render error, which would reach the captured warnings.
    val Style =
      BaseStyle.Json(
        """{"version":8,"sources":{"points-source":{"type":"vector","tiles":[]}},"layers":[{"id":"background","type":"background","minzoom":2},{"id":"points","type":"circle","source":"points-source","source-layer":"points-layer","layout":{"visibility":"none"}}]}""",
      )
  }
}
