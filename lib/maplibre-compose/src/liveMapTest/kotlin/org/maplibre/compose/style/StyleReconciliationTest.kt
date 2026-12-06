package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.map.FakeImageBitmap
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.internal.StyleImageDefinition
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.testing.MapFixture
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.readLayerIds
import org.maplibre.compose.testing.runMapTest

/** How the map applies successive style revisions to the loaded style. */
class StyleReconciliationTest {
  @Test
  fun a_live_property_change_keeps_the_layer_and_a_construction_change_replaces_it():
    MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(EmptyStyle)
      val source = emptyGeoJson("points")
      val layer = TestLayer("dots", "circle", source)
      fixture.apply(revision(layer, sources = listOf(source)))
      val handle = assertNotNull(fixture.state.style.layers["dots"])

      layer.paint("circle-opacity", JsonPrimitive(0.5))
      fixture.apply(revision(layer, sources = listOf(source)))
      assertSame(handle, fixture.state.style.layers["dots"])
      assertEquals(0.5, handle.getProperty("circle-opacity")?.jsonPrimitive?.double)

      fixture.apply(revision(TestLayer("dots", "heatmap", source), sources = listOf(source)))
      val replaced = assertNotNull(fixture.state.style.layers["dots"])
      assertNotSame(handle, replaced)
      assertEquals("heatmap", replaced.type)
      assertNull(handle.getProperty("circle-opacity"), "the replaced layer's handle expired")
      assertEquals(listOf("dots"), fixture.readLayerIds())
    }
  }

  @Test
  fun a_layer_over_an_undeclared_source_installs_once_the_source_is_declared(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val source = emptyGeoJson("late")
        val layer = TestLayer("over-late", "circle", source)

        captureWarnings { fixture.apply(revision(layer)) }
        assertNull(fixture.state.style.layers["over-late"])
        assertTrue(fixture.readLayerIds().isEmpty())

        fixture.apply(revision(layer, sources = listOf(source)))
        assertNotNull(fixture.state.style.layers["over-late"])
        assertEquals(listOf("over-late"), fixture.readLayerIds())
      }
    }

  @Test
  fun a_composed_layer_with_a_base_layer_id_leaves_the_base_layer_in_place(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(
          BaseStyle.Json(
            """{"version":8,"sources":{},"layers":[{"id":"base","type":"background"}]}""",
          ),
        )
        val source = emptyGeoJson("points")

        captureWarnings {
          fixture.apply(revision(TestLayer("base", "circle", source), sources = listOf(source)))
        }

        assertEquals(listOf("base"), fixture.readLayerIds())
        assertEquals(
          listOf("background"),
          assertNotNull(fixture.style).layerSummaries().map { it.type },
        )
        assertEquals("background", fixture.state.style.layers["base"]?.type)
      }
    }

  @Test
  fun a_changed_style_image_is_replaced_in_place_and_a_dropped_image_is_removed(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val binding = assertNotNull(fixture.style)

        fixture.apply(imageRevision(icon(width = 1)))
        assertEquals(1u, binding.mapForTest.getStyleImage("icon").await()?.width)

        fixture.apply(imageRevision(icon(width = 2)))
        assertEquals(2u, binding.mapForTest.getStyleImage("icon").await()?.width)

        fixture.apply(imageRevision())
        assertFalse(binding.imageExists("icon"))
      }
    }

  private suspend fun MapFixture.apply(revision: StyleSnapshot) {
    state.styleAuthority.applyStyleRevision(session, assertNotNull(style), revision)
  }

  private fun emptyGeoJson(id: String) =
    GeoJsonSource(id, GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""))

  private fun revision(vararg layers: TestLayer, sources: List<GeoJsonSource> = emptyList()) =
    StyleSnapshot(
      sources = sources.map { it.definition() },
      layers = layers.map { StyleSnapshot.Layer(it.definition(), Anchor.Top, null, null) },
      images = emptyList(),
    )

  private fun icon(width: Int) =
    StyleImageDefinition("icon", PreparedImage.fromBitmap(FakeImageBitmap(width, 1)), false, null)

  private fun imageRevision(vararg images: StyleImageDefinition) =
    StyleSnapshot(sources = emptyList(), layers = emptyList(), images = images.toList())

  private companion object {
    val EmptyStyle = BaseStyle.Json("""{"version":8,"sources":{},"layers":[]}""")
  }
}
