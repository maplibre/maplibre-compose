package org.maplibre.compose.gradle.internal

import groovy.json.JsonSlurper

/** How a layer type reads its source, named as the schema program prints `LayerInput`. */
internal enum class LayerInput(val id: String, val hasSource: Boolean) {
  Frame("frame", hasSource = false),
  ViewportTiles("viewport-tiles", hasSource = false),
  GeometryTiles("geometry-tiles", hasSource = true),
  RasterTiles("raster-tiles", hasSource = true),
  RasterDemTiles("raster-dem-tiles", hasSource = true),
  SourceTiles("source-tiles", hasSource = true),
}

/** The value type of a layer property, named as the schema program prints `PropertyDefault`. */
internal enum class PropertyType(val id: String) {
  Float("float"),
  Bool("bool"),
  Color("color"),
  Vec2("vec2"),
  LatLng("lat-lng"),
  Rotation("rotation"),
  String("string"),
  Enum("enum"),
  Resource("resource"),
}

/** A property that a layer type declares. */
internal data class PropertySchema(
  val name: String,
  val paint: Boolean,
  val dataDriven: Boolean,
  val transitions: Boolean,
  val type: PropertyType,
  /** The default: a number, Boolean, or string, or a list of numbers. */
  val default: Any,
  /** The values of an [PropertyType.Enum] property. */
  val variants: List<String> = emptyList(),
)

/** A layer type that a plugin crate registers. */
internal data class LayerSchema(
  val type: String,
  val input: LayerInput,
  val properties: List<PropertySchema>,
)

/** Reads the layer types that the schema program printed. */
internal fun parseLayerSchemas(json: String): List<LayerSchema> {
  val root = JsonSlurper().parseText(json) as Map<*, *>
  return (root["layers"] as List<*>).map { layer ->
    layer as Map<*, *>
    LayerSchema(
      type = layer["type"] as String,
      input = LayerInput.entries.first { it.id == layer["input"] },
      properties =
        (layer["properties"] as List<*>).map { property ->
          property as Map<*, *>
          PropertySchema(
            name = property["name"] as String,
            paint = property["scope"] == "paint",
            dataDriven = property["dataDriven"] as Boolean,
            transitions = property["transitions"] as Boolean,
            type = PropertyType.entries.first { it.id == property["type"] },
            default = property["value"]!!,
            variants = (property["variants"] as List<*>?).orEmpty().map { it as String },
          )
        },
    )
  }
}

/**
 * The manifest of the schema program: a package that depends on the plugin crate and on the
 * `mln-rs-plugin` package the crate's `Cargo.lock` resolves, so that both use one copy of its
 * traits.
 *
 * @throws IllegalStateException if the lock file doesn't say where `mln-rs-plugin` comes from.
 */
internal fun schemaManifest(crateDirectory: String, cargoToml: String, cargoLock: String): String {
  val packageName =
    checkNotNull(cratePackageName(cargoToml)) { "$crateDirectory/Cargo.toml names no package." }
  return """
    |[package]
    |name = "map-plugin-schema"
    |version = "0.0.0"
    |edition = "2021"
    |publish = false
    |
    |# Keeps Cargo from looking for a workspace in the directories above.
    |[workspace]
    |
    |[dependencies]
    |plugin = { package = "$packageName", path = "${crateDirectory.replace("\\", "\\\\")}" }
    |mln_plugin = { package = "mln-rs-plugin", ${pluginSdkSource(cargoLock, crateDirectory)} }
    |"""
    .trimMargin()
}

private fun pluginSdkSource(cargoLock: String, crateDirectory: String): String {
  var inSdk = false
  var version: String? = null
  for (rawLine in cargoLock.lineSequence()) {
    val line = rawLine.trim()
    if (line == "[[package]]") {
      if (inSdk) break
      continue
    }
    if (line == "name = \"mln-rs-plugin\"") inSdk = true
    if (!inSdk) continue
    Regex("""version = "([^"]+)"""").matchEntire(line)?.let { version = it.groupValues[1] }
    Regex("""source = "git\+([^?#"]+)[^#"]*#([0-9a-f]+)"""").matchEntire(line)?.let {
      return "git = \"${it.groupValues[1]}\", rev = \"${it.groupValues[2]}\""
    }
    if (line.startsWith("source = \"registry+")) return "version = \"=$version\""
  }
  error(
    "$crateDirectory/Cargo.lock doesn't say where the mln-rs-plugin package comes from, so " +
      "the layer composables can't be generated. Depend on mln-rs-plugin from Git or a " +
      "registry, or set layers.generate = false in mapPlugin { }.",
  )
}
