package org.maplibre.compose.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyNullableBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.source.internal.attributionHtmlOrEmpty
import org.maplibre.compose.source.internal.putPromoteId
import org.maplibre.compose.source.internal.putTileSetOptions
import org.maplibre.compose.source.internal.styleSpecTypeOrNull

/** A map data source of tiled vector data. */
public class VectorTileSource : VectorSource {

  private val json: JsonObject

  /**
   * @param id Unique identifier for this source.
   * @param uri URI pointing to a JSON file that conforms to the
   *   [TileJSON specification](https://github.com/mapbox/tilejson-spec/).
   * @param encoding Overrides the vector tile encoding, or null to use the TileJSON default.
   * @param sparse Overrides whether the tileset is sparse (allowing empty tiles to fall back to
   *   lower zoom levels), or null to inherit from TileJSON.
   * @param promoteId Property promoted to each feature's ID, or null for none.
   * @param volatile Whether tiles from this source should not be stored in persistent cache.
   */
  public constructor(
    id: String,
    uri: String,
    encoding: VectorTileEncoding? = null,
    @IntentionallyNullableBoolean(
      reason = ExemptionReason.API_DESIGN,
      description = "Null inherits the TileJSON sparse flag; false explicitly overrides it.",
    )
    sparse: Boolean? = null,
    promoteId: PromoteId? = null,
    volatile: Boolean = false,
  ) : super(id) {
    json = buildJsonObject {
      put("type", "vector")
      put("url", uri)
      encoding?.let { put("encoding", it.value) }
      sparse?.let { put("sparse", it) }
      promoteId?.let { putPromoteId(it) }
      if (volatile) put("volatile", true)
    }
  }

  /**
   * @param id Unique identifier for this source.
   * @param tiles List of URIs pointing to vector tiles.
   * @param encoding How the vector tiles are encoded. Defaults to [VectorTileEncoding.Mvt].
   * @param sparse Whether the tileset is sparse, allowing empty tiles to fall back to lower zoom
   *   levels.
   * @param promoteId Property promoted to each feature's ID, or null for none.
   * @param from Initial tile settings. See [TileSetOptions].
   * @param block Edits [from].
   */
  public constructor(
    id: String,
    tiles: List<String>,
    encoding: VectorTileEncoding = VectorTileEncoding.Mvt,
    sparse: Boolean = false,
    promoteId: PromoteId? = null,
    from: TileSetOptions = TileSetOptions.Standard,
    block: TileSetOptions.Builder.() -> Unit = {},
  ) : super(id) {
    json = buildJsonObject {
      put("type", "vector")
      putJsonArray("tiles") { tiles.forEach { add(it) } }
      if (encoding != VectorTileEncoding.Mvt) put("encoding", encoding.value)
      if (sparse) put("sparse", true)
      promoteId?.let { putPromoteId(it) }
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
public fun rememberVectorTileSource(
  uri: String,
  encoding: VectorTileEncoding? = null,
  @IntentionallyNullableBoolean(
    reason = ExemptionReason.API_DESIGN,
    description = "Null inherits the TileJSON sparse flag; false explicitly overrides it.",
  )
  sparse: Boolean? = null,
  promoteId: PromoteId? = null,
  volatile: Boolean = false,
): VectorTileSource =
  key(uri, encoding, sparse, promoteId, volatile) {
    rememberUserSource {
      VectorTileSource(
        id = it,
        uri = uri,
        encoding = encoding,
        sparse = sparse,
        promoteId = promoteId,
        volatile = volatile,
      )
    }
  }

/** Remembers a [VectorTileSource] from [tiles], with settings edited from [from]. */
@Composable
public fun rememberVectorTileSource(
  tiles: List<String>,
  encoding: VectorTileEncoding = VectorTileEncoding.Mvt,
  sparse: Boolean = false,
  promoteId: PromoteId? = null,
  from: TileSetOptions = TileSetOptions.Standard,
  block: TileSetOptions.Builder.() -> Unit = {},
): VectorTileSource {
  val options = TileSetOptions(from, block)
  return key(tiles, encoding, sparse, promoteId, options) {
    rememberUserSource {
      VectorTileSource(
        id = it,
        tiles = tiles,
        encoding = encoding,
        sparse = sparse,
        promoteId = promoteId,
        from = options,
      )
    }
  }
}
