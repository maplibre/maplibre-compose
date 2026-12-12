package org.maplibre.compose.source.internal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonOptions
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.ImageSource
import org.maplibre.compose.source.PromoteId
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.source.RasterTileSource
import org.maplibre.compose.source.Source
import org.maplibre.compose.source.TileSetOptions
import org.maplibre.compose.source.UnmodeledRasterSource
import org.maplibre.compose.source.UnmodeledSource
import org.maplibre.compose.source.UnspecifiedPromoteId
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.spatialk.geojson.toJson

internal fun JsonObjectBuilder.putTileSetOptions(options: TileSetOptions) {
  put("minzoom", options.minZoom)
  put("maxzoom", options.maxZoom)
  put("scheme", options.scheme.value)
  options.boundingBox?.let { box ->
    putJsonArray("bounds") {
      add(box.west)
      add(box.south)
      add(box.east)
      add(box.north)
    }
  }
  options.attributionHtml?.let { put("attribution", it) }
  if (options.volatile) put("volatile", true)
}

internal fun JsonObjectBuilder.putPromoteId(promoteId: PromoteId) {
  when (promoteId) {
    is PromoteId.Property -> put("promoteId", promoteId.property)
    is PromoteId.BySourceLayer ->
      putJsonObject("promoteId") {
        promoteId.properties.toMap().forEach { (layer, property) -> put(layer, property) }
      }
    UnspecifiedPromoteId -> Unit
  }
}

/** A source definition's style-spec `type`. */
internal fun JsonObject.styleSpecTypeOrNull(): String? = (this["type"] as? JsonPrimitive)?.content

/** A source definition's `attribution`, or empty when it has none. */
internal fun JsonObject.attributionHtmlOrEmpty(): String =
  (this["attribution"] as? JsonPrimitive)?.content.orEmpty()

internal fun GeoJsonData.toDataJson(): JsonElement =
  when (this) {
    is GeoJsonData.Uri -> JsonPrimitive(uri)
    is GeoJsonData.JsonString -> Json.parseToJsonElement(json)
    is GeoJsonData.Features -> Json.parseToJsonElement(geoJson.toJson())
  }

/**
 * `minzoom` and `synchronousTiling` are deliberately absent: the style spec has no place for them
 * on a GeoJSON source, so `StyleBinding.addGeoJsonSource` adds MapLibre Native's `minzoom` and
 * `synchronousUpdate` JSON extensions when installing the source.
 */
internal fun JsonObjectBuilder.putGeoJsonOptions(options: GeoJsonOptions) {
  put("maxzoom", options.maxZoom)
  put("buffer", options.buffer)
  put("tolerance", options.tolerance)
  put("lineMetrics", options.lineMetrics)
  put("cluster", options.cluster)
  put("clusterRadius", options.clusterRadius)
  put("clusterMaxZoom", options.clusterMaxZoom)
  put("clusterMinPoints", options.clusterMinPoints)
  options.filter?.toFilterJson()?.let { put("filter", it) }
  if (options.generateId) put("generateId", true)
  options.promoteId?.let { put("promoteId", it) }
  options.attributionHtml?.let { put("attribution", it) }
  if (options.clusterProperties.isEmpty()) return
  putJsonObject("clusterProperties") { putClusterProperties(options.clusterProperties) }
}

/** Each aggregator as the style spec's pair: `[reducer, mapper]`. */
internal fun JsonObjectBuilder.putClusterProperties(
  properties: Map<String, GeoJsonOptions.ClusterPropertyAggregator<*>>,
) {
  properties.forEach { (name, aggregator) ->
    putJsonArray(name) {
      add(aggregator.reducer.compile(ExpressionContext.None))
      add(aggregator.mapper.compile(ExpressionContext.None))
    }
  }
}

/**
 * A source-feature query's predicate as a style-spec filter, or null to match every feature.
 * MapLibre reads an absent filter as "match everything", and a scalar true is not a filter.
 */
internal fun Expression<BooleanValue>.toFilterJson(): JsonElement? = takeUnless {
  it == const(true)
}
  ?.compile(ExpressionContext.None)

/**
 * Rebuilds a base-style source from what MapLibre reports about it. A style-spec `type` with no
 * public class becomes an internal subclass: the style spec draws video and canvas sources with
 * raster layers, and any other type, or a missing one, has no known layer kind.
 */
internal fun reconstructedSource(id: String, definition: JsonObject): Source =
  when ((definition["type"] as? JsonPrimitive)?.content) {
    "vector" -> VectorTileSource(id, definition)
    "raster" -> RasterTileSource(id, definition)
    "raster-dem" -> RasterDemTileSource(id, definition)
    "geojson" -> GeoJsonSource(id, definition)
    "image" -> ImageSource(id, definition)
    "video",
    "canvas" -> UnmodeledRasterSource(id, definition)
    else -> UnmodeledSource(id, definition)
  }
