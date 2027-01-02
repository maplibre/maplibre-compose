package org.maplibre.compose.gradle.internal

import groovy.json.JsonSlurper

/** How a layer type reads its source, matching `WireLayerInput` in `mln-rs-plugin-abi`. */
internal enum class LayerInput(
  val id: String,
  val hasSource: Boolean,
  val hasFilters: Boolean = false,
) {
  Frame("frame", hasSource = false),
  ViewportTiles("viewport_tiles", hasSource = false),
  GeometryTiles("geometry_tiles", hasSource = true, hasFilters = true),
  GeometryData("geometry_data", hasSource = true, hasFilters = true),
  RasterTiles("raster_tiles", hasSource = true),
  RasterDemTiles("raster_dem_tiles", hasSource = true),
  SourceTiles("source_tiles", hasSource = true),
}

/** The value type of a layer property, matching `WirePropertyDefault` in `mln-rs-plugin-abi`. */
internal enum class PropertyType(val id: String, val transitionsByDefault: Boolean) {
  Float("float", transitionsByDefault = true),
  Bool("bool", transitionsByDefault = false),
  Color("color", transitionsByDefault = true),
  Vec2("vec2", transitionsByDefault = true),
  LatLng("lat_lng", transitionsByDefault = true),
  Rotation("rotation_degrees", transitionsByDefault = true),
  String("string", transitionsByDefault = false),
  Enum("enum", transitionsByDefault = false),
  Resource("resource", transitionsByDefault = false),
}

/** A property that a layer type declares. */
internal data class PropertySchema(
  val name: String,
  val paint: Boolean,
  val dataDriven: Boolean,
  val transitions: Boolean,
  val type: PropertyType,
  /**
   * The default: a number, Boolean, or string, or a list of numbers. Null for a color that is unset
   * by default.
   */
  val default: Any?,
  /** The values of an [PropertyType.Enum] property. */
  val variants: List<String> = emptyList(),
  /** Whether the value is a map from names to values of [type], which is empty by default. */
  val map: Boolean = false,
)

/** A layer type that a plugin crate registers. */
internal data class LayerSchema(
  val type: String,
  val input: LayerInput,
  val properties: List<PropertySchema>,
)

/**
 * Reads the `{"layers":[...]}` output of `schema-host`, where each element describes an `mln-rs`
 * `WireLayerDesc` sent over `HOST_OP_REGISTER_LAYER`.
 */
internal fun parseLayerSchemas(json: String): List<LayerSchema> {
  val root = JsonSlurper().parseText(json) as Map<*, *>
  return (root["layers"] as List<*>).map { layer ->
    layer as Map<*, *>
    val layerType = layer["name"] as String
    val inputId = (layer["input"] as String?) ?: LayerInput.Frame.id
    val input =
      LayerInput.entries.firstOrNull { it.id == inputId }
        ?: error("Unknown layer input '$inputId' in layer '$layerType'.")
    LayerSchema(
      type = layerType,
      input = input,
      properties =
        (layer["properties"] as List<*>?).orEmpty().map { rawProperty ->
          parseProperty(layerType, rawProperty as Map<*, *>)
        },
    )
  }
}

private fun parseProperty(layerType: String, property: Map<*, *>): PropertySchema {
  val name = property["name"] as String
  val paint = property["scope"] == "paint"
  val dataDriven = (property["data_driven"] as Boolean?) ?: false
  val declaredDefault = property["default"] as Map<*, *>
  val map = declaredDefault["type"] == "map"
  val defaultObj = if (map) declaredDefault["value"] as Map<*, *> else declaredDefault
  val typeId = defaultObj["type"] as String
  val type =
    PropertyType.entries.firstOrNull { it.id == typeId }
      ?: error("Unknown property default type '$typeId' on property '$name' of layer '$layerType'.")
  val transitions = (property["transitions"] as Boolean?) ?: (paint && type.transitionsByDefault)

  val (defaultValue, variants) =
    when (type) {
      PropertyType.Float,
      PropertyType.Rotation -> ((defaultObj["value"] as Number?) ?: 0.0) to emptyList()
      PropertyType.Bool -> ((defaultObj["value"] as Boolean?) ?: false) to emptyList()
      PropertyType.Color ->
        if (defaultObj["none"] == true) null to emptyList()
        else
          listOf(
            (defaultObj["r"] as Number?) ?: 0.0,
            (defaultObj["g"] as Number?) ?: 0.0,
            (defaultObj["b"] as Number?) ?: 0.0,
            (defaultObj["a"] as Number?) ?: 1.0,
          ) to emptyList()
      PropertyType.Vec2 ->
        listOf((defaultObj["x"] as Number?) ?: 0.0, (defaultObj["y"] as Number?) ?: 0.0) to
          emptyList()
      PropertyType.LatLng ->
        listOf(
          (defaultObj["latitude"] as Number?) ?: 0.0,
          (defaultObj["longitude"] as Number?) ?: 0.0,
        ) to emptyList()
      PropertyType.String -> ((defaultObj["value"] as String?) ?: "") to emptyList()
      PropertyType.Enum -> {
        val values = (defaultObj["variants"] as List<*>?).orEmpty().map { it as String }
        val defaultIndex = ((defaultObj["default_index"] as Number?) ?: 0).toInt()
        val chosen =
          when {
            values.isEmpty() -> ""
            defaultIndex in values.indices -> values[defaultIndex]
            else ->
              error(
                "Enum property '$name' of layer '$layerType' has out-of-range default_index " +
                  "$defaultIndex for ${values.size} variants.",
              )
          }
        chosen to values
      }
      PropertyType.Resource -> ((defaultObj["default_url"] as String?) ?: "") to emptyList()
    }

  return PropertySchema(
    name = name,
    paint = paint,
    dataDriven = dataDriven,
    transitions = transitions,
    type = type,
    default = defaultValue,
    variants = variants,
    map = map,
  )
}
