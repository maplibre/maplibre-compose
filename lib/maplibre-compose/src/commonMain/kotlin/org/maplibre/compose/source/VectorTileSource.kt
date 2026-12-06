package org.maplibre.compose.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.source.internal.attributionHtmlOrEmpty
import org.maplibre.compose.source.internal.putTileSetOptions
import org.maplibre.compose.source.internal.styleSpecTypeOrNull

/** A map data source of tiled vector data. */
public class VectorTileSource : VectorSource {

  private val json: JsonObject

  /**
   * @param id Unique identifier for this source
   * @param uri URI pointing to a JSON file that conforms to the
   *   [TileJSON specification](https://github.com/mapbox/tilejson-spec/)
   */
  public constructor(id: String, uri: String) : super(id) {
    json = buildJsonObject {
      put("type", "vector")
      put("url", uri)
    }
  }

  /**
   * @param id Unique identifier for this source
   * @param tiles List of URIs pointing to tile images
   * @param from Initial tile settings. See [TileSetOptions]
   * @param block Edits [from].
   */
  public constructor(
    id: String,
    tiles: List<String>,
    from: TileSetOptions = TileSetOptions.Standard,
    block: TileSetOptions.Builder.() -> Unit = {},
  ) : super(id) {
    json = buildJsonObject {
      put("type", "vector")
      putJsonArray("tiles") { tiles.forEach { add(it) } }
      putTileSetOptions(TileSetOptions(from, block))
    }
  }

  internal constructor(id: String, definition: JsonObject) : super(id) {
    json = definition
  }

  override fun toJson(): JsonObject = json

  override val styleSpecType: String?
    get() = json.styleSpecTypeOrNull()

  override val declaredAttributionHtml: String
    get() = json.attributionHtmlOrEmpty()
}

/** Remember a new [VectorTileSource] from the given [uri]. */
@Composable
public fun rememberVectorTileSource(uri: String): VectorTileSource =
  key(uri) { rememberUserSource { VectorTileSource(id = it, uri = uri) } }

/** Remembers a [VectorTileSource] from [tiles], with settings edited from [from]. */
@Composable
public fun rememberVectorTileSource(
  tiles: List<String>,
  from: TileSetOptions = TileSetOptions.Standard,
  block: TileSetOptions.Builder.() -> Unit = {},
): VectorTileSource {
  val options = TileSetOptions(from, block)
  return key(tiles, options) {
    rememberUserSource { VectorTileSource(id = it, tiles = tiles, from = options) }
  }
}
