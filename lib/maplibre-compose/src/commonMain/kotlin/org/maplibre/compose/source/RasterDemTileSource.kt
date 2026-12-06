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

/** A map data source of DEM raster images. */
public class RasterDemTileSource : Source {

  private val json: JsonObject

  /**
   * @param id Unique identifier for this source
   * @param uri URI pointing to a JSON file that conforms to the
   *   [TileJSON specification](https://github.com/mapbox/tilejson-spec/)
   * @param tileSize width and height (measured in points) of each tiled image in the raster tile
   *   source. Defaults to 512, the style spec default.
   * @param encoding Overrides how the tiles store elevation, or null to inherit from TileJSON.
   * @param redFactor The number MapLibre multiplies the red channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param greenFactor The number MapLibre multiplies the green channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param blueFactor The number MapLibre multiplies the blue channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param baseShift The number MapLibre subtracts from the sum of the scaled channels when
   *   decoding elevation. Used only with [RasterDemEncoding.Custom]. Defaults to 0.
   * @param volatile Whether tiles from this source should not be stored in persistent cache.
   */
  public constructor(
    id: String,
    uri: String,
    tileSize: Int = 512,
    encoding: RasterDemEncoding? = null,
    redFactor: Float = 1f,
    greenFactor: Float = 1f,
    blueFactor: Float = 1f,
    baseShift: Float = 0f,
    volatile: Boolean = false,
  ) : super(id) {
    json = buildJsonObject {
      put("type", "raster-dem")
      put("url", uri)
      // "tileSize" is one of the few camelCase names in the style spec; "tilesize" is ignored.
      put("tileSize", tileSize)
      encoding?.let { enc ->
        put("encoding", enc.value)
        if (enc == RasterDemEncoding.Custom) {
          put("redFactor", redFactor)
          put("greenFactor", greenFactor)
          put("blueFactor", blueFactor)
          put("baseShift", baseShift)
        }
      }
      if (volatile) put("volatile", true)
    }
  }

  /**
   * @param id Unique identifier for this source
   * @param tiles List of URIs pointing to tile images
   * @param from Initial tile settings. See [TileSetOptions]. [TileSetOptions.scheme] is a vector
   *   and raster key; a raster-dem source has no `scheme` in the style spec, but MapLibre still
   *   honours TMS.
   * @param tileSize width and height (measured in points) of each tiled image in the raster tile
   *   source. Defaults to 512, the style spec default.
   * @param encoding How the tiles store elevation. Defaults to [RasterDemEncoding.Mapbox].
   * @param redFactor The number MapLibre multiplies the red channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param greenFactor The number MapLibre multiplies the green channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param blueFactor The number MapLibre multiplies the blue channel by when decoding elevation.
   *   Used only with [RasterDemEncoding.Custom]. Defaults to 1.
   * @param baseShift The number MapLibre subtracts from the sum of the scaled channels when
   *   decoding elevation. Used only with [RasterDemEncoding.Custom]. Defaults to 0.
   * @param block Edits [from].
   */
  public constructor(
    id: String,
    tiles: List<String>,
    tileSize: Int = 512,
    encoding: RasterDemEncoding = RasterDemEncoding.Mapbox,
    redFactor: Float = 1f,
    greenFactor: Float = 1f,
    blueFactor: Float = 1f,
    baseShift: Float = 0f,
    from: TileSetOptions = TileSetOptions.Standard,
    block: TileSetOptions.Builder.() -> Unit = {},
  ) : super(id) {
    json = buildJsonObject {
      put("type", "raster-dem")
      putJsonArray("tiles") { tiles.forEach { add(it) } }
      put("tileSize", tileSize)
      put("encoding", encoding.value)
      if (encoding == RasterDemEncoding.Custom) {
        put("redFactor", redFactor)
        put("greenFactor", greenFactor)
        put("blueFactor", blueFactor)
        put("baseShift", baseShift)
      }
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

/** Remember a new [RasterDemTileSource] from the given [uri]. */
@Composable
public fun rememberRasterDemTileSource(
  uri: String,
  tileSize: Int = 512,
  encoding: RasterDemEncoding? = null,
  redFactor: Float = 1f,
  greenFactor: Float = 1f,
  blueFactor: Float = 1f,
  baseShift: Float = 0f,
  volatile: Boolean = false,
): RasterDemTileSource =
  key(uri, tileSize, encoding, redFactor, greenFactor, blueFactor, baseShift, volatile) {
    rememberUserSource {
      RasterDemTileSource(
        id = it,
        uri = uri,
        tileSize = tileSize,
        encoding = encoding,
        redFactor = redFactor,
        greenFactor = greenFactor,
        blueFactor = blueFactor,
        baseShift = baseShift,
        volatile = volatile,
      )
    }
  }

/**
 * Remember a new [RasterDemTileSource] from the given [tiles]. The parameters are those of the
 * [RasterDemTileSource] constructor.
 */
@Composable
public fun rememberRasterDemTileSource(
  tiles: List<String>,
  tileSize: Int = 512,
  encoding: RasterDemEncoding = RasterDemEncoding.Mapbox,
  redFactor: Float = 1f,
  greenFactor: Float = 1f,
  blueFactor: Float = 1f,
  baseShift: Float = 0f,
  from: TileSetOptions = TileSetOptions.Standard,
  block: TileSetOptions.Builder.() -> Unit = {},
): RasterDemTileSource {
  val options = TileSetOptions(from, block)
  return key(tiles, options, tileSize, encoding, redFactor, greenFactor, blueFactor, baseShift) {
    rememberUserSource {
      RasterDemTileSource(
        id = it,
        tiles = tiles,
        tileSize = tileSize,
        encoding = encoding,
        redFactor = redFactor,
        greenFactor = greenFactor,
        blueFactor = blueFactor,
        baseShift = baseShift,
        from = options,
      )
    }
  }
}
