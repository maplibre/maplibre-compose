package org.maplibre.compose.style.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.source.CustomGeometrySourceOptions
import org.maplibre.compose.source.CustomVectorTileSourceOptions
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonOptions
import org.maplibre.compose.source.GeometryTileProvider
import org.maplibre.compose.source.VectorTileProvider
import org.maplibre.compose.source.internal.attributionHtmlOrEmpty
import org.maplibre.compose.source.internal.styleSpecTypeOrNull
import org.maplibre.compose.style.ImageStretch
import org.maplibre.compose.style.PreparedImage
import org.maplibre.spatialk.geojson.Position

/** Defines an immutable source that can be installed in any loaded style. */
internal sealed interface SourceDefinition {
  val id: String
  val styleSpecType: String?
  val attributionHtml: String

  data class Json(override val id: String, val value: JsonObject) : SourceDefinition {
    override val styleSpecType: String?
      get() = value.styleSpecTypeOrNull()

    override val attributionHtml: String
      get() = value.attributionHtmlOrEmpty()
  }

  data class GeoJson(
    override val id: String,
    val data: GeoJsonData,
    val options: GeoJsonOptions,
  ) : SourceDefinition {
    override val styleSpecType: String
      get() = "geojson"

    override val attributionHtml: String
      get() = options.attributionHtml.orEmpty()
  }

  /**
   * @param url The URL MapLibre loads the image from, or null when [image] holds the pixels.
   * @param coordinates The four corners in MapLibre's order: top left, top right, bottom right,
   *   bottom left.
   */
  data class Image(
    override val id: String,
    val url: String?,
    val coordinates: List<Position>,
    val image: PreparedImage?,
  ) : SourceDefinition {
    override val styleSpecType: String
      get() = "image"

    override val attributionHtml: String
      get() = ""
  }

  data class CustomGeometry(
    override val id: String,
    val options: CustomGeometrySourceOptions,
    val provider: GeometryTileProvider,
  ) : SourceDefinition {
    override val styleSpecType: String
      get() = "custom-geometry"

    override val attributionHtml: String
      get() = ""
  }

  data class CustomVector(
    override val id: String,
    val options: CustomVectorTileSourceOptions,
    val provider: VectorTileProvider,
  ) : SourceDefinition {
    override val styleSpecType: String
      get() = "custom-vector"

    override val attributionHtml: String
      get() = ""
  }
}

/** Defines an immutable layer. The desired style revision specifies its placement. */
internal data class LayerDefinition(val value: JsonObject) {
  val id: String = (value.getValue("id") as JsonPrimitive).content
  val type: String = (value["type"] as? JsonPrimitive)?.content.orEmpty()
  val sourceId: String? = (value["source"] as? JsonPrimitive)?.content
}

/** Defines an immutable terrain declaration referencing [sourceId]. */
internal data class TerrainDefinition(val sourceId: String, val value: JsonObject)

/** Defines a resolved image without a painter, composition, or loaded-style reference. */
internal data class StyleImageDefinition(
  val id: String,
  val image: PreparedImage,
  val sdf: Boolean,
  val stretch: ImageStretch?,
)

internal fun LayerDefinition.summary(): LayerSummary =
  LayerSummary(
    id = id,
    type = type,
    source = sourceId ?: value.rootString("source"),
    sourceLayer = value.rootString("source-layer"),
  )

private fun Map<String, JsonElement>.rootString(name: String): String? =
  (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** Compares construction inputs without allocating filtered property maps. */
internal fun LayerDefinition.hasSameConstructionProperties(other: LayerDefinition): Boolean {
  if (value === other.value) return true
  return value.all { (name, value) ->
    name in MutableLayerProperties || other.value[name] == value
  } && other.value.keys.all { it in MutableLayerProperties || it in value }
}

private val MutableLayerProperties = setOf("layout", "paint", "filter", "minzoom", "maxzoom")
