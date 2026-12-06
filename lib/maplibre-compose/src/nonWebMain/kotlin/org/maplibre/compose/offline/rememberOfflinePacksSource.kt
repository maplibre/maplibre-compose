package org.maplibre.compose.offline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyMutableCollection
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonOptions
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.dsl.addFeature
import org.maplibre.spatialk.geojson.dsl.buildFeatureCollection

/**
 * Specialization of [rememberGeoJsonSource] that contains the list of [OfflinePack] as features.
 * This allows you to implement a UI to manage offline packs directly on the map.
 *
 * By default, each feature has properties corresponding to the [OfflinePack.downloadProgress]. The
 * source updates when a pack's progress or metadata changes.
 *
 * @param offlinePacks The collection of offline packs to represent in the source.
 * @param putExtraProperties A function that will be called with each [OfflinePack] and its current
 *   metadata to allow you to add additional properties to the feature, such as a display name
 *   decoded from the metadata.
 */
@Composable
public fun rememberOfflinePacksSource(
  offlinePacks: Set<OfflinePack>,
  options: GeoJsonOptions = GeoJsonOptions.Standard,
  @IntentionallyMutableCollection(
    reason = ExemptionReason.API_DESIGN,
    description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
  )
  putExtraProperties: JsonObjectBuilder.(pack: OfflinePack, metadata: ByteArray?) -> Unit =
    { _, _ ->
    },
): GeoJsonSource {
  val stateByPack = offlinePacks.associateWith { pack ->
    key(pack) {
      pack.downloadProgress.collectAsState().value to pack.metadata.collectAsState().value
    }
  }
  return rememberGeoJsonSource(
    from = options,
    data =
      GeoJsonData.Features(
        buildFeatureCollection {
          stateByPack.forEach { (pack, state) ->
            val (progress, metadata) = state
            addFeature(geometry = pack.definition.geometry) {
              properties = buildJsonObject {
                putDownloadProgressProperties(progress)
                putExtraProperties(pack, metadata)
              }
            }
          }
        },
      ),
  )
}

private fun JsonObjectBuilder.putDownloadProgressProperties(progress: DownloadProgress) =
  when (progress) {
    is DownloadProgress.Healthy -> {
      put("status", progress.status.geoJsonName)
      put("completed_resource_count", progress.completedResourceCount)
      put("required_resource_count", progress.requiredResourceCount)
      put("completed_resource_bytes", progress.completedResourceBytes)
      put("completed_tile_count", progress.completedTileCount)
      put("completed_tile_bytes", progress.completedTileBytes)
      put("is_required_resource_count_precise", progress.isRequiredResourceCountPrecise)
    }
    is DownloadProgress.Error -> {
      put("status", "Error")
      put("error_reason", progress.reason.value)
      put("error_message", progress.message)
    }
    DownloadProgress.Deleted -> put("status", "Deleted")
    DownloadProgress.NotReported,
    UnspecifiedDownloadProgress -> put("status", "Unknown")
  }

private val DownloadStatus.geoJsonName
  get() =
    when (this) {
      DownloadStatus.Paused -> "Paused"
      DownloadStatus.Downloading -> "Downloading"
      DownloadStatus.Complete -> "Complete"
      is UnrecognizedDownloadStatus -> "Unknown"
    }

private val OfflinePackDefinition.geometry
  get() =
    when (this) {
      is OfflinePackDefinition.TilePyramid -> bounds.toPolygon()
      is OfflinePackDefinition.Shape -> shape
      is UnspecifiedOfflinePackDefinition ->
        error("UnspecifiedOfflinePackDefinition has no instances")
    }

private fun BoundingBox.toPolygon() =
  Polygon(listOf(southwest, northwest, northeast, southeast, southwest))

private val BoundingBox.northwest
  get() = Position(longitude = southwest.longitude, latitude = northeast.latitude)

private val BoundingBox.southeast
  get() = Position(longitude = northeast.longitude, latitude = southwest.latitude)
