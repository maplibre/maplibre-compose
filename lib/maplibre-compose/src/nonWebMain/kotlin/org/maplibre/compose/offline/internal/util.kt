package org.maplibre.compose.offline.internal

import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.toBoundingBox
import org.maplibre.compose.map.internal.toLatLngBounds
import org.maplibre.compose.offline.DownloadProgress
import org.maplibre.compose.offline.DownloadStatus
import org.maplibre.compose.offline.OfflinePackDefinition
import org.maplibre.compose.offline.UnrecognizedDownloadStatus
import org.maplibre.compose.offline.UnspecifiedOfflinePackDefinition
import org.maplibre.nativeffi.OfflineRegionDefinition as FfiRegionDefinition
import org.maplibre.nativeffi.OfflineRegionDefinitionShape
import org.maplibre.nativeffi.OfflineRegionDownloadState
import org.maplibre.nativeffi.OfflineRegionStatus
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.GeometryCollection
import org.maplibre.spatialk.geojson.toJson

/**
 * Whether downloaded packs include CJK glyphs. The library's maps leave `localIdeographsEnabled`
 * unset, so the engine draws ideographs from the device's fonts first and from the style's glyphs
 * for characters that no device font has. Android below API 29 gives the engine no device fonts, so
 * the glyphs have to come down with the pack.
 */
private const val IncludeIdeographs = true

internal fun OfflinePackDefinition.toFfiRegionDefinition(): FfiRegionDefinition =
  when (this) {
    is OfflinePackDefinition.TilePyramid ->
      FfiRegionDefinition(
        styleUrl = styleUrl,
        minZoom = minZoom,
        maxZoom = maxZoom ?: Double.POSITIVE_INFINITY,
        pixelRatio = pixelRatio,
        includeIdeographs = IncludeIdeographs,
        shape = OfflineRegionDefinitionShape.Bounds(bounds.toLatLngBounds()),
      )
    is OfflinePackDefinition.Shape ->
      FfiRegionDefinition(
        styleUrl = styleUrl,
        minZoom = minZoom,
        maxZoom = maxZoom ?: Double.POSITIVE_INFINITY,
        pixelRatio = pixelRatio,
        includeIdeographs = IncludeIdeographs,
        shape = OfflineRegionDefinitionShape.Geometry(shape.toJson()),
      )
    is UnspecifiedOfflinePackDefinition ->
      error("UnspecifiedOfflinePackDefinition has no instances")
  }

/**
 * The common representation of a region MapLibre already has in its database, or null when the FFI
 * reports its shape as `Unknown`.
 */
internal fun FfiRegionDefinition.toOfflinePackDefinition(): OfflinePackDefinition? =
  when (val definitionShape = shape) {
    is OfflineRegionDefinitionShape.Bounds ->
      OfflinePackDefinition.TilePyramid(
        styleUrl = styleUrl,
        bounds = definitionShape.value.toBoundingBox(),
        pixelRatio = pixelRatio,
        minZoom = minZoom,
        // MapLibre stores an unlimited maximum as infinity.
        maxZoom = maxZoom.takeIf { it.isFinite() },
      )
    is OfflineRegionDefinitionShape.Geometry ->
      OfflinePackDefinition.Shape(
        styleUrl = styleUrl,
        shape = definitionShape.value.toGeoJsonGeometry(),
        pixelRatio = pixelRatio,
        minZoom = minZoom,
        maxZoom = maxZoom.takeIf { it.isFinite() },
      )
    else -> {
      MapLog.w { "Ignoring an offline region with an unrecognized definition type" }
      null
    }
  }

internal fun OfflineRegionStatus.toDownloadProgress(): DownloadProgress =
  DownloadProgress.Healthy(
    completedResourceCount = completedResourceCount.toLong(),
    completedResourceBytes = completedResourceSize.toLong(),
    completedTileCount = completedTileCount.toLong(),
    completedTileBytes = completedTileSize.toLong(),
    status =
      when {
        complete -> DownloadStatus.Complete
        downloadState == OfflineRegionDownloadState.ACTIVE -> DownloadStatus.Downloading
        downloadState == OfflineRegionDownloadState.INACTIVE -> DownloadStatus.Paused
        // Download states are open value classes rather than enums, so a newer native runtime
        // can report one this build has never seen.
        else -> UnrecognizedDownloadStatus(downloadState.rawValue.toInt())
      },
    isRequiredResourceCountPrecise = requiredResourceCountIsPrecise,
    requiredResourceCount = requiredResourceCount.toLong(),
  )

private fun String.toGeoJsonGeometry(): Geometry = runCatching {
  Geometry.fromJson(this)
}
  .getOrElse {
    // An unreadable shape has no GeoJSON spelling; an empty collection keeps the pack listed and
    // deletable.
    MapLog.w(it) { "Offline region shape has no readable GeoJSON; reporting it as empty" }
    GeometryCollection<Geometry>(emptyList())
  }
