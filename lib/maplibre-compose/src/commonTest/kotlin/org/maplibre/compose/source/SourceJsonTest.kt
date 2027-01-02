package org.maplibre.compose.source

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.source.internal.putGeoJsonOptions
import org.maplibre.compose.source.internal.putTileSetOptions
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

class SourceJsonTest {

  private fun Source.installedJson(): JsonObject = assertIs<SourceDefinition.Json>(definition).value

  @Test
  fun tiled_source_urls_preserve_their_type_and_do_not_add_inline_tiles() {
    val uri = "https://example.invalid/tiles.json"
    for ((source, type) in
      listOf(
        VectorTileSource("vector", uri = uri) to "vector",
        RasterTileSource("raster", uri = uri) to "raster",
        RasterDemTileSource("dem", uri = uri) to "raster-dem",
      )) {
      val json = source.installedJson()
      assertEquals(JsonPrimitive(type), json["type"])
      assertEquals(JsonPrimitive(uri), json["url"])
      assertNull(json["tiles"])
    }
  }

  @Test
  fun a_tile_set_writes_the_shared_tile_json_fields() {
    val json = buildJsonObject {
      putTileSetOptions(
        TileSetOptions {
          minZoom = 3
          maxZoom = 14
          scheme = TileScheme.Tms
          boundingBox = BoundingBox(Position(-10.0, -20.0), Position(30.0, 40.0))
          attributionHtml = "© someone"
        },
      )
    }

    assertEquals(3, json["minzoom"]?.jsonPrimitive?.content?.toInt())
    assertEquals(14, json["maxzoom"]?.jsonPrimitive?.content?.toInt())
    assertEquals("tms", json["scheme"]?.jsonPrimitive?.content)
    assertEquals("© someone", json["attribution"]?.jsonPrimitive?.content)
    assertEquals(
      listOf(-10.0, -20.0, 30.0, 40.0),
      (json["bounds"] as JsonArray).map { it.jsonPrimitive.content.toDouble() },
      "bounds are west, south, east, north",
    )
  }

  @Test
  fun a_tile_set_omits_what_it_was_not_given() {
    val json = buildJsonObject { putTileSetOptions(TileSetOptions.Standard) }

    assertEquals("xyz", json["scheme"]?.jsonPrimitive?.content, "the spec's default scheme")
    assertNull(json["bounds"], "no bounding box means no bounds key")
    assertNull(json["attribution"], "no attribution means no attribution key")
  }

  @Test
  fun a_raster_source_writes_its_own_keys_and_its_tile_set_s() {
    val json =
      RasterTileSource(
          id = "tiles",
          tiles = listOf("https://example.invalid/{z}/{x}/{y}.png"),
          tileSize = 512,
        ) {
          minZoom = 2
          maxZoom = 12
          scheme = TileScheme.Tms
          boundingBox = BoundingBox(Position(-10.0, -20.0), Position(30.0, 40.0))
          attributionHtml = "© someone"
        }
        .installedJson()

    assertEquals(
      setOf("type", "tiles", "tileSize", "minzoom", "maxzoom", "scheme", "bounds", "attribution"),
      json.keys,
    )
    assertEquals("raster", json["type"]?.jsonPrimitive?.content)
    assertEquals(
      listOf("https://example.invalid/{z}/{x}/{y}.png"),
      (json["tiles"] as JsonArray).map { it.jsonPrimitive.content },
    )
    assertEquals("512", json["tileSize"]?.jsonPrimitive?.content, "tileSize, not tilesize")
  }

  @Test
  fun geojson_options_stay_inside_the_style_spec() {
    val json = buildJsonObject { putGeoJsonOptions(GeoJsonOptions.Standard) }

    // The spec has no minzoom or synchronousUpdate on a GeoJSON source: StyleBinding adds those
    // MapLibre Native JSON extensions when installing the source.
    assertFalse("minzoom" in json, "minzoom is not a style-spec key on a GeoJSON source")
    assertFalse("synchronousTiling" in json, "synchronousTiling is a MapLibre Native extension")
    assertFalse("synchronousUpdate" in json, "synchronousUpdate is a MapLibre Native extension")
    assertFalse("heightMode" in json, "the spec's default height mode")
  }

  @OptIn(ExperimentalMaplibreComposeApi::class)
  @Test
  fun geojson_height_mode_is_written_when_set() {
    val options = GeoJsonOptions { heightMode = GeoJsonHeightMode.Ground }
    val json = buildJsonObject { putGeoJsonOptions(options) }
    assertEquals("ground", json["heightMode"]?.jsonPrimitive?.content)
    assertEquals(GeoJsonHeightMode.Ground, GeoJsonOptions(options) { maxZoom = 4 }.heightMode)
  }

  @Test
  fun geojson_cluster_max_zoom_follows_max_zoom_unless_set() {
    val options = GeoJsonOptions { maxZoom = 12 }
    assertEquals(11, options.clusterMaxZoom)
    assertEquals(9, GeoJsonOptions(from = options) { maxZoom = 10 }.clusterMaxZoom)
    val explicit = GeoJsonOptions {
      clusterMaxZoom = 7
      maxZoom = 12
    }
    assertEquals(7, explicit.clusterMaxZoom)
    assertEquals(7, GeoJsonOptions(from = explicit) { maxZoom = 10 }.clusterMaxZoom)

    val state = mutableStateOf(options)
    state.value = GeoJsonOptions(from = options) { clusterMaxZoom = options.clusterMaxZoom }
    assertEquals(11, GeoJsonOptions(from = state.value) { maxZoom = 10 }.clusterMaxZoom)
  }

  @Test
  fun geojson_cluster_properties_are_written_operator_first() {
    val json = buildJsonObject {
      putGeoJsonOptions(
        GeoJsonOptions {
          cluster = true
          clusterProperties =
            mapOf(
              "total" to
                GeoJsonOptions.ClusterPropertyAggregator(
                  mapper = org.maplibre.compose.expression.dsl.const(1),
                  reducer = org.maplibre.compose.expression.dsl.const(2),
                ),
            )
        },
      )
    }

    val pair = (json["clusterProperties"] as kotlinx.serialization.json.JsonObject)["total"]
    // By value rather than by text: a whole number renders as `2.0` on the JVM and `2` in
    // JavaScript.
    val values = (pair as JsonArray).map { it.jsonPrimitive.content.toDouble() }
    assertEquals(
      listOf(2.0, 1.0),
      values,
      "the style spec's pair is [operator, map expression], so the reducer comes first",
    )
    assertEquals(JsonPrimitive(true), json["cluster"])
  }

  @Test
  fun vector_source_writes_encoding_sparse_promote_id_and_volatile() {
    val byProperty =
      VectorTileSource(
          id = "roads",
          tiles = listOf("https://example.invalid/{z}/{x}/{y}.mlt"),
          encoding = VectorTileEncoding.Mlt,
          sparse = true,
          promoteId = PromoteId.Property("osm_id"),
        ) {
          volatile = true
        }
        .installedJson()

    assertEquals(JsonPrimitive("mlt"), byProperty["encoding"])
    assertEquals(JsonPrimitive(true), byProperty["sparse"])
    assertEquals(JsonPrimitive("osm_id"), byProperty["promoteId"])
    assertEquals(JsonPrimitive(true), byProperty["volatile"])

    val byLayer =
      VectorTileSource(
          id = "basemap",
          uri = "https://example.invalid/tiles.json",
          sparse = false,
          promoteId = PromoteId.BySourceLayer(mapOf("roads" to "road_id", "places" to "place_id")),
          volatile = true,
        )
        .installedJson()

    assertEquals(JsonPrimitive(false), byLayer["sparse"])
    assertNull(
      VectorTileSource("inherit-sparse", uri = "https://example.invalid/t.json")
        .installedJson()["sparse"],
    )
    assertEquals(
      kotlinx.serialization.json.JsonObject(
        mapOf("roads" to JsonPrimitive("road_id"), "places" to JsonPrimitive("place_id")),
      ),
      byLayer["promoteId"],
    )
    assertEquals(JsonPrimitive(true), byLayer["volatile"])
  }

  @Test
  fun raster_and_dem_sources_write_volatile_and_uri_dem_encoding() {
    val defaultRaster =
      RasterTileSource("r1", uri = "https://example.invalid/r.json").installedJson()
    assertNull(defaultRaster["volatile"])

    val volatileRaster =
      RasterTileSource("r2", uri = "https://example.invalid/r.json", volatile = true)
        .installedJson()
    assertEquals(JsonPrimitive(true), volatileRaster["volatile"])

    val inheritedDem =
      RasterDemTileSource("dem-default", uri = "https://example.invalid/d.json").installedJson()
    assertNull(inheritedDem["encoding"])

    val terrariumDem =
      RasterDemTileSource(
          id = "dem-terrarium",
          uri = "https://example.invalid/d.json",
          encoding = RasterDemEncoding.Terrarium,
        )
        .installedJson()
    assertEquals(JsonPrimitive("terrarium"), terrariumDem["encoding"])

    val customDem =
      RasterDemTileSource(
          id = "dem-custom",
          uri = "https://example.invalid/d.json",
          encoding = RasterDemEncoding.Custom,
          redFactor = 2f,
          greenFactor = 3f,
          blueFactor = 4f,
          baseShift = 10f,
        )
        .installedJson()
    assertEquals(JsonPrimitive("custom"), customDem["encoding"])
    assertEquals(2.0, customDem["redFactor"]!!.jsonPrimitive.content.toDouble())
    assertEquals(10.0, customDem["baseShift"]!!.jsonPrimitive.content.toDouble())

    val volatileDem =
      RasterDemTileSource(
          id = "dem",
          tiles = listOf("https://example.invalid/{z}/{x}/{y}.png"),
        ) {
          volatile = true
        }
        .installedJson()
    assertEquals(JsonPrimitive(true), volatileDem["volatile"])
  }

  @Test
  fun geojson_options_write_filter_generate_id_and_promote_id() {
    val json = buildJsonObject {
      putGeoJsonOptions(
        GeoJsonOptions {
          filter =
            org.maplibre.compose.expression.dsl.Feature["active"].cast<
              org.maplibre.compose.expression.value.BooleanValue,
            >()
          generateId = true
          promoteId = "external_id"
        },
      )
    }

    assertEquals(
      kotlinx.serialization.json.Json.parseToJsonElement("""["get","active"]"""),
      json["filter"],
    )
    assertEquals(JsonPrimitive(true), json["generateId"])
    assertEquals(JsonPrimitive("external_id"), json["promoteId"])

    val omitted = buildJsonObject {
      putGeoJsonOptions(GeoJsonOptions { filter = org.maplibre.compose.expression.dsl.const(true) })
    }
    assertNull(omitted["filter"])
  }
}
