package org.maplibre.compose.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.style.internal.SourceDefinition

/** A raster DEM source writes the style-spec JSON that MapLibre receives. */
class RasterDemTileSourceJsonTest {

  @Test
  fun the_definition_keeps_the_scheme_and_encoding_it_was_given() {
    val json =
      RasterDemTileSource(
          id = "dem",
          tiles = listOf(TileTemplate),
          encoding = RasterDemEncoding.Custom,
          redFactor = 2f,
        ) {
          scheme = TileScheme.Tms
        }
        .installedJson()

    assertEquals("tms", json["scheme"]?.jsonPrimitive?.content)
    assertEquals("custom", json["encoding"]?.jsonPrimitive?.content)
    assertEquals(2f, json["redFactor"]?.jsonPrimitive?.content?.toFloat())
  }

  @Test
  fun the_engine_receives_the_custom_factors() {
    val source =
      RasterDemTileSource(
        id = "dem",
        tiles = listOf(TileTemplate),
        encoding = RasterDemEncoding.Custom,
        redFactor = 2f,
        baseShift = 3f,
      )

    val json = source.installedJson()
    assertEquals("custom", json["encoding"]?.jsonPrimitive?.content)
    assertEquals(2f, json["redFactor"]?.jsonPrimitive?.content?.toFloat())
    assertEquals(3f, json["baseShift"]?.jsonPrimitive?.content?.toFloat())
  }

  @Test
  fun a_named_encoding_ignores_the_custom_factors() {
    val json =
      RasterDemTileSource(
          id = "dem",
          tiles = listOf(TileTemplate),
          encoding = RasterDemEncoding.Terrarium,
          redFactor = 2f,
        )
        .installedJson()

    assertEquals("terrarium", json["encoding"]?.jsonPrimitive?.content)
    assertFalse("redFactor" in json)
  }

  @Test
  fun a_definition_keeps_the_tiles_present_when_it_was_created() {
    val tiles = mutableListOf(TileTemplate)
    val definition = RasterDemTileSource(id = "dem", tiles = tiles).definition
    tiles[0] = "https://changed.invalid/{z}/{x}/{y}.png"

    val installedTile =
      assertIs<SourceDefinition.Json>(definition)
        .value["tiles"]
        ?.jsonArray
        ?.single()
        ?.jsonPrimitive
        ?.content
    assertEquals(TileTemplate, installedTile)
  }

  @Test
  fun a_tile_json_source_carries_neither_key() {
    val source = RasterDemTileSource(id = "dem", uri = "https://example.invalid/tiles.json")

    val json = source.installedJson()
    assertFalse("scheme" in json)
    assertFalse("encoding" in json)
  }

  /** The source object that installing this source sends to the engine. */
  private fun RasterDemTileSource.installedJson(): JsonObject =
    assertIs<SourceDefinition.Json>(definition).value

  private companion object {
    /** Unresolvable on purpose: tests must not reach the network. */
    const val TileTemplate = "https://example.invalid/{z}/{x}/{y}.png"
  }
}
