package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.map.FakeImageBitmap
import org.maplibre.compose.source.CustomGeometrySource
import org.maplibre.compose.source.CustomGeometrySourceHandle
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.GeometryTileProvider
import org.maplibre.compose.source.ImageSource
import org.maplibre.compose.source.ImageSourceHandle
import org.maplibre.compose.source.PositionQuad
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.internal.StyleImageDefinition
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.testing.MapFixture
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.readLayerIds
import org.maplibre.compose.testing.readSourceIds
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Position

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

  @Test
  fun reordering_layers_without_definition_changes_updates_published_layer_order(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val first = TestLayer("first", "background")
        val second = TestLayer("second", "background")

        fixture.apply(revision(first, second))
        assertEquals(listOf("first", "second"), fixture.state.style.layers.map { it.id })

        fixture.apply(revision(second, first))
        assertEquals(listOf("second", "first"), fixture.state.style.layers.map { it.id })
        assertEquals(listOf("second", "first"), fixture.readLayerIds())
      }
    }

  @Test
  fun rejection_recovery_does_not_publish_raw_map_handle_sources(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(EmptyStyle)
      val binding = assertNotNull(fixture.style)
      binding.mapForTest
        .addStyleSourceJson(
          "raw",
          """{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}""",
        )
        .await()

      captureWarnings {
        fixture.apply(revision(TestLayer("invalid", "unknown", emptyGeoJson("missing"))))
      }

      assertNull(fixture.state.style.sources["raw"])
      assertTrue("raw" in fixture.readSourceIds())
    }
  }

  @Test
  fun rejection_recovery_preserves_imperative_custom_source_handle_type(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val custom =
          CustomGeometrySource(
            id = "custom",
            provider = GeometryTileProvider { FeatureCollection<Geometry, JsonObject?>() },
          )
        assertNotNull(fixture.state.style.sources.add(custom))
        assertIs<CustomGeometrySourceHandle>(fixture.state.style.sources["custom"])

        captureWarnings {
          fixture.apply(revision(TestLayer("invalid", "unknown", emptyGeoJson("missing"))))
        }

        assertIs<CustomGeometrySourceHandle>(fixture.state.style.sources["custom"])
      }
    }

  @Test
  fun refused_composed_source_removal_hides_raw_layer_and_stops_after_one_pass(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val binding = assertNotNull(fixture.style)
        val kept = emptyGeoJson("kept")
        fixture.apply(revision(sources = listOf(kept)))
        binding.mapForTest
          .addStyleLayerJson("""{"id":"raw-layer","type":"circle","source":"kept"}""", "")
          .await()

        captureWarnings { warnings ->
          fixture.apply(revision())
          val removalWarnings = warnings.count { "Source 'kept' was not removed" in it }
          assertEquals(1, removalWarnings, "warnings: $warnings")
        }

        assertNotNull(fixture.state.style.sources["kept"])
        assertNull(fixture.state.style.layers["raw-layer"])
        assertTrue("raw-layer" in fixture.readLayerIds())
      }
    }

  @Test
  fun blocked_source_replacement_stops_after_one_pass_and_recovers_once_unblocked(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(EmptyStyle)
        val binding = assertNotNull(fixture.style)
        val original = emptyGeoJson("shared")
        fixture.apply(revision(sources = listOf(original)))
        binding.mapForTest
          .addStyleLayerJson("""{"id":"raw-layer","type":"circle","source":"shared"}""", "")
          .await()

        val replacement =
          ImageSource(
            id = "shared",
            position =
              PositionQuad(
                topLeft = Position(0.0, 1.0),
                topRight = Position(1.0, 1.0),
                bottomRight = Position(1.0, 0.0),
                bottomLeft = Position(0.0, 0.0),
              ),
            uri = "https://example.invalid/replacement.png",
          )
        val rasterLayer = TestLayer("raster-over-shared", "raster", replacement)
        val replacementRevision = revision(rasterLayer, sources = listOf(replacement))

        captureWarnings { warnings ->
          fixture.apply(replacementRevision)
          val removalWarnings = warnings.count { "Source 'shared' was not removed" in it }
          assertEquals(1, removalWarnings, "warnings: $warnings")
        }
        assertNull(fixture.state.style.layers["raster-over-shared"])

        binding.mapForTest.removeStyleLayer("raw-layer").await()
        fixture.apply(replacementRevision)

        assertIs<ImageSourceHandle>(fixture.state.style.sources["shared"])
        assertNotNull(fixture.state.style.layers["raster-over-shared"])
      }
    }

  private suspend fun MapFixture.apply(revision: StyleSnapshot) {
    state.styleAuthority.applyStyleRevision(session, assertNotNull(style), revision)
  }

  private fun emptyGeoJson(id: String) =
    GeoJsonSource(id, GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""))

  private fun revision(vararg layers: TestLayer, sources: List<Source> = emptyList()) =
    StyleSnapshot(
      sources = sources.map { it.definition },
      layers = layers.map { StyleSnapshot.Layer(it.definition(), Anchor.Top) },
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
