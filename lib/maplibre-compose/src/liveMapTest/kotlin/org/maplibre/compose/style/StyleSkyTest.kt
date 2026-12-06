package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest

class StyleSkyTest {
  @Test
  fun a_sky_write_replaces_every_property_and_a_null_write_removes_the_sky(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val sky = fixture.state.style.sky
        assertNull(sky.getProperty("sky-color"))

        sky.set(
          Sky {
            skyColor = null
            atmosphereBlend = const(0.25f)
          },
        )
        assertEquals(JsonPrimitive(0.25), sky.getProperty("atmosphere-blend"))
        assertNull(sky.getProperty("sky-color"))

        sky.set(Sky.Standard)
        assertNotNull(sky.getProperty("sky-color"))
        // MapLibre Native stores the blend as a 32-bit float and reads it back widened.
        assertEquals(
          0.8,
          assertNotNull(sky.getProperty("atmosphere-blend")).jsonPrimitive.double,
          1e-6,
        )

        sky.set(null)
        assertNull(sky.getProperty("sky-color"))
        assertNull(sky.getProperty("atmosphere-blend"))
      }
    }

  @Test
  fun a_declared_sky_reads_back(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(SkyStyle)
      assertEquals(JsonPrimitive(0.5), fixture.state.style.sky.getProperty("atmosphere-blend"))
    }
  }

  private companion object {
    val EmptyStyle = BaseStyle.Json("""{"version":8,"sources":{},"layers":[]}""")
    val SkyStyle =
      BaseStyle.Json("""{"version":8,"sky":{"atmosphere-blend":0.5},"sources":{},"layers":[]}""")
  }
}
