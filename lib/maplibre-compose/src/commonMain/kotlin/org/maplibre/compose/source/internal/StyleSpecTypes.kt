package org.maplibre.compose.source.internal

import org.maplibre.nativeffi.StyleRasterDemEncoding as FfiRasterDemEncoding
import org.maplibre.nativeffi.StyleSourceType as SourceType
import org.maplibre.nativeffi.StyleVectorTileEncoding as VectorTileEncoding

/**
 * The style spec name, or null for custom-vector or unknown source types. [SourceType.toString]
 * returns the generated FFI representation, such as `StyleSourceType(rawValue=1)`, instead of the
 * style spec name.
 */
internal fun SourceType.toStyleSpecType(): String? =
  when (this) {
    SourceType.VECTOR -> "vector"
    SourceType.RASTER -> "raster"
    SourceType.RASTER_DEM -> "raster-dem"
    SourceType.GEO_JSON -> "geojson"
    SourceType.IMAGE -> "image"
    SourceType.VIDEO -> "video"
    else -> null
  }

internal fun VectorTileEncoding.toStyleSpecEncoding(): String? =
  when (this) {
    VectorTileEncoding.MVT -> "mvt"
    VectorTileEncoding.MLT -> "mlt"
    else -> null
  }

internal fun FfiRasterDemEncoding.toStyleSpecEncoding(): String? =
  when (this) {
    FfiRasterDemEncoding.MAPBOX -> "mapbox"
    FfiRasterDemEncoding.TERRARIUM -> "terrarium"
    else -> null
  }
