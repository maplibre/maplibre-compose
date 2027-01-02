import groovy.json.JsonSlurper
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Generates Kotlin Multiplatform style-spec enums, typed layer builders/composables, and style-root
 * options classes from MapLibre's pinned `v8.json` reference specification.
 *
 * Fails the build if the specification introduces a layer type, enum property, or property value
 * type that the generator does not know how to map.
 */
@CacheableTask
abstract class GenerateStyleSpecTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val specFiles: ConfigurableFileCollection

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val outDir = outputDirectory.get().asFile
    outDir.deleteRecursively()
    outDir.mkdirs()

    @Suppress("UNCHECKED_CAST")
    val spec = JsonSlurper().parse(specFiles.singleFile) as Map<String, Any?>
    val generator = StyleSpecGenerator(spec)
    for ((relativePath, content) in generator.generateAll()) {
      val file = File(outDir, relativePath)
      file.parentFile.mkdirs()
      file.writeText(content)
    }
  }
}

private class StyleSpecGenerator(private val spec: Map<String, Any?>) {
  private val files = linkedMapOf<String, String>()

  fun generateAll(): Map<String, String> {
    generateExpressionEnums()
    generateSourceEnums()
    generateLayers()
    generateRootOptions()
    return files
  }

  // ---------------------------------------------------------------------------
  // Enum generation
  // ---------------------------------------------------------------------------

  private data class EnumMapping(
    val kotlinName: String,
    val specLocations: List<Pair<String, String>>,
    val docOverride: String? = null,
    val valueDocs: Map<String, String> = emptyMap(),
  )

  private val expressionEnumMappings: List<EnumMapping> =
    listOf(
      EnumMapping(
        "CirclePitchAlignment",
        listOf("paint_circle" to "circle-pitch-alignment"),
      ),
      EnumMapping(
        "CirclePitchScale",
        listOf("paint_circle" to "circle-pitch-scale"),
      ),
      EnumMapping(
        "FillExtrusionRoofShape",
        listOf("layout_fill-extrusion" to "fill-extrusion-roof-shape"),
      ),
      EnumMapping(
        "HeatmapGeometryMode",
        listOf("layout_heatmap" to "heatmap-geometry-mode"),
      ),
      EnumMapping(
        "HillshadeMethod",
        listOf("paint_hillshade" to "hillshade-method"),
      ),
      EnumMapping(
        "IconPitchAlignment",
        listOf("layout_symbol" to "icon-pitch-alignment"),
      ),
      EnumMapping(
        "IconRotationAlignment",
        listOf("layout_symbol" to "icon-rotation-alignment"),
      ),
      EnumMapping(
        "IconTextFit",
        listOf("layout_symbol" to "icon-text-fit"),
      ),
      EnumMapping(
        "IlluminationAnchor",
        listOf(
          "light" to "anchor",
          "paint_hillshade" to "hillshade-illumination-anchor",
        ),
        docOverride = "Direction of light source when map is rotated.",
      ),
      EnumMapping(
        "LayerBlend",
        listOf(
          "paint_fill" to "fill-layer-blend",
          "paint_line" to "line-layer-blend",
          "paint_raster" to "raster-layer-blend",
        ),
        docOverride =
          "Controls how a layer is composited with the content already rendered beneath it.",
      ),
      EnumMapping(
        "LineCap",
        listOf("layout_line" to "line-cap"),
      ),
      EnumMapping(
        "LineJoin",
        listOf("layout_line" to "line-join"),
      ),
      EnumMapping(
        "RasterResampling",
        listOf(
          "paint_raster" to "raster-resampling",
          "paint_raster" to "resampling",
          "paint_hillshade" to "resampling",
          "paint_color-relief" to "resampling",
        ),
      ),
      EnumMapping(
        "SymbolAnchor",
        listOf(
          "layout_symbol" to "icon-anchor",
          "layout_symbol" to "text-anchor",
          "layout_symbol" to "text-variable-anchor",
        ),
        docOverride = "Part of a symbol placed closest to its anchor.",
      ),
      EnumMapping(
        "SymbolHeightAnchor",
        listOf("layout_symbol" to "symbol-height-anchor"),
      ),
      EnumMapping(
        "SymbolOverlap",
        listOf(
          "layout_symbol" to "icon-overlap",
          "layout_symbol" to "text-overlap",
        ),
        docOverride =
          "Controls whether to show an icon or text when it overlaps other symbols on the map.",
      ),
      EnumMapping(
        "SymbolPlacement",
        listOf("layout_symbol" to "symbol-placement"),
      ),
      EnumMapping(
        "SymbolZOrder",
        listOf("layout_symbol" to "symbol-z-order"),
      ),
      EnumMapping(
        "TextJustify",
        listOf("layout_symbol" to "text-justify"),
      ),
      EnumMapping(
        "TextPitchAlignment",
        listOf("layout_symbol" to "text-pitch-alignment"),
      ),
      EnumMapping(
        "TextRotationAlignment",
        listOf("layout_symbol" to "text-rotation-alignment"),
      ),
      EnumMapping(
        "TextTransform",
        listOf("layout_symbol" to "text-transform"),
      ),
      EnumMapping(
        "TextWritingMode",
        listOf("layout_symbol" to "text-writing-mode"),
      ),
      EnumMapping(
        "TranslateAnchor",
        listOf(
          "paint_fill" to "fill-translate-anchor",
          "paint_line" to "line-translate-anchor",
          "paint_circle" to "circle-translate-anchor",
          "paint_fill-extrusion" to "fill-extrusion-translate-anchor",
          "paint_symbol" to "icon-translate-anchor",
          "paint_symbol" to "text-translate-anchor",
        ),
        docOverride = "Frame of reference for offsetting geometry.",
      ),
    )

  private val sourceEnumMappings: List<EnumMapping> =
    listOf(
      EnumMapping(
        "TileScheme",
        listOf("source_vector" to "scheme", "source_raster" to "scheme"),
        docOverride =
          "How the tile URLs of a tiled source number tile rows: the style spec's `scheme` source property.",
      ),
      EnumMapping(
        "RasterDemEncoding",
        listOf("source_raster_dem" to "encoding"),
        docOverride =
          "How the tiles of a [RasterDemTileSource] store elevation in pixel colors: the style spec's `encoding` source property.",
      ),
      EnumMapping(
        "VectorTileEncoding",
        listOf("source_vector" to "encoding"),
        docOverride =
          "How the tiles of a [VectorTileSource] encode vector data: the style spec's `encoding` source property.",
      ),
      EnumMapping(
        "GeoJsonHeightMode",
        listOf("source_geojson" to "heightMode"),
        docOverride =
          "How a [GeoJsonSource] draws the altitudes of its positions: the style spec's `heightMode` source property.",
      ),
    )

  private val enumBySpecKey: Map<Pair<String, String>, String> =
    expressionEnumMappings.flatMap { m -> m.specLocations.map { it to m.kotlinName } }.toMap()

  private fun generateExpressionEnums() {
    // Verify every enum property across layers and root objects is mapped.
    val layerTypes = specMap(specMap(spec, "layer"), "type").let { specMap(it, "values") }.keys
    val sectionsToCheck =
      layerTypes.flatMap { listOf("layout_$it", "paint_$it") } +
        listOf("light", "sky", "projection", "terrain")
    for (section in sectionsToCheck) {
      val table = optMap(spec, section) ?: continue
      for ((propName, rawEntry) in table) {
        if (propName == "visibility") continue
        val entry = rawEntry as? Map<*, *> ?: continue
        val type = entry["type"] as? String ?: continue
        val isEnum = type == "enum" || (type == "array" && entry["value"] == "enum")
        if (isEnum) {
          check((section to propName) in enumBySpecKey) {
            "Unmapped style-spec enum property: $section.$propName (values=${entry["values"]})"
          }
        }
      }
    }

    for (mapping in expressionEnumMappings) {
      val valuesMap = resolveSharedEnumValues(mapping)
      val firstEntry =
        specMap(
          specMap(spec, mapping.specLocations.first().first),
          mapping.specLocations.first().second,
        )
      val classDoc =
        mapping.docOverride ?: sanitizeDoc(firstEntry["doc"] as? String ?: mapping.kotlinName)
      val entries =
        valuesMap.entries.map { (raw, rawMeta) ->
          val meta = rawMeta as? Map<*, *>
          val doc =
            mapping.valueDocs[raw]
              ?: sanitizeDoc(meta?.get("doc") as? String ?: "Style spec value `$raw`.")
          Triple(toPascalCase(raw), raw, doc)
        }

      val sb = StringBuilder()
      sb.appendLine(
        "// Generated from the pinned MapLibre style specification (v8.json). Do not edit.",
      )
      sb.appendLine("package org.maplibre.compose.expression.value")
      sb.appendLine()
      sb.appendLine("import androidx.compose.runtime.Immutable")
      sb.appendLine("import kotlin.jvm.JvmInline")
      sb.appendLine()
      sb.append(
        formatKDoc(
          "$classDoc\n\nValues may be added in minor releases; use an `else` branch when matching.",
        ),
      )
      sb.appendLine("@Immutable")
      sb.appendLine("@JvmInline")
      sb.appendLine(
        "public value class ${mapping.kotlinName} internal constructor(override val value: String) : EnumValue {",
      )
      sb.appendLine("  public companion object : EnumType<${mapping.kotlinName}> {")
      for ((constName, raw, doc) in entries) {
        sb.append(formatKDoc(doc, indent = "    "))
        sb.appendLine(
          "    public val $constName: ${mapping.kotlinName} = ${mapping.kotlinName}(\"$raw\")",
        )
        sb.appendLine()
      }
      val entryList = entries.joinToString(", ") { it.first }
      sb.appendLine(
        "    public override val entries: List<${mapping.kotlinName}> = listOf($entryList)",
      )
      sb.appendLine("  }")
      sb.appendLine("}")

      files["org/maplibre/compose/expression/value/${mapping.kotlinName}.kt"] = sb.toString()
    }
  }

  private fun generateSourceEnums() {
    // Verify every enum property of a source is mapped.
    val mapped = sourceEnumMappings.flatMap { it.specLocations }.toSet()
    for ((section, table) in spec) {
      if (!section.toString().startsWith("source_") || table !is Map<*, *>) continue
      for ((propName, entry) in table) {
        if (propName == "type" || (entry as? Map<*, *>)?.get("type") != "enum") continue
        check((section.toString() to propName.toString()) in mapped) {
          "Unmapped style-spec enum property: $section.$propName (values=${entry["values"]})"
        }
      }
    }

    for (mapping in sourceEnumMappings) {
      val valuesMap = resolveSharedEnumValues(mapping)
      val firstEntry =
        specMap(
          specMap(spec, mapping.specLocations.first().first),
          mapping.specLocations.first().second,
        )
      val classDoc =
        mapping.docOverride ?: sanitizeDoc(firstEntry["doc"] as? String ?: mapping.kotlinName)
      val entries =
        valuesMap.entries.map { (raw, rawMeta) ->
          val meta = rawMeta as? Map<*, *>
          val doc =
            mapping.valueDocs[raw]
              ?: sanitizeDoc(meta?.get("doc") as? String ?: "Style spec value `$raw`.")
          Triple(toPascalCase(raw), raw, doc)
        }

      val sb = StringBuilder()
      sb.appendLine(
        "// Generated from the pinned MapLibre style specification (v8.json). Do not edit.",
      )
      sb.appendLine("package org.maplibre.compose.source")
      sb.appendLine()
      sb.appendLine("import androidx.compose.runtime.Immutable")
      sb.appendLine("import kotlin.jvm.JvmInline")
      sb.appendLine()
      sb.append(
        formatKDoc(
          "$classDoc\n\nValues may be added in minor releases; use an `else` branch when matching.\n\n" +
            "@property value The style spec's name for this value.",
        ),
      )
      sb.appendLine("@Immutable")
      sb.appendLine("@JvmInline")
      sb.appendLine(
        "public value class ${mapping.kotlinName} internal constructor(public val value: String) {",
      )
      sb.appendLine("  public companion object {")
      for ((constName, raw, doc) in entries) {
        sb.append(formatKDoc(doc, indent = "    "))
        sb.appendLine(
          "    public val $constName: ${mapping.kotlinName} = ${mapping.kotlinName}(\"$raw\")",
        )
        sb.appendLine()
      }
      sb.appendLine("  }")
      sb.appendLine("}")

      files["org/maplibre/compose/source/${mapping.kotlinName}.kt"] = sb.toString()
    }
  }

  private fun resolveSharedEnumValues(mapping: EnumMapping): Map<String, Any?> {
    var canonical: Map<String, Any?>? = null
    for ((section, propName) in mapping.specLocations) {
      val entry = specMap(specMap(spec, section), propName)
      val values = specMap(entry, "values")
      if (canonical == null) {
        canonical = values
      } else {
        check(canonical.keys == values.keys) {
          "Enum ${mapping.kotlinName} values mismatch at $section.$propName: ${values.keys} vs ${canonical.keys}"
        }
      }
    }
    return checkNotNull(canonical)
  }

  // ---------------------------------------------------------------------------
  // Layer generation
  // ---------------------------------------------------------------------------

  private data class LayerSpecConfig(
    val specType: String,
    val kotlinName: String,
    val sourceType: String?,
    val hasSourceLayer: Boolean,
    val baseBuilder: String,
    val doc: String,
  )

  private val layerConfigs: Map<String, LayerSpecConfig> =
    listOf(
        LayerSpecConfig(
          specType = "background",
          kotlinName = "BackgroundLayer",
          sourceType = null,
          hasSourceLayer = false,
          baseBuilder = "LayerBuilder",
          doc = "The background layer draws the map background, by default, plain black.",
        ),
        LayerSpecConfig(
          specType = "circle",
          kotlinName = "CircleLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A circle layer draws points from the [sourceLayer] in the given [source] as circles. If nothing else is specified, these will be black dots of 5 dp radius.",
        ),
        LayerSpecConfig(
          specType = "color-relief",
          kotlinName = "ColorReliefLayer",
          sourceType = "RasterDemTileSource",
          hasSourceLayer = false,
          baseBuilder = "LayerBuilder",
          doc =
            "Client-side elevation coloring (hypsometric tinting) based on DEM data. Supports Mapbox Terrain RGB, Terrarium, and custom encodings.",
        ),
        LayerSpecConfig(
          specType = "fill-extrusion",
          kotlinName = "FillExtrusionLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A fill extrusion layer draws polygons from the [sourceLayer] in the given [source] as extruded 3D polygon fills.",
        ),
        LayerSpecConfig(
          specType = "fill",
          kotlinName = "FillLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A fill layer draws polygons from the [sourceLayer] in the given [source] as polygon fills. If nothing else is specified, these will be black.",
        ),
        LayerSpecConfig(
          specType = "heatmap",
          kotlinName = "HeatmapLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A heatmap layer draws the density of the features from the [sourceLayer] in the given [source] as a heatmap.",
        ),
        LayerSpecConfig(
          specType = "hillshade",
          kotlinName = "HillshadeLayer",
          sourceType = "RasterDemTileSource",
          hasSourceLayer = false,
          baseBuilder = "LayerBuilder",
          doc =
            "Client-side hillshading visualization based on DEM data. Supports Mapbox Terrain RGB, Terrarium, and custom encodings.",
        ),
        LayerSpecConfig(
          specType = "line",
          kotlinName = "LineLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A line layer draws polylines and polygons from the [sourceLayer] in the given [source] as lines and outlines. If nothing else is specified, these will be black lines of 1 dp width.",
        ),
        LayerSpecConfig(
          specType = "raster",
          kotlinName = "RasterLayer",
          sourceType = "RasterSource",
          hasSourceLayer = false,
          baseBuilder = "LayerBuilder",
          doc = "Raster map textures such as satellite imagery.",
        ),
        LayerSpecConfig(
          specType = "symbol",
          kotlinName = "SymbolLayer",
          sourceType = "VectorSource",
          hasSourceLayer = true,
          baseBuilder = "VectorLayerBuilder",
          doc =
            "A symbol layer draws data from the [sourceLayer] in the given [source] as icons and/or text labels.",
        ),
      )
      .associateBy { it.specType }

  private data class MappedProperty(
    val section: String, // "layout" or "paint"
    val specName: String,
    val kotlinName: String,
    val kotlinType: String,
    val defaultExpr: String,
    val doc: String,
    val hasTransition: Boolean,
    val unitsArg: String? = null,
    val imports: Set<String> = emptySet(),
    val isFillOutlineCascade: Boolean = false,
  )

  private fun generateLayers() {
    val specLayerTypes = specMap(specMap(spec, "layer"), "type").let { specMap(it, "values") }.keys
    for (specType in specLayerTypes) {
      check(specType in layerConfigs) {
        "Unmapped style-spec layer type: '$specType'. Add it to GenerateStyleSpec.kt."
      }
    }

    for (specType in specLayerTypes.sorted()) {
      val config = layerConfigs.getValue(specType)
      val props = mutableListOf<MappedProperty>()
      for (kind in listOf("layout", "paint")) {
        val sectionKey = "${kind}_$specType"
        val table = optMap(spec, sectionKey) ?: continue
        for ((propName, rawEntry) in table) {
          if (propName == "visibility") continue
          // `raster` lists both `raster-resampling` and alias `resampling`; emit only
          // `raster-resampling`.
          if (specType == "raster" && propName == "resampling") continue
          @Suppress("UNCHECKED_CAST") val entry = rawEntry as? Map<String, Any?> ?: continue
          props += mapLayerProperty(specType, kind, sectionKey, propName, entry)
        }
      }
      files["org/maplibre/compose/layer/${config.kotlinName}.kt"] = renderLayerFile(config, props)
    }
  }

  private fun mapLayerProperty(
    layerType: String,
    kind: String,
    sectionKey: String,
    specName: String,
    entry: Map<String, Any?>,
  ): MappedProperty {
    val kotlinName = propertyKotlinName(layerType, specName)
    val type = entry["type"] as String
    val units = entry["units"] as? String
    val hasTransition = entry["transition"] == true
    val rawDefault = entry["default"]
    val doc = buildPropertyDoc(entry)
    val imports = linkedSetOf<String>()
    if (hasTransition) imports += "org.maplibre.compose.style.TransitionOptions"

    // Special cases that carry Compose-specific ergonomics.
    if (layerType == "fill" && specName == "fill-outline-color") {
      imports += "org.maplibre.compose.expression.value.ColorValue"
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<ColorValue>",
        defaultExpr = "color",
        doc = doc,
        hasTransition = hasTransition,
        imports = imports,
        isFillOutlineCascade = true,
      )
    }
    if (layerType == "heatmap" && specName == "heatmap-color") {
      imports += "org.maplibre.compose.expression.value.ColorValue"
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<ColorValue>",
        defaultExpr = "LayerDefaults.HeatmapColors",
        doc = doc,
        hasTransition = hasTransition,
        imports = imports,
      )
    }
    if (layerType == "color-relief" && specName == "color-relief-color") {
      imports += "org.maplibre.compose.expression.value.ColorValue"
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<ColorValue>",
        defaultExpr = "LayerDefaults.ColorReliefColors",
        doc = doc,
        hasTransition = hasTransition,
        imports = imports,
      )
    }
    if (layerType == "symbol" && specName == "text-font") {
      imports += "org.maplibre.compose.expression.value.ListValue"
      imports += "org.maplibre.compose.expression.value.StringValue"
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<ListValue<StringValue>>",
        defaultExpr = "LayerDefaults.FontNames",
        doc = doc,
        hasTransition = hasTransition,
        imports = imports,
      )
    }
    if (layerType == "symbol" && specName == "text-size") {
      imports += "androidx.compose.ui.unit.em"
      imports += "org.maplibre.compose.expression.dsl.const"
      imports += "org.maplibre.compose.expression.value.TextUnitValue"
      val textSizeDoc =
        """
        Font size in SP or EM relative to 16sp. The expression may use feature properties.

        Ignored if [textField] is not specified.

        **Important:** If [textSize] depends on [zoom][org.maplibre.compose.expression.dsl.zoom],
        define the other text-unit properties ([textLetterSpacing], [textOffset], and so on) in EM
        units, not SP or DP. SP and DP values depend on the text size, and MapLibre accepts
        [zoom][org.maplibre.compose.expression.dsl.zoom] only as the input of a top-level
        [step][org.maplibre.compose.expression.dsl.step] or
        [interpolate][org.maplibre.compose.expression.dsl.interpolate].
        """
          .trimIndent()
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<TextUnitValue>",
        defaultExpr = "const(1.em)",
        doc = textSizeDoc,
        hasTransition = hasTransition,
        unitsArg = "contextWithDpTextSize",
        imports = imports,
      )
    }
    if (layerType == "symbol" && specName == "icon-offset") {
      imports += "androidx.compose.ui.unit.DpOffset"
      imports += "org.maplibre.compose.expression.dsl.const"
      imports += "org.maplibre.compose.expression.value.DpOffsetValue"
      return MappedProperty(
        section = kind,
        specName = specName,
        kotlinName = kotlinName,
        kotlinType = "Expression<DpOffsetValue>",
        defaultExpr = "const(DpOffset.Zero)",
        doc = doc,
        hasTransition = hasTransition,
        imports = imports,
      )
    }

    return mapStandardExpressionProperty(
      section = kind,
      sectionKey = sectionKey,
      specName = specName,
      kotlinName = kotlinName,
      type = type,
      units = units,
      entry = entry,
      rawDefault = rawDefault,
      doc = doc,
      hasTransition = hasTransition,
      imports = imports,
    )
  }

  private fun mapStandardExpressionProperty(
    section: String,
    sectionKey: String,
    specName: String,
    kotlinName: String,
    type: String,
    units: String?,
    entry: Map<String, Any?>,
    rawDefault: Any?,
    doc: String,
    hasTransition: Boolean,
    imports: MutableSet<String>,
  ): MappedProperty {
    when (type) {
      "boolean" -> {
        imports += "org.maplibre.compose.expression.value.BooleanValue"
        val (ktType, def) =
          if (rawDefault != null) {
            imports += "org.maplibre.compose.expression.dsl.const"
            "Expression<BooleanValue>" to "const(${rawDefault as Boolean})"
          } else {
            "Expression<BooleanValue>?" to "null"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          ktType,
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "color" -> {
        imports += "org.maplibre.compose.expression.value.ColorValue"
        val (ktType, def) =
          if (rawDefault != null) {
            imports += "androidx.compose.ui.graphics.Color"
            imports += "org.maplibre.compose.expression.dsl.const"
            "Expression<ColorValue>" to "const(${formatColorLiteral(rawDefault as String)})"
          } else {
            "Expression<ColorValue>?" to "null"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          ktType,
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "colorArray" -> {
        imports += "org.maplibre.compose.expression.value.ColorOrListValue"
        val (ktType, def) =
          if (rawDefault != null) {
            imports += "androidx.compose.ui.graphics.Color"
            imports += "org.maplibre.compose.expression.dsl.const"
            "Expression<ColorOrListValue>" to "const(${formatColorLiteral(rawDefault as String)})"
          } else {
            "Expression<ColorOrListValue>?" to "null"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          ktType,
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "resolvedImage" -> {
        imports += "org.maplibre.compose.expression.value.ImageValue"
        return MappedProperty(
          section,
          specName,
          kotlinName,
          "Expression<ImageValue?>?",
          "null",
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "formatted" -> {
        imports += "org.maplibre.compose.expression.dsl.const"
        imports += "org.maplibre.compose.expression.value.FormattedValue"
        val def =
          if (rawDefault is String) "const(${quoteString(rawDefault)}).cast()"
          else "const(\"\").cast()"
        return MappedProperty(
          section,
          specName,
          kotlinName,
          "Expression<FormattedValue?>",
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "padding" -> {
        imports += "org.maplibre.compose.camera.DpPadding"
        imports += "org.maplibre.compose.expression.dsl.const"
        imports += "org.maplibre.compose.expression.value.DpPaddingValue"
        val nums =
          when (rawDefault) {
            is Number -> listOf(rawDefault)
            is List<*> -> rawDefault.filterIsInstance<Number>()
            else -> emptyList()
          }
        val (l, t, r, b) =
          when (nums.size) {
            1 -> listOf(nums[0], nums[0], nums[0], nums[0])
            2 -> listOf(nums[1], nums[0], nums[1], nums[0])
            4 -> listOf(nums[3], nums[0], nums[1], nums[2])
            else -> listOf(0, 0, 0, 0)
          }
        val def =
          if (
            l.toDouble() == 0.0 && t.toDouble() == 0.0 && r.toDouble() == 0.0 && b.toDouble() == 0.0
          ) {
            "const(DpPadding.Zero)"
          } else {
            imports += "androidx.compose.ui.unit.dp"
            "const(DpPadding(${formatDpNumber(l)}.dp, ${formatDpNumber(t)}.dp, ${formatDpNumber(r)}.dp, ${formatDpNumber(b)}.dp))"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          "Expression<DpPaddingValue>",
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "variableAnchorOffsetCollection" -> {
        imports += "org.maplibre.compose.expression.value.TextVariableAnchorOffsetValue"
        return MappedProperty(
          section,
          specName,
          kotlinName,
          "Expression<TextVariableAnchorOffsetValue>?",
          "null",
          doc,
          hasTransition,
          unitsArg = "contextWithEmTextSize",
          imports = imports,
        )
      }

      "number" -> {
        when (units) {
          "pixels" -> {
            imports += "org.maplibre.compose.expression.value.DpValue"
            val (ktType, def) =
              if (rawDefault != null) {
                imports += "androidx.compose.ui.unit.dp"
                imports += "org.maplibre.compose.expression.dsl.const"
                "Expression<DpValue>" to "const(${formatDpNumber(rawDefault as Number)}.dp)"
              } else {
                "Expression<DpValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          "ems" -> {
            imports += "org.maplibre.compose.expression.value.TextUnitValue"
            val (ktType, def) =
              if (rawDefault != null) {
                imports += "androidx.compose.ui.unit.em"
                imports += "org.maplibre.compose.expression.dsl.const"
                "Expression<TextUnitValue>" to
                  "const(${formatFloatLiteral(rawDefault as Number)}.em)"
              } else {
                "Expression<TextUnitValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              unitsArg = "contextWithEmTextSize",
              imports = imports,
            )
          }

          "milliseconds" -> {
            imports += "org.maplibre.compose.expression.value.MillisecondsValue"
            val (ktType, def) =
              if (rawDefault != null) {
                imports += "kotlin.time.Duration.Companion.milliseconds"
                imports += "org.maplibre.compose.expression.dsl.const"
                "Expression<MillisecondsValue>" to
                  "const(${(rawDefault as Number).toLong()}.milliseconds)"
              } else {
                "Expression<MillisecondsValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          else -> {
            imports += "org.maplibre.compose.expression.value.FloatValue"
            val (ktType, def) =
              if (rawDefault != null) {
                imports += "org.maplibre.compose.expression.dsl.const"
                "Expression<FloatValue>" to "const(${formatFloatLiteral(rawDefault as Number)})"
              } else {
                "Expression<FloatValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }
        }
      }

      "numberArray" -> {
        imports += "org.maplibre.compose.expression.value.FloatOrVectorValue"
        val (ktType, def) =
          if (rawDefault != null) {
            imports += "org.maplibre.compose.expression.dsl.const"
            "Expression<FloatOrVectorValue<Number>>" to
              "const(${formatFloatLiteral(rawDefault as Number)})"
          } else {
            "Expression<FloatOrVectorValue<Number>>?" to "null"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          ktType,
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "enum" -> {
        val enumName =
          checkNotNull(enumBySpecKey[sectionKey to specName]) {
            "Unmapped enum at $sectionKey.$specName"
          }
        imports += "org.maplibre.compose.expression.value.$enumName"
        val (ktType, def) =
          if (rawDefault != null) {
            imports += "org.maplibre.compose.expression.dsl.const"
            "Expression<$enumName>" to "const($enumName.${toPascalCase(rawDefault as String)})"
          } else {
            "Expression<$enumName>?" to "null"
          }
        return MappedProperty(
          section,
          specName,
          kotlinName,
          ktType,
          def,
          doc,
          hasTransition,
          imports = imports,
        )
      }

      "array" -> {
        val valueType = entry["value"] as? String
        val length = (entry["length"] as? Number)?.toInt()
        when {
          valueType == "number" && length == 2 && units == "pixels" -> {
            imports += "org.maplibre.compose.expression.value.DpOffsetValue"
            val (ktType, def) =
              if (rawDefault is List<*>) {
                imports += "androidx.compose.ui.unit.DpOffset"
                imports += "org.maplibre.compose.expression.dsl.const"
                val x = (rawDefault[0] as Number).toDouble()
                val y = (rawDefault[1] as Number).toDouble()
                if (x == 0.0 && y == 0.0) {
                  "Expression<DpOffsetValue>" to "const(DpOffset.Zero)"
                } else {
                  imports += "androidx.compose.ui.unit.dp"
                  "Expression<DpOffsetValue>" to
                    "const(DpOffset(${formatDpNumber(rawDefault[0] as Number)}.dp, ${formatDpNumber(rawDefault[1] as Number)}.dp))"
                }
              } else {
                "Expression<DpOffsetValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          valueType == "number" && length == 2 && units == "ems" -> {
            imports += "org.maplibre.compose.expression.value.TextUnitOffsetValue"
            val (ktType, def) =
              if (rawDefault is List<*>) {
                imports += "androidx.compose.ui.unit.em"
                imports += "org.maplibre.compose.expression.dsl.textOffset"
                "Expression<TextUnitOffsetValue>" to
                  "textOffset(${formatFloatLiteral(rawDefault[0] as Number)}.em, ${formatFloatLiteral(rawDefault[1] as Number)}.em)"
              } else {
                "Expression<TextUnitOffsetValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              unitsArg = "contextWithEmTextSize",
              imports = imports,
            )
          }

          valueType == "number" && length == 4 && units == "pixels" -> {
            imports += "org.maplibre.compose.expression.value.DpPaddingValue"
            val (ktType, def) =
              if (rawDefault is List<*>) {
                imports += "org.maplibre.compose.camera.DpPadding"
                imports += "org.maplibre.compose.expression.dsl.const"
                val nums = rawDefault.map { (it as Number).toDouble() }
                if (nums.all { it == 0.0 }) {
                  "Expression<DpPaddingValue>" to "const(DpPadding.Zero)"
                } else {
                  imports += "androidx.compose.ui.unit.dp"
                  val (t, r, b, l) = rawDefault.map { formatDpNumber(it as Number) }
                  "Expression<DpPaddingValue>" to "const(DpPadding($l.dp, $t.dp, $r.dp, $b.dp))"
                }
              } else {
                "Expression<DpPaddingValue>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          valueType == "number" -> {
            imports += "org.maplibre.compose.expression.value.VectorValue"
            val (ktType, def) =
              if (rawDefault is List<*>) {
                imports += "org.maplibre.compose.expression.dsl.const"
                val items = rawDefault.joinToString(", ") { formatFloatLiteral(it as Number) }
                "Expression<VectorValue<Number>>" to "const(listOf($items))"
              } else {
                "Expression<VectorValue<Number>>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          valueType == "enum" -> {
            val enumName =
              checkNotNull(enumBySpecKey[sectionKey to specName]) {
                "Unmapped array<enum> at $sectionKey.$specName"
              }
            imports += "org.maplibre.compose.expression.value.ListValue"
            imports += "org.maplibre.compose.expression.value.$enumName"
            val (ktType, def) =
              if (rawDefault is List<*>) {
                imports += "org.maplibre.compose.expression.dsl.const"
                val items =
                  rawDefault.joinToString(", ") { "$enumName.${toPascalCase(it as String)}" }
                "Expression<ListValue<$enumName>>" to "const(listOf($items))"
              } else {
                "Expression<ListValue<$enumName>>?" to "null"
              }
            return MappedProperty(
              section,
              specName,
              kotlinName,
              ktType,
              def,
              doc,
              hasTransition,
              imports = imports,
            )
          }

          else ->
            error(
              "Unsupported array value type '$valueType' (length=$length, units=$units) at $sectionKey.$specName",
            )
        }
      }

      else -> error("Unsupported style-spec property type '$type' at $sectionKey.$specName")
    }
  }

  private fun renderLayerFile(config: LayerSpecConfig, props: List<MappedProperty>): String {
    val isSymbol = config.specType == "symbol"
    val imports =
      linkedSetOf(
        "androidx.compose.runtime.Composable",
        "kotlinx.serialization.json.JsonPrimitive",
        "org.maplibre.compose.MaplibreComposable",
        "org.maplibre.compose.expression.Expression",
      )
    config.sourceType?.let { imports += "org.maplibre.compose.source.$it" }
    if (isSymbol) {
      imports += "androidx.compose.runtime.remember"
      imports += "org.maplibre.compose.expression.dsl.const"
      imports += "org.maplibre.compose.expression.internal.TextUnitContextExpression"
      imports += "org.maplibre.compose.expression.internal.UnitConversion"
      imports += "org.maplibre.compose.expression.value.TextUnitValue"
      imports += "org.maplibre.compose.style.internal.styleFontScale"
    }
    props.forEach { imports.addAll(it.imports) }

    val builderName = "${config.kotlinName}Builder"
    val sb = StringBuilder()
    sb.appendLine(
      "// Generated from the pinned MapLibre style specification (v8.json). Do not edit.",
    )
    sb.appendLine("package org.maplibre.compose.layer")
    sb.appendLine()
    for (imp in imports.sorted()) {
      sb.appendLine("import $imp")
    }
    sb.appendLine()

    if (isSymbol) {
      sb.appendLine("private const val AssumedSp = 16f // MapLibre's default text size")
      sb.appendLine()
      sb.appendLine("@Composable")
      sb.appendLine("private fun rememberDpContext() =")
      sb.appendLine("  LayerExpressionContext(")
      sb.appendLine("    emScale = UnitConversion(const(AssumedSp), styleFontScale()),")
      sb.appendLine("    spScale = styleFontScale(),")
      sb.appendLine("  )")
      sb.appendLine()
      sb.appendLine("@Composable")
      sb.appendLine(
        "private fun rememberEmContext(textSize: Expression<TextUnitValue>): LayerExpressionContext {",
      )
      sb.appendLine("  val textSizeSp =")
      sb.appendLine("    remember(textSize) {")
      sb.appendLine(
        "      TextUnitContextExpression(textSize, emScale = const(AssumedSp), spScale = const(1f))",
      )
      sb.appendLine("    }")
      sb.appendLine(
        "  val spScale = remember(textSizeSp) { UnitConversion(const(1f), textSizeSp.cast(), divide = true) }",
      )
      sb.appendLine("  return LayerExpressionContext(emScale = const(1f), spScale = spScale)")
      sb.appendLine("}")
      sb.appendLine()
    }

    sb.appendLine("/** Builder for styling and visibility properties of [${config.kotlinName}]. */")
    sb.appendLine("@MapLayerDsl")
    sb.appendLine("public class $builderName internal constructor() : ${config.baseBuilder}() {")

    for (prop in props) {
      if (prop.isFillOutlineCascade) {
        sb.appendLine("  private var customOutlineColor: Expression<ColorValue>? = null")
        sb.appendLine()
        sb.append(formatKDoc(prop.doc, indent = "  "))
        sb.appendLine("  public var ${prop.kotlinName}: Expression<ColorValue>")
        sb.appendLine("    get() = customOutlineColor ?: color")
        sb.appendLine("    set(value) {")
        sb.appendLine("      customOutlineColor = value")
        sb.appendLine("    }")
        sb.appendLine()
        if (prop.hasTransition) {
          sb.appendLine("  private var hasCustomOutlineColorTransition: Boolean = false")
          sb.appendLine("  private var customOutlineColorTransition: TransitionOptions? = null")
          sb.appendLine()
          sb.append(
            formatKDoc(
              "Timing for changes to [${prop.kotlinName}]. Defaults to [colorTransition], whether or not [${prop.kotlinName}] is set. Null uses the style's global transition.",
              indent = "  ",
            ),
          )
          sb.appendLine("  public var ${prop.kotlinName}Transition: TransitionOptions?")
          sb.appendLine(
            "    get() = if (hasCustomOutlineColorTransition) customOutlineColorTransition else colorTransition",
          )
          sb.appendLine("    set(value) {")
          sb.appendLine("      hasCustomOutlineColorTransition = true")
          sb.appendLine("      customOutlineColorTransition = value")
          sb.appendLine("    }")
          sb.appendLine()
        }
      } else {
        sb.append(formatKDoc(prop.doc, indent = "  "))
        sb.appendLine("  public var ${prop.kotlinName}: ${prop.kotlinType} = ${prop.defaultExpr}")
        sb.appendLine()
        if (prop.hasTransition) {
          sb.append(
            formatKDoc(
              "Timing for changes to [${prop.kotlinName}]. Null uses the style's global transition.",
              indent = "  ",
            ),
          )
          sb.appendLine("  public var ${prop.kotlinName}Transition: TransitionOptions? = null")
          sb.appendLine()
        }
      }
    }
    sb.appendLine("}")
    sb.appendLine()

    // Composable function
    val fnDoc = buildString {
      appendLine(config.doc)
      appendLine()
      appendLine("@param id Unique layer name.")
      if (config.sourceType != null) {
        appendLine("@param source Data source for this layer.")
      }
      if (config.hasSourceLayer) {
        appendLine("@param sourceLayer Layer to use from the given vector tile [source].")
      }
      append("@param block Configures the layer's properties on [$builderName].")
    }
    sb.append(formatKDoc(fnDoc))
    sb.appendLine("@Composable")
    sb.appendLine("@MaplibreComposable")
    sb.appendLine("public fun ${config.kotlinName}(")
    sb.appendLine("  id: String,")
    if (config.sourceType != null) {
      sb.appendLine("  source: ${config.sourceType},")
    }
    if (config.hasSourceLayer) {
      sb.appendLine("  sourceLayer: String = \"\",")
    }
    sb.appendLine("  block: $builderName.() -> Unit = {},")
    sb.appendLine(") {")
    sb.appendLine("  val config = $builderName().apply(block)")
    if (isSymbol) {
      sb.appendLine("  val contextWithDpTextSize = rememberDpContext()")
      sb.appendLine("  val contextWithEmTextSize = rememberEmContext(config.textSize)")
    }
    sb.appendLine("  Layer(")
    sb.appendLine("    id = id,")
    if (config.sourceType != null) {
      sb.appendLine("    source = source,")
    }
    sb.appendLine("    type = \"${config.specType}\",")
    sb.appendLine("  ) {")
    if (config.baseBuilder == "VectorLayerBuilder") {
      sb.appendLine("    featureInteractions = config.featureInteractions")
    }
    if (config.hasSourceLayer) {
      sb.appendLine("    root(\"source-layer\", JsonPrimitive(sourceLayer))")
    }
    sb.appendLine("    root(\"minzoom\", JsonPrimitive(config.minZoom))")
    sb.appendLine("    root(\"maxzoom\", JsonPrimitive(config.maxZoom))")
    if (config.baseBuilder == "VectorLayerBuilder") {
      sb.appendLine("    root(\"filter\", config.filter)")
    }
    sb.appendLine(
      "    layout(\"visibility\", JsonPrimitive(if (config.visible) \"visible\" else \"none\"))",
    )
    for (prop in props) {
      val unitsSuffix = prop.unitsArg?.let { ", units = $it" } ?: ""
      sb.appendLine(
        "    ${prop.section}(\"${prop.specName}\", config.${prop.kotlinName}$unitsSuffix)",
      )
      if (prop.hasTransition) {
        sb.appendLine(
          "    paintTransition(\"${prop.specName}\", config.${prop.kotlinName}Transition)",
        )
      }
    }
    sb.appendLine("  }")
    sb.appendLine("}")
    return sb.toString()
  }

  // ---------------------------------------------------------------------------
  // Style-root value types generation (Light, Sky, Terrain)
  // ---------------------------------------------------------------------------

  private fun generateRootOptions() {
    generateExpressionRootOptions(
      specSection = "light",
      kotlinName = "Light",
      supportsNone = false,
      classDoc =
        "The style's global light source, which shades extruded geometry such as a [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer].\n\n" +
          "The defaults match the style spec's `light` object. Each expression may use the zoom level.",
    )
    generateExpressionRootOptions(
      specSection = "sky",
      kotlinName = "Sky",
      supportsNone = true,
      classDoc =
        "The style's sky: the area above the horizon, the fog over 3D terrain, and the atmosphere around a globe.\n\n" +
          "The defaults match the style spec's `sky` object. Each expression may use the zoom level. Use [Sky.None] to explicitly clear a base style's sky.",
    )
    generateTerrain()
  }

  private fun generateExpressionRootOptions(
    specSection: String,
    kotlinName: String,
    supportsNone: Boolean,
    classDoc: String,
  ) {
    val table = specMap(spec, specSection)
    val props = mutableListOf<MappedProperty>()
    for ((propName, rawEntry) in table) {
      @Suppress("UNCHECKED_CAST") val entry = rawEntry as? Map<String, Any?> ?: continue
      val imports = linkedSetOf<String>()
      val hasTransition = entry["transition"] == true
      if (hasTransition) imports += "org.maplibre.compose.style.TransitionOptions"
      props +=
        mapStandardExpressionProperty(
          section = specSection,
          sectionKey = specSection,
          specName = propName,
          kotlinName = toCamelCase(propName),
          type = entry["type"] as String,
          units = entry["units"] as? String,
          entry = entry,
          rawDefault = entry["default"],
          doc = buildPropertyDoc(entry),
          hasTransition = hasTransition,
          imports = imports,
        )
    }

    val imports =
      linkedSetOf(
        "androidx.compose.runtime.Immutable",
        "kotlinx.serialization.json.JsonObject",
        "kotlinx.serialization.json.buildJsonObject",
        "org.maplibre.compose.expression.Expression",
        "org.maplibre.compose.map.MapOptionsDsl",
        "org.maplibre.compose.style.internal.putExpression",
      )
    if (supportsNone) {
      imports += "org.maplibre.compose.internal.formatToString"
    }
    if (props.any { it.hasTransition }) {
      imports += "org.maplibre.compose.style.internal.putTransition"
    }
    props.forEach { imports.addAll(it.imports) }

    val fullClassDoc = buildString {
      appendLine(classDoc)
      appendLine()
      for (prop in props) {
        appendLine("@property ${prop.kotlinName} ${prop.doc.lineSequence().first()}")
      }
      for (prop in props.filter { it.hasTransition }) {
        appendLine(
          "@property ${prop.kotlinName}Transition Timing for changes to [${prop.kotlinName}]. Null uses the style's global transition.",
        )
      }
    }
      .trimEnd()

    val transitionProps = props.filter { it.hasTransition }
    val allFieldNames =
      props.map { it.kotlinName } + transitionProps.map { "${it.kotlinName}Transition" }

    val sb = StringBuilder()
    sb.appendLine(
      "// Generated from the pinned MapLibre style specification (v8.json). Do not edit.",
    )
    sb.appendLine("package org.maplibre.compose.style")
    sb.appendLine()
    for (imp in
      imports
        .filterNot {
          it.startsWith("org.maplibre.compose.style.") &&
            it.substringAfter("org.maplibre.compose.style.").none { c -> c == '.' }
        }
        .sorted()) {
      sb.appendLine("import $imp")
    }
    sb.appendLine()
    sb.append(formatKDoc(fullClassDoc))
    sb.appendLine("@Immutable")
    if (supportsNone) {
      sb.appendLine("public class $kotlinName")
    } else {
      sb.appendLine("public data class $kotlinName")
    }
    sb.appendLine("private constructor(")
    for (prop in props) {
      val nullableType =
        if (prop.kotlinType.endsWith("?")) prop.kotlinType else "${prop.kotlinType}?"
      sb.appendLine("  public val ${prop.kotlinName}: $nullableType,")
    }
    for (prop in transitionProps) {
      sb.appendLine("  public val ${prop.kotlinName}Transition: TransitionOptions?,")
    }
    if (supportsNone) {
      sb.appendLine("  internal val isNone: Boolean,")
    }
    sb.appendLine(") {")
    sb.appendLine("  private constructor(")
    sb.appendLine("    builder: Builder,")
    sb.appendLine("  ) : this(")
    for (prop in props) {
      sb.appendLine("    ${prop.kotlinName} = builder.${prop.kotlinName},")
    }
    for (prop in transitionProps) {
      sb.appendLine("    ${prop.kotlinName}Transition = builder.${prop.kotlinName}Transition,")
    }
    if (supportsNone) {
      sb.appendLine("    isNone = false,")
    }
    sb.appendLine("  )")
    sb.appendLine()
    sb.appendLine("  /** Builds a [$kotlinName] starting from [from] and applying [block]. */")
    sb.appendLine("  public constructor(")
    sb.appendLine("    from: $kotlinName = Standard,")
    sb.appendLine("    block: Builder.() -> Unit,")
    if (supportsNone) {
      sb.appendLine("  ) : this(Builder(if (from.isNone) null else from).apply(block))")
    } else {
      sb.appendLine("  ) : this(Builder(from).apply(block))")
    }
    sb.appendLine()
    sb.appendLine("  /** Mutable builder for [$kotlinName]. */")
    sb.appendLine("  @MapOptionsDsl")
    sb.appendLine("  public class Builder internal constructor(from: $kotlinName?) {")
    for (prop in props) {
      val nullableType =
        if (prop.kotlinType.endsWith("?")) prop.kotlinType else "${prop.kotlinType}?"
      sb.append(formatKDoc(prop.doc, indent = "    "))
      sb.appendLine("    public var ${prop.kotlinName}: $nullableType =")
      sb.appendLine("      if (from != null) from.${prop.kotlinName} else ${prop.defaultExpr}")
      sb.appendLine()
    }
    for (prop in transitionProps) {
      sb.appendLine(
        "    /** Timing for changes to [${prop.kotlinName}]. Null uses the style's global transition. */",
      )
      sb.appendLine(
        "    public var ${prop.kotlinName}Transition: TransitionOptions? = from?.${prop.kotlinName}Transition",
      )
      sb.appendLine()
    }
    sb.appendLine("  }")
    sb.appendLine()
    if (supportsNone) {
      sb.appendLine("  override fun equals(other: Any?): Boolean {")
      sb.appendLine("    if (this === other) return true")
      sb.appendLine("    if (other !is $kotlinName) return false")
      sb.appendLine("    if (isNone != other.isNone) return false")
      sb.appendLine("    if (isNone) return true")
      for (name in allFieldNames) {
        sb.appendLine("    if ($name != other.$name) return false")
      }
      sb.appendLine("    return true")
      sb.appendLine("  }")
      sb.appendLine()
      sb.appendLine("  override fun hashCode(): Int {")
      sb.appendLine("    if (isNone) return 0")
      sb.appendLine("    var result = 1")
      for (name in allFieldNames) {
        sb.appendLine("    result = 31 * result + ($name?.hashCode() ?: 0)")
      }
      sb.appendLine("    return result")
      sb.appendLine("  }")
      sb.appendLine()
      sb.appendLine("  override fun toString(): String =")
      sb.appendLine("    if (isNone) \"$kotlinName.None\"")
      sb.appendLine("    else")
      sb.appendLine("      formatToString(")
      sb.appendLine("        \"$kotlinName\",")
      for (name in allFieldNames) {
        sb.appendLine("        \"$name\" to $name,")
      }
      sb.appendLine("      )")
      sb.appendLine()
    }
    sb.appendLine("  public companion object {")
    sb.appendLine("    /** The default $specSection matching the MapLibre style specification. */")
    sb.appendLine("    public val Standard: $kotlinName = $kotlinName(Builder(from = null))")
    if (supportsNone) {
      sb.appendLine()
      sb.appendLine(
        "    /** Explicitly removes the style's $specSection, even when the base style declares one. */",
      )
      sb.appendLine("    public val None: $kotlinName =")
      sb.appendLine("      $kotlinName(")
      for (prop in props) {
        sb.appendLine("        ${prop.kotlinName} = null,")
      }
      for (prop in transitionProps) {
        sb.appendLine("        ${prop.kotlinName}Transition = null,")
      }
      sb.appendLine("        isNone = true,")
      sb.appendLine("      )")
    }
    sb.appendLine("  }")
    sb.appendLine()
    if (supportsNone) {
      sb.appendLine("  internal fun toJson(): JsonObject? =")
      sb.appendLine("    if (isNone) null")
      sb.appendLine("    else")
      sb.appendLine("      buildJsonObject {")
      for (prop in props) {
        sb.appendLine("        putExpression(\"${prop.specName}\", ${prop.kotlinName})")
      }
      for (prop in transitionProps) {
        sb.appendLine("        putTransition(\"${prop.specName}\", ${prop.kotlinName}Transition)")
      }
      sb.appendLine("      }")
    } else {
      sb.appendLine("  internal fun toJson(): JsonObject = buildJsonObject {")
      for (prop in props) {
        sb.appendLine("    putExpression(\"${prop.specName}\", ${prop.kotlinName})")
      }
      for (prop in transitionProps) {
        sb.appendLine("    putTransition(\"${prop.specName}\", ${prop.kotlinName}Transition)")
      }
      sb.appendLine("  }")
    }
    sb.appendLine("}")

    files["org/maplibre/compose/style/$kotlinName.kt"] = sb.toString()
  }

  private fun generateTerrain() {
    val table = specMap(spec, "terrain")
    val nonSourceEntries = table.entries.filter { (k, v) -> k != "source" && v is Map<*, *> }
    for ((k, v) in nonSourceEntries) {
      val type = (v as Map<*, *>)["type"] as? String
      check(type == "number") {
        "Unsupported style-spec terrain property '$k' of type '$type'. Update GenerateStyleSpec.kt."
      }
    }

    data class TerrainProp(
      val specName: String,
      val kotlinName: String,
      val defaultFloat: String,
      val min: Double?,
      val doc: String,
    )

    val props = nonSourceEntries.map { (k, v) ->
      @Suppress("UNCHECKED_CAST") val entry = v as Map<String, Any?>
      TerrainProp(
        specName = k,
        kotlinName = toCamelCase(k),
        defaultFloat = formatFloatLiteral((entry["default"] as? Number) ?: 1.0),
        min = (entry["minimum"] as? Number)?.toDouble(),
        doc = buildPropertyDoc(entry),
      )
    }

    val sb = StringBuilder()
    sb.appendLine(
      "// Generated from the pinned MapLibre style specification (v8.json). Do not edit.",
    )
    sb.appendLine("package org.maplibre.compose.style")
    sb.appendLine()
    sb.appendLine("import androidx.compose.runtime.Immutable")
    sb.appendLine("import kotlinx.serialization.json.JsonObject")
    sb.appendLine("import kotlinx.serialization.json.buildJsonObject")
    sb.appendLine("import kotlinx.serialization.json.put")
    sb.appendLine("import org.maplibre.compose.internal.formatToString")
    sb.appendLine("import org.maplibre.compose.map.MapOptionsDsl")
    sb.appendLine("import org.maplibre.compose.source.RasterDemTileSource")
    sb.appendLine("import org.maplibre.compose.style.internal.TerrainDefinition")
    sb.appendLine()
    val classDoc = buildString {
      appendLine(
        "The style's 3D terrain configuration, matching the style spec's `terrain` object.",
      )
      appendLine()
      appendLine(
        "Pass a [RasterDemTileSource] to automatically install and manage the elevation source while this terrain is active, or pass a base style's DEM source ID directly. Use [Terrain.None] to explicitly disable terrain even when the base style declares one.",
      )
      appendLine()
      appendLine(
        "@property sourceId ID of the raster DEM source supplying elevation, or null for [Terrain.None].",
      )
      for (prop in props) {
        appendLine("@property ${prop.kotlinName} ${prop.doc.lineSequence().first()}")
      }
    }
      .trimEnd()
    sb.append(formatKDoc(classDoc))
    sb.appendLine("@Immutable")
    sb.appendLine("public class Terrain")
    sb.appendLine("private constructor(")
    sb.appendLine("  public val sourceId: String?,")
    sb.appendLine("  internal val source: RasterDemTileSource?,")
    for (prop in props) {
      sb.appendLine("  public val ${prop.kotlinName}: Float,")
    }
    sb.appendLine("  internal val isNone: Boolean,")
    sb.appendLine(") {")
    sb.appendLine("  init {")
    sb.appendLine("    if (!isNone) {")
    sb.appendLine(
      "      require(!sourceId.isNullOrBlank()) { \"Terrain sourceId must not be blank\" }",
    )
    for (prop in props) {
      val minCheck = prop.min?.let { " && ${prop.kotlinName} >= ${formatFloatLiteral(it)}" } ?: ""
      val minText = prop.min?.let { " and at least $it" } ?: ""
      sb.appendLine("      require(${prop.kotlinName}.isFinite()$minCheck) {")
      sb.appendLine(
        "        \"Terrain ${prop.kotlinName} must be finite$minText, was $${prop.kotlinName}\"",
      )
      sb.appendLine("      }")
    }
    sb.appendLine("    }")
    sb.appendLine("  }")
    sb.appendLine()
    sb.appendLine("  private constructor(")
    sb.appendLine("    sourceId: String,")
    sb.appendLine("    source: RasterDemTileSource?,")
    sb.appendLine("    builder: Builder,")
    sb.appendLine("  ) : this(")
    sb.appendLine("    sourceId = sourceId,")
    sb.appendLine("    source = source,")
    for (prop in props) {
      sb.appendLine("    ${prop.kotlinName} = builder.${prop.kotlinName},")
    }
    sb.appendLine("    isNone = false,")
    sb.appendLine("  )")
    sb.appendLine()
    sb.appendLine("  /** Creates 3D terrain raised from [source] with the settings in [block]. */")
    sb.appendLine("  public constructor(")
    sb.appendLine("    source: RasterDemTileSource,")
    sb.appendLine("    block: Builder.() -> Unit = {},")
    sb.appendLine("  ) : this(source.id, source, Builder(from = null).apply(block))")
    sb.appendLine()
    sb.appendLine(
      "  /** Creates 3D terrain raised from the DEM source [sourceId] with the settings in [block]. */",
    )
    sb.appendLine("  public constructor(")
    sb.appendLine("    sourceId: String,")
    sb.appendLine("    block: Builder.() -> Unit = {},")
    sb.appendLine("  ) : this(sourceId, null, Builder(from = null).apply(block))")
    sb.appendLine()
    sb.appendLine("  /** Mutable builder for [Terrain]. */")
    sb.appendLine("  @MapOptionsDsl")
    sb.appendLine("  public class Builder internal constructor(from: Terrain?) {")
    for (prop in props) {
      sb.append(formatKDoc(prop.doc, indent = "    "))
      sb.appendLine(
        "    public var ${prop.kotlinName}: Float = if (from != null && !from.isNone) from.${prop.kotlinName} else ${prop.defaultFloat}",
      )
      sb.appendLine()
    }
    sb.appendLine("  }")
    sb.appendLine()
    sb.appendLine("  override fun equals(other: Any?): Boolean {")
    sb.appendLine("    if (this === other) return true")
    sb.appendLine("    if (other !is Terrain) return false")
    sb.appendLine("    if (isNone != other.isNone) return false")
    sb.appendLine("    if (isNone) return true")
    sb.appendLine("    if (sourceId != other.sourceId) return false")
    sb.appendLine("    if (source?.definition != other.source?.definition) return false")
    for (prop in props) {
      sb.appendLine("    if (${prop.kotlinName} != other.${prop.kotlinName}) return false")
    }
    sb.appendLine("    return true")
    sb.appendLine("  }")
    sb.appendLine()
    sb.appendLine("  override fun hashCode(): Int {")
    sb.appendLine("    if (isNone) return 0")
    sb.appendLine("    var result = sourceId.hashCode()")
    sb.appendLine("    result = 31 * result + (source?.definition?.hashCode() ?: 0)")
    for (prop in props) {
      sb.appendLine("    result = 31 * result + ${prop.kotlinName}.hashCode()")
    }
    sb.appendLine("    return result")
    sb.appendLine("  }")
    sb.appendLine()
    sb.appendLine("  override fun toString(): String =")
    sb.appendLine("    if (isNone) \"Terrain.None\"")
    sb.appendLine("    else")
    sb.appendLine("      formatToString(")
    sb.appendLine("        \"Terrain\",")
    sb.appendLine("        \"sourceId\" to sourceId,")
    for (prop in props) {
      sb.appendLine("        \"${prop.kotlinName}\" to ${prop.kotlinName},")
    }
    sb.appendLine("      )")
    sb.appendLine()
    sb.appendLine("  public companion object {")
    sb.appendLine(
      "    /** Explicitly disables 3D terrain, even when the base style declares one. */",
    )
    sb.appendLine("    public val None: Terrain =")
    sb.appendLine("      Terrain(")
    sb.appendLine("        sourceId = null,")
    sb.appendLine("        source = null,")
    for (prop in props) {
      sb.appendLine("        ${prop.kotlinName} = ${prop.defaultFloat},")
    }
    sb.appendLine("        isNone = true,")
    sb.appendLine("      )")
    sb.appendLine("  }")
    sb.appendLine()
    sb.appendLine("  internal fun toJson(): JsonObject? =")
    sb.appendLine("    if (isNone) null")
    sb.appendLine("    else")
    sb.appendLine("      buildJsonObject {")
    sb.appendLine("        put(\"source\", requireNotNull(sourceId))")
    for (prop in props) {
      sb.appendLine("        put(\"${prop.specName}\", ${prop.kotlinName})")
    }
    sb.appendLine("      }")
    sb.appendLine()
    sb.appendLine("  internal fun toDefinition(): TerrainDefinition? =")
    sb.appendLine(
      "    toJson()?.let { TerrainDefinition(sourceId = requireNotNull(sourceId), value = it) }",
    )
    sb.appendLine("}")

    files["org/maplibre/compose/style/Terrain.kt"] = sb.toString()
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  @Suppress("UNCHECKED_CAST")
  private fun specMap(parent: Map<String, Any?>, key: String): Map<String, Any?> =
    checkNotNull(parent[key] as? Map<String, Any?>) { "Missing map '$key' in v8.json" }

  @Suppress("UNCHECKED_CAST")
  private fun optMap(parent: Map<String, Any?>, key: String): Map<String, Any?>? =
    parent[key] as? Map<String, Any?>

  private fun propertyKotlinName(layerType: String, specName: String): String {
    val prefix = "$layerType-"
    val stripped = if (specName.startsWith(prefix)) specName.removePrefix(prefix) else specName
    return toCamelCase(stripped)
  }

  private fun toPascalCase(kebab: String): String =
    kebab
      .split('-', '_')
      .filter { it.isNotEmpty() }
      .joinToString("") { part ->
        part.replaceFirstChar { it.uppercaseChar() }
      }

  private fun toCamelCase(kebab: String): String {
    val pascal = toPascalCase(kebab)
    return pascal.replaceFirstChar { it.lowercaseChar() }
  }

  private fun formatFloatLiteral(n: Number): String {
    val d = n.toDouble()
    val s = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
    return "${s}f"
  }

  private fun formatDpNumber(n: Number): String {
    val d = n.toDouble()
    return if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
  }

  private fun formatColorLiteral(css: String): String {
    val trimmed = css.trim()
    when (trimmed.lowercase()) {
      "#000000" -> return "Color.Black"
      "#ffffff" -> return "Color.White"
      "rgba(0, 0, 0, 0)" -> return "Color.Transparent"
    }
    if (trimmed.startsWith("#") && trimmed.length == 7) {
      val hex = trimmed.substring(1).uppercase()
      return "Color(0xFF$hex)"
    }
    error("Unsupported CSS color default in v8.json: '$css'")
  }

  private fun quoteString(s: String): String =
    "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

  private fun buildPropertyDoc(entry: Map<String, Any?>): String {
    val base = sanitizeDoc(entry["doc"] as? String ?: "Style specification property.")
    val notes = mutableListOf<String>()
    val min = entry["minimum"]
    val max = entry["maximum"]
    if (min != null && max != null) {
      notes += "Valid range: `[$min..$max]`."
    } else if (min != null) {
      notes += "Minimum value: `$min`."
    }
    @Suppress("UNCHECKED_CAST") val expr = entry["expression"] as? Map<String, Any?>
    @Suppress("UNCHECKED_CAST") val params = expr?.get("parameters") as? List<String>
    if (params != null) {
      val extras = params.filter { it != "zoom" }
      if (extras.isNotEmpty()) {
        notes += "The expression may use ${extras.joinToString(", ") { "`$it`" }}."
      }
    }
    return if (notes.isEmpty()) base else "$base\n\n${notes.joinToString(" ")}"
  }

  private fun sanitizeDoc(raw: String): String {
    var text = raw.trim()
    // Remove relative markdown images such as `![...](assets/...)`.
    text = text.replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), "")
    // Turn relative style-spec markdown links `[label](relative)` into plain labels.
    text =
      text.replace(Regex("\\[([^\\]]+)\\]\\((?!https?://)([^)]+)\\)")) { match ->
        match.groupValues[1]
      }
    // Avoid accidental KDoc link resolution on bare `[...]` outside code spans.
    val parts = text.split('`')
    text =
      parts
        .mapIndexed { idx, part ->
          if (idx % 2 == 1) part
          else part.replace(Regex("\\[([^\\]\\n]+)\\](?!\\()")) { "`[${it.groupValues[1]}]`" }
        }
        .joinToString("`")
    text = text.replace("*/", "* /")
    // Collapse excess blank lines.
    text = text.replace(Regex("\n{3,}"), "\n\n").trim()
    return text.ifEmpty { "Style specification property." }
  }

  private fun formatKDoc(doc: String, indent: String = ""): String {
    val lines = doc.lines().map { it.trimEnd() }
    return if (lines.size == 1 && indent.length + lines[0].length + 9 <= 100) {
      "$indent/** ${lines[0]} */\n"
    } else {
      buildString {
        appendLine("$indent/**")
        for (line in lines) {
          if (line.isEmpty()) appendLine("$indent *") else appendLine("$indent * $line")
        }
        appendLine("$indent */")
      }
    }
  }
}
