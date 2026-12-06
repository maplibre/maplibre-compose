package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest

/** The style API's handles and commands across style changes, misuse, and close. */
class MapStyleStateContractTest {
  @Test
  fun style_commands_do_nothing_before_the_style_is_ready(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      assertNull(fixture.state.style.sources.add(emptyGeoJson("early")))
      assertNull(fixture.state.style.sources["early"])

      fixture.loadStyle(BackgroundStyle)
      assertNull(fixture.state.style.sources["early"])
      assertNotNull(fixture.state.style.sources.add(emptyGeoJson("ready")))
    }
  }

  @Test
  fun a_layer_handle_expires_when_its_base_style_is_replaced(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BackgroundStyle)
      val handle = assertNotNull(fixture.state.style.layers["background"])
      val mutable = assertNotNull(handle.asMutable)
      mutable.setPaintProperty("background-opacity", JsonPrimitive(0.5))
      assertEquals(0.5, handle.getProperty("background-opacity")?.jsonPrimitive?.double)

      fixture.loadStyle(ReplacementStyle)

      assertNull(handle.getProperty("background-opacity"), "an expired handle reads nothing")
      assertNull(handle.asMutable)
      mutable.setPaintProperty("background-opacity", JsonPrimitive(0.25))
      val replacement = assertNotNull(fixture.state.style.layers["background"])
      assertNull(replacement.getProperty("background-opacity"), "the stale write was dropped")
    }
  }

  @Test
  fun style_api_misuse_throws_standard_exceptions(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BackgroundStyle)
      val layer = assertNotNull(fixture.state.style.layers["background"]?.asMutable)

      val fixed =
        assertFailsWith<IllegalArgumentException> {
          layer.setRootProperty("source", JsonPrimitive("other"))
        }
      assertEquals(
        "'source' is fixed for the generation of background layer 'background'",
        fixed.message,
      )
      val duplicate =
        assertFailsWith<IllegalStateException> {
          fixture.state.style.sources.add(emptyGeoJson("added"))
          fixture.state.style.sources.add(emptyGeoJson("added"))
        }
      assertEquals("Source ID 'added' already exists in style", duplicate.message)
    }
  }

  @Test
  fun a_closed_state_rejects_style_calls(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BackgroundStyle)
      val style = fixture.state.style
      val layer = assertNotNull(style.layers["background"])

      fixture.closeSession()

      assertEquals(
        "The map state is closed",
        assertFailsWith<IllegalStateException> { layer.asMutable }.message,
      )
      assertFailsWith<IllegalStateException> { style.sources.add(emptyGeoJson("late")) }
      assertFailsWith<IllegalStateException> { style.images.remove("icon") }
      assertFailsWith<IllegalStateException> { style.transition.set(TransitionOptions()) }
      assertFailsWith<IllegalStateException> { style.transition.get() }
    }
  }

  private fun emptyGeoJson(id: String) =
    GeoJsonSource(id, GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""))

  private companion object {
    val BackgroundStyle =
      BaseStyle.Json(
        """{"version":8,"sources":{},"layers":[{"id":"background","type":"background"}]}""",
      )

    val ReplacementStyle =
      BaseStyle.Json(
        """{"version":8,"name":"replacement","sources":{},"layers":[{"id":"background","type":"background"}]}""",
      )
  }
}
