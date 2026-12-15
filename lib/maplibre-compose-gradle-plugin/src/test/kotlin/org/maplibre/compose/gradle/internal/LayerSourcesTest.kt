package org.maplibre.compose.gradle.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayerSourcesTest {
  /** What the schema program prints for a layer with one property of each type. */
  private val schemaJson =
    """
    {"layers":[{"type":"com.example.heat-map","input":"geometry-tiles","properties":[
      {"name":"heat-radius","scope":"paint","dataDriven":true,"transitions":true,"type":"float","value":5},
      {"name":"heat-offset","scope":"paint","dataDriven":false,"transitions":true,"type":"vec2","value":[1.5,-2]},
      {"name":"heat-color","scope":"paint","dataDriven":false,"transitions":true,"type":"color","value":[1,0.5,0,0.25]},
      {"name":"heat-visible","scope":"layout","dataDriven":false,"transitions":false,"type":"bool","value":true},
      {"name":"heat-mode","scope":"layout","dataDriven":false,"transitions":false,"type":"enum","variants":["map","viewport-y"],"value":"viewport-y"},
      {"name":"heat-label","scope":"layout","dataDriven":false,"transitions":false,"type":"string","value":"a \"b\" ${'$'}c\nline2"},
      {"name":"heat-bearing","scope":"paint","dataDriven":false,"transitions":true,"type":"rotation","value":90},
      {"name":"heat-anchor","scope":"paint","dataDriven":false,"transitions":true,"type":"lat-lng","value":[48.5,-122.25]},
      {"name":"heat-model","scope":"layout","dataDriven":false,"transitions":false,"type":"resource","value":""}
    ]},{"type":"com.example.sky","input":"frame","properties":[]}]}
    """
      .trimIndent()

  private val layers = parseLayerSchemas(schemaJson)
  private val heat = layerSource("com.example.map", layers[0], setOf("heat-radius", "heat-offset"))

  @Test
  fun layer_and_builder_are_named_after_the_last_segment_of_the_type() {
    assertEquals("HeatMap", layerBaseName("com.example.heat-map"))
    assertTrue("internal fun HeatMapLayer(" in heat, heat)
    assertTrue("internal class HeatMapLayerBuilder : LayerBuilder()" in heat, heat)
    assertTrue("Layer(id = id, type = \"com.example.heat-map\", source = source)" in heat, heat)
  }

  @Test
  fun property_names_drop_the_word_every_property_shares() {
    val names = propertyNames(layers[0].properties)
    assertEquals("radius", names["heat-radius"])
    // `visible` is a property of every layer builder, so this one keeps its full name.
    assertEquals("heatVisible", names["heat-visible"])

    val mixed =
      propertyNames(
        listOf(
          layers[0].properties[0],
          layers[0].properties[0].copy(name = "is"),
          layers[0].properties[0].copy(name = "glow-size"),
        ),
      )
    assertEquals("heatRadius", mixed["heat-radius"])
    assertEquals("`is`", mixed["is"])
  }

  @Test
  fun properties_get_the_expression_type_and_default_of_their_value_type() {
    assertTrue("var radius: Expression<DpValue> = const(5.dp)" in heat, heat)
    assertTrue(
      "var offset: Expression<DpOffsetValue> = const(DpOffset(1.5.dp, -2.dp))" in heat,
      heat,
    )
    assertTrue("const(Color(red = 1f, green = 0.5f, blue = 0f, alpha = 0.25f))" in heat, heat)
    assertTrue("var heatVisible: Expression<BooleanValue> = const(true)" in heat, heat)
    assertTrue(
      "var label: Expression<StringValue> = const(\"a \\\"b\\\" \\${'$'}c\\nline2\")" in heat,
      heat,
    )
    assertTrue("var bearing: Expression<FloatValue> = const(90f)" in heat, heat)
    assertTrue(
      "var anchor: Position = Position(longitude = -122.25, latitude = 48.5)" in heat,
      heat,
    )
    assertTrue("var model: String = \"\"" in heat, heat)

    val pixels = layerSource("com.example.map", layers[0], emptySet())
    assertTrue("var radius: Expression<FloatValue> = const(5f)" in pixels, pixels)
    assertTrue(
      "var offset: Expression<FloatOffsetValue> = const(Offset(1.5f, -2f))" in pixels,
      pixels,
    )
  }

  @Test
  fun enum_property_gets_a_typed_enum_value_class_and_companion() {
    assertTrue("@JvmInline" in heat, heat)
    assertTrue(
      "internal value class HeatMapMode private constructor(override val value: String) : EnumValue {" in
        heat,
      heat,
    )
    assertTrue("companion object : EnumType<HeatMapMode> {" in heat, heat)
    assertTrue("val ViewportY: HeatMapMode = HeatMapMode(\"viewport-y\")" in heat, heat)
    assertTrue("override val entries: List<HeatMapMode> = listOf(Map, ViewportY)" in heat, heat)
    assertTrue("var mode: Expression<HeatMapMode> = const(HeatMapMode.ViewportY)" in heat, heat)
  }

  @Test
  fun properties_are_set_in_their_section_and_only_transitioning_paint_gets_a_transition() {
    assertTrue("paint(\"heat-radius\", builder.radius)" in heat, heat)
    assertTrue("paintTransition(\"heat-radius\", builder.radiusTransition)" in heat, heat)
    assertTrue("layout(\"heat-mode\", builder.mode)" in heat, heat)
    assertFalse("modeTransition" in heat, heat)
    assertTrue("layout(\"heat-model\", JsonPrimitive(builder.model))" in heat, heat)
    assertTrue(
      "JsonPrimitive(builder.anchor.longitude), JsonPrimitive(builder.anchor.latitude)" in heat,
      heat,
    )
  }

  @Test
  fun only_a_layer_of_geometry_tiles_takes_a_source_layer_and_a_filter() {
    assertTrue("sourceLayer: String = \"\"" in heat, heat)
    assertTrue("var filter: Expression<BooleanValue>? = null" in heat, heat)

    val sky = layerSource("com.example.map", layers[1], emptySet())
    assertTrue("Layer(id = id, type = \"com.example.sky\")" in sky, sky)
    assertFalse("source" in sky.substringAfter("internal fun SkyLayer("), sky)
    assertFalse("filter" in sky, sky)
  }

  @Test
  fun dp_properties_must_name_number_or_vector_properties() {
    assertNull(dpPropertiesProblem(layers, setOf("heat-radius", "heat-offset")))
    val problem = dpPropertiesProblem(layers, setOf("heat-radius", "heat-color", "heat-size"))
    assertNotNull(problem)
    assertTrue("[heat-color, heat-size]" in problem, problem)
    assertTrue("[heat-bearing, heat-offset, heat-radius]" !in problem, problem)
    assertTrue("[heat-offset, heat-radius]" in problem, problem)
  }

  @Test
  fun schema_program_depends_on_the_plugin_sdk_that_the_crate_locks() {
    val cargoToml = "[package]\nname = \"example-map-plugin\"\n"
    val revision = "ed7821d6aedd9a5d7c55effb317f0b1966f77991"
    val lock =
      """
      [[package]]
      name = "mln-rs-plugin"
      version = "0.0.26"
      source = "git+https://github.com/maplibre/mln-rs?rev=$revision#$revision"

      [[package]]
      name = "mln-rs-plugin-c"
      version = "0.0.26"
      source = "git+https://github.com/maplibre/mln-rs?rev=other#0000000000000000000000000000000000000000"
      """
        .trimIndent()
    val manifest = schemaManifest("/app/plugin", cargoToml, lock)
    assertTrue(
      "plugin = { package = \"example-map-plugin\", path = \"/app/plugin\" }" in manifest,
      manifest,
    )
    assertTrue(
      "git = \"https://github.com/maplibre/mln-rs\", rev = \"$revision\"" in manifest,
      manifest,
    )

    val branchLock = lock.replace("?rev=$revision#$revision", "?branch=release%2Fstable#$revision")
    assertTrue(
      "git = \"https://github.com/maplibre/mln-rs\", branch = \"release/stable\"" in
        schemaManifest("/app/plugin", cargoToml, branchLock),
    )

    val literalPercentLock =
      lock.replace("?rev=$revision#$revision", "?branch=release%stable#$revision")
    assertTrue(
      "git = \"https://github.com/maplibre/mln-rs\", branch = \"release%stable\"" in
        schemaManifest("/app/plugin", cargoToml, literalPercentLock),
    )

    val defaultBranchLock = lock.replace("?rev=$revision#$revision", "#$revision")
    assertTrue(
      "mln_plugin = { package = \"mln-rs-plugin\", git = \"https://github.com/maplibre/mln-rs\" }" in
        schemaManifest("/app/plugin", cargoToml, defaultBranchLock),
    )

    val registry = lock.replace(Regex("source = \"git[^\n]+"), "source = \"registry+https://x\"")
    assertTrue("version = \"=0.0.26\"" in schemaManifest("/app/plugin", cargoToml, registry))

    assertFailsWith<IllegalStateException> {
      schemaManifest("/app/plugin", cargoToml, "[[package]]\nname = \"mln-rs-plugin\"\n")
    }
  }
}
