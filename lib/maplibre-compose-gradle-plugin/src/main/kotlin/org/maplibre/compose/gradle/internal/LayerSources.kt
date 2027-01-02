package org.maplibre.compose.gradle.internal

/** `org.maplibre.mlnrs.plugin.location-puck` becomes `LocationPuck`. */
internal fun layerBaseName(type: String): String = pascalCase(type.substringAfterLast('.'))

private fun words(name: String): List<String> = name.split('-', '_').filter { it.isNotEmpty() }

private fun pascalCase(name: String): String =
  words(name).joinToString("") { word -> word.replaceFirstChar { it.uppercaseChar() } }

private fun camelCase(name: String): String =
  pascalCase(name).replaceFirstChar { it.lowercaseChar() }

/** Names that the generated builder and composable already use. */
private val ReservedNames =
  setOf("minZoom", "maxZoom", "visible", "filter", "interactions", "interactionsBlock")

private val Keywords =
  setOf(
    "as",
    "break",
    "class",
    "continue",
    "do",
    "else",
    "false",
    "for",
    "fun",
    "if",
    "in",
    "interface",
    "is",
    "null",
    "object",
    "package",
    "return",
    "super",
    "this",
    "throw",
    "true",
    "try",
    "typealias",
    "typeof",
    "val",
    "var",
    "when",
    "while",
  )

/**
 * The Kotlin name of each property, by its style name. Style properties usually repeat the layer's
 * name, as `ngon-radius` does; the Kotlin names drop a first word that every property shares.
 */
internal fun propertyNames(properties: List<PropertySchema>): Map<String, String> {
  val firstWords = properties.map { words(it.name) }
  val sharedPrefix =
    firstWords.isNotEmpty() &&
      firstWords.all { it.size > 1 && it.first() == firstWords.first().first() }
  return properties.associate { property ->
    val full = camelCase(property.name)
    val short = if (sharedPrefix) camelCase(property.name.substringAfter('-')) else full
    val name = if (short in ReservedNames || short.first().isDigit()) full else short
    property.name to if (name in Keywords) "`$name`" else name
  }
}

private fun stringLiteral(value: String): String = buildString {
  append('"')
  for (c in value) {
    when (c) {
      '\\' -> append("\\\\")
      '"' -> append("\\\"")
      '$' -> append("\\$")
      '\n' -> append("\\n")
      '\r' -> append("\\r")
      '\t' -> append("\\t")
      '\b' -> append("\\b")
      else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
    }
  }
  append('"')
}

/** `5.0` becomes `5`, and other numbers keep their digits. */
private fun number(value: Any?): String {
  val float = (value as Number).toFloat()
  return if (float == float.toInt().toFloat()) float.toInt().toString() else float.toString()
}

private fun floatLiteral(value: Any?): String = "${number(value)}f"

private fun dpLiteral(value: Any?): String = "${number(value)}.dp"

private fun doubleLiteral(value: Any?): String = (value as Number).toDouble().toString()

/** The name of an enum value as a Kotlin constant: `viewport-y` becomes `ViewportY`. */
private fun variantName(variant: String): String {
  val name = pascalCase(variant.replace(Regex("[^A-Za-z0-9_-]"), "-"))
  return if (name.isEmpty() || name.first().isDigit()) "_$name" else name
}

/** How one property appears in the builder and in the layer's properties block. */
private class PropertyCode(
  /** The Kotlin type of the builder property. */
  val type: String,
  /** The builder property's default. */
  val default: String,
  /** The call that sets the style property `name` from the builder property `value`. */
  val set: (section: String, name: String, value: String) -> String,
  /** What the KDoc says about the value, after the property's name. */
  val note: String = "",
  val imports: List<String> = emptyList(),
)

private val SetExpression = { section: String, name: String, value: String ->
  "$section(${stringLiteral(name)}, $value)"
}

private fun propertyCode(
  layerName: String,
  propertyName: String,
  property: PropertySchema,
  dp: Boolean,
): PropertyCode {
  if (property.map) return mapPropertyCode(layerName, propertyName, property)
  val value = property.default
  val expression = "org.maplibre.compose.expression.value"
  return when (property.type) {
    PropertyType.Float ->
      if (dp) {
        PropertyCode(
          "Expression<DpValue>",
          "const(${dpLiteral(value)})",
          SetExpression,
          ", in dp",
          listOf("$expression.DpValue", "androidx.compose.ui.unit.dp"),
        )
      } else {
        PropertyCode(
          "Expression<FloatValue>",
          "const(${floatLiteral(value)})",
          SetExpression,
          imports = listOf("$expression.FloatValue"),
        )
      }
    PropertyType.Rotation ->
      PropertyCode(
        "Expression<FloatValue>",
        "const(${floatLiteral(value)})",
        SetExpression,
        ", in degrees clockwise",
        listOf("$expression.FloatValue"),
      )
    PropertyType.Bool ->
      PropertyCode(
        "Expression<BooleanValue>",
        "const($value)",
        SetExpression,
        imports = listOf("$expression.BooleanValue"),
      )
    PropertyType.Color -> {
      if (value == null) {
        return PropertyCode(
          "Expression<ColorValue>?",
          "null",
          SetExpression,
          imports = listOf("$expression.ColorValue"),
        )
      }
      val (red, green, blue, alpha) = (value as List<*>).map(::floatLiteral)
      PropertyCode(
        "Expression<ColorValue>",
        "const(Color(red = $red, green = $green, blue = $blue, alpha = $alpha))",
        SetExpression,
        imports = listOf("$expression.ColorValue", "androidx.compose.ui.graphics.Color"),
      )
    }
    PropertyType.Vec2 -> {
      val (x, y) = (value as List<*>).map(if (dp) ::dpLiteral else ::floatLiteral)
      if (dp) {
        PropertyCode(
          "Expression<DpOffsetValue>",
          "const(DpOffset($x, $y))",
          SetExpression,
          ", in dp",
          listOf(
            "$expression.DpOffsetValue",
            "androidx.compose.ui.unit.DpOffset",
            "androidx.compose.ui.unit.dp",
          ),
        )
      } else {
        PropertyCode(
          "Expression<FloatOffsetValue>",
          "const(Offset($x, $y))",
          SetExpression,
          imports = listOf("$expression.FloatOffsetValue", "androidx.compose.ui.geometry.Offset"),
        )
      }
    }
    PropertyType.String ->
      PropertyCode(
        "Expression<StringValue>",
        "const(${stringLiteral(value as String)})",
        SetExpression,
        imports = listOf("$expression.StringValue"),
      )
    PropertyType.Enum -> {
      val type = enumName(layerName, propertyName)
      PropertyCode(
        "Expression<$type>",
        "const($type.${variantName(value as String)})",
        SetExpression,
        ", one of [$type]",
        listOf("kotlin.jvm.JvmInline", "$expression.EnumType", "$expression.EnumValue"),
      )
    }
    PropertyType.LatLng -> {
      val (latitude, longitude) = (value as List<*>).map(::doubleLiteral)
      PropertyCode(
        "Position",
        "Position(longitude = $longitude, latitude = $latitude)",
        { section, name, position ->
          "$section(${stringLiteral(name)}, JsonArray(listOf(" +
            "JsonPrimitive($position.longitude), JsonPrimitive($position.latitude))))"
        },
        imports =
          listOf("org.maplibre.spatialk.geojson.Position", "kotlinx.serialization.json.JsonArray"),
      )
    }
    PropertyType.Resource ->
      PropertyCode(
        "Expression<StringValue>",
        "const(${stringLiteral(value as String)})",
        SetExpression,
        ", the URL of a file the layer loads",
        imports = listOf("$expression.StringValue"),
      )
  }
}

/** A property that maps names to the values of [property]'s type, and is empty by default. */
private fun mapPropertyCode(
  layerName: String,
  propertyName: String,
  property: PropertySchema,
): PropertyCode {
  val entry = propertyCode(layerName, propertyName, property.copy(map = false), dp = false)
  require(property.type != PropertyType.LatLng) {
    "Property '${property.name}' maps names to locations, which generateLayers { } can't declare."
  }
  return PropertyCode(
    "Map<String, ${entry.type.removeSuffix("?")}>",
    "emptyMap()",
    SetExpression,
    ", by name",
    entry.imports.filterNot { it.startsWith("androidx.") },
  )
}

/** The object that holds an enum property's values: `NgonPitchAlignment` for `pitchAlignment`. */
private fun enumName(layerName: String, propertyName: String): String =
  layerName + propertyName.trim('`').replaceFirstChar { it.uppercaseChar() }

/**
 * The Kotlin source of a composable and its builder for [layer], modeled on the library's own layer
 * composables and written with the public API that the library's `Layer` composable offers.
 *
 * @param dpProperties Style names of the float and vector properties that are measured in dp.
 */
internal fun layerSource(
  packageName: String,
  layer: LayerSchema,
  dpProperties: Set<String>,
  publicApi: Boolean = false,
  optInAnnotations: Set<String> = emptySet(),
): String {
  val visibility = if (publicApi) "public" else "internal"
  val memberVisibility = if (publicApi) "public " else ""
  val sortedOptIns = optInAnnotations.sorted()
  val annotationNames = sortedOptIns.map { it.substringAfterLast('.') }
  val base = layerBaseName(layer.type)
  val composable = "${base}Layer"
  val builder = "${base}LayerBuilder"
  val names = propertyNames(layer.properties)
  val codes =
    layer.properties.associateWith {
      propertyCode(base, names.getValue(it.name), it, it.name in dpProperties)
    }
  val filters = layer.input.hasFilters

  val imports =
    sortedSetOf(
      "androidx.compose.runtime.Composable",
      "kotlinx.serialization.json.JsonPrimitive",
      "org.maplibre.compose.MaplibreComposable",
      "org.maplibre.compose.interaction.FeatureInteractionsBuilder",
      "org.maplibre.compose.layer.Layer",
      "org.maplibre.compose.layer.LayerBuilder",
      "org.maplibre.compose.layer.MapLayerDsl",
    )
  imports += optInAnnotations
  if (publicApi && layer.properties.any { it.type == PropertyType.Enum }) {
    imports += "androidx.compose.runtime.Immutable"
  }
  codes.values.forEach { imports += it.imports }
  if (layer.properties.any { it.type != PropertyType.LatLng }) {
    imports += "org.maplibre.compose.expression.Expression"
  }
  if (codes.values.any { it.default.startsWith("const(") }) {
    imports += "org.maplibre.compose.expression.dsl.const"
  }
  if (filters) {
    imports += "org.maplibre.compose.expression.Expression"
    imports += "org.maplibre.compose.expression.value.BooleanValue"
  }
  if (layer.input.hasSource) imports += "org.maplibre.compose.source.Source"
  if (layer.properties.any { it.paint && it.transitions }) {
    imports += "org.maplibre.compose.style.TransitionOptions"
  }

  return buildString {
    appendLine("// Generated by the org.maplibre.compose Gradle plugin. Do not edit.")
    appendLine("package $packageName")
    appendLine()
    imports.forEach { appendLine("import $it") }

    for (property in layer.properties.filter { it.type == PropertyType.Enum }) {
      val type = enumName(base, names.getValue(property.name))
      require(property.variants.isNotEmpty()) {
        "Enum property '${property.name}' of layer '${layer.type}' declares no variants."
      }
      val constantNames = property.variants.map(::variantName)
      appendLine()
      if (publicApi) {
        appendLine("/**")
        appendLine(" * The values of the `${property.name}` property of [$composable].")
        appendLine(" *")
        appendLine(" * Values may be added in minor releases; use an `else` branch when matching.")
        appendLine(" */")
        appendLine("@Immutable")
      } else {
        appendLine("/** The values of the `${property.name}` property of [$composable]. */")
      }
      annotationNames.forEach { appendLine("@$it") }
      appendLine("@JvmInline")
      val ctor = if (publicApi) "internal" else "private"
      appendLine(
        "$visibility value class $type $ctor constructor(override val value: String) : EnumValue {",
      )
      if (publicApi) appendLine("  /** Named values of [$type]. */")
      appendLine("  ${memberVisibility}companion object : EnumType<$type> {")
      property.variants.zip(constantNames).forEach { (variant, constant) ->
        if (publicApi) appendLine("    /** The `$variant` value. */")
        appendLine("    ${memberVisibility}val $constant: $type = $type(${stringLiteral(variant)})")
      }
      if (publicApi) appendLine("    /** All named values of [$type]. */")
      appendLine(
        "    ${memberVisibility}override val entries: List<$type> = listOf(${constantNames.joinToString()})",
      )
      appendLine("  }")
      appendLine("}")
    }

    appendLine()
    appendLine("/** The properties of [$composable]. Omitted properties keep their defaults. */")
    annotationNames.forEach { appendLine("@$it") }
    appendLine("@MapLayerDsl")
    val builderDecl =
      if (publicApi) "public class $builder internal constructor() : LayerBuilder() {"
      else "internal class $builder : LayerBuilder() {"
    appendLine(builderDecl)
    if (filters) {
      appendLine(
        "  /** Only features that match this expression are drawn. Null draws them all. */",
      )
      appendLine("  ${memberVisibility}var filter: Expression<BooleanValue>? = null")
      appendLine()
    }
    for (property in layer.properties) {
      val name = names.getValue(property.name)
      val code = codes.getValue(property)
      val section = if (property.paint) "paint" else "layout"
      val varies = if (property.dataDriven) " It can vary by feature." else ""
      appendLine("  /** The `${property.name}` $section property${code.note}.$varies */")
      appendLine("  ${memberVisibility}var $name: ${code.type} = ${code.default}")
      appendLine()
      if (property.paint && property.transitions) {
        appendLine("  /** How a change to [$name] animates. Null uses the style's transition. */")
        appendLine("  ${memberVisibility}var ${transitionName(name)}: TransitionOptions? = null")
        appendLine()
      }
    }
    appendLine("  internal var interactionsBlock: (FeatureInteractionsBuilder.() -> Unit)? = null")
    appendLine("    private set")
    appendLine()
    appendLine("  /**")
    appendLine(
      "   * Sets this layer's click handlers and hit padding. The layer type decides which",
    )
    appendLine("   * clicks hit it; a type that doesn't answer feature queries receives none.")
    appendLine("   */")
    appendLine(
      "  ${memberVisibility}fun interactions(block: FeatureInteractionsBuilder.() -> Unit) {",
    )
    appendLine("    interactionsBlock = block")
    appendLine("  }")
    appendLine("}")

    appendLine()
    appendLine("/**")
    appendLine(
      " * Declares a layer of the `${layer.type}` type, which the module's map plugin adds.",
    )
    appendLine(" * The runtime must load that plugin before the layer is declared.")
    appendLine(" *")
    appendLine(" * @param id Unique layer name. A changed [id] declares a different layer.")
    if (layer.input.hasSource) appendLine(" * @param source The source whose data the layer draws.")
    if (filters) {
      appendLine(" * @param sourceLayer The layer of a vector tile source to draw. Empty for a")
      appendLine(" *   source without layers, such as GeoJSON.")
    }
    appendLine(" * @param block Sets the layer's properties.")
    appendLine(" */")
    annotationNames.forEach { appendLine("@$it") }
    appendLine("@Composable")
    appendLine("@MaplibreComposable")
    appendLine("$visibility fun $composable(")
    appendLine("  id: String,")
    if (layer.input.hasSource) appendLine("  source: Source,")
    if (filters) appendLine("  sourceLayer: String = \"\",")
    appendLine("  block: $builder.() -> Unit = {},")
    appendLine(") {")
    appendLine("  val builder = $builder().apply(block)")
    val source = if (layer.input.hasSource) ", source = source" else ""
    appendLine("  Layer(id = id, type = ${stringLiteral(layer.type)}$source) {")
    appendLine("    builder.interactionsBlock?.let(::interactions)")
    if (filters) {
      appendLine(
        "    if (sourceLayer.isNotEmpty()) root(\"source-layer\", JsonPrimitive(sourceLayer))",
      )
      appendLine("    root(\"filter\", builder.filter)")
    }
    appendLine("    root(\"minzoom\", JsonPrimitive(builder.minZoom))")
    appendLine("    root(\"maxzoom\", JsonPrimitive(builder.maxZoom))")
    appendLine(
      "    layout(\"visibility\", JsonPrimitive(if (builder.visible) \"visible\" else \"none\"))",
    )
    for (property in layer.properties) {
      val name = names.getValue(property.name)
      val section = if (property.paint) "paint" else "layout"
      appendLine("    ${codes.getValue(property).set(section, property.name, "builder.$name")}")
      if (property.paint && property.transitions) {
        val transition = "builder.${transitionName(name)}"
        appendLine("    paintTransition(${stringLiteral(property.name)}, $transition)")
      }
    }
    appendLine("  }")
    appendLine("}")
  }
}

private fun transitionName(propertyName: String): String =
  if (propertyName.startsWith("`")) "`${propertyName.trim('`')}Transition`"
  else "${propertyName}Transition"

/**
 * Describes the entries of [dpProperties] that no layer can measure in dp, or null when every entry
 * names a float or vector property of one of [layers].
 */
internal fun dpPropertiesProblem(layers: List<LayerSchema>, dpProperties: Set<String>): String? {
  val measurable =
    layers
      .flatMap { it.properties }
      .filter { it.type == PropertyType.Float || it.type == PropertyType.Vec2 }
      .map { it.name }
      .toSet()
  val unknown = dpProperties - measurable
  if (unknown.isEmpty()) return null
  return "dpProperties in generateLayers { } names ${unknown.sorted()}, but the crate's layers have " +
    "no float or vector property with those names. Their float and vector properties are " +
    "${measurable.sorted()}."
}
