package org.maplibre.compose.gradle.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayerSourcesTest {
  /** What `schema-host` prints for each property type. */
  private val schemaJson =
    """
    {"layers":[{"name":"com.example.heat-map","input":"geometry_tiles","properties":[
      {"name":"heat-radius","scope":"paint","data_driven":true,"default":{"type":"float","value":5}},
      {"name":"heat-offset","scope":"paint","data_driven":false,"transitions":true,"default":{"type":"vec2","x":1.5,"y":-2}},
      {"name":"heat-color","scope":"paint","default":{"type":"color","r":1,"g":0.5,"b":0,"a":0.25}},
      {"name":"heat-visible","scope":"layout","default":{"type":"bool","value":true}},
      {"name":"heat-mode","scope":"layout","default":{"type":"enum","variants":["map","viewport-y"],"default_index":1}},
      {"name":"heat-label","scope":"layout","default":{"type":"string","value":"a \"b\" ${'$'}c\nline2"}},
      {"name":"heat-bearing","scope":"paint","default":{"type":"rotation_degrees","value":90}},
      {"name":"heat-anchor","scope":"paint","default":{"type":"lat_lng","latitude":48.5,"longitude":-122.25}},
      {"name":"heat-tints","scope":"paint","default":{"type":"map","value":{"type":"color","r":0,"g":0,"b":0,"a":0,"none":true}}},
      {"name":"heat-glow","scope":"paint","default":{"type":"color","r":0,"g":0,"b":0,"a":0,"none":true}},
      {"name":"heat-model","scope":"layout","default":{"type":"resource","default_url":""}}
    ]},{"name":"com.example.sky"}]}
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
    assertTrue("var model: Expression<StringValue> = const(\"\")" in heat, heat)
    assertTrue("var tints: Map<String, Expression<ColorValue>> = emptyMap()" in heat, heat)
    assertTrue("var glow: Expression<ColorValue>? = null" in heat, heat)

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
    assertTrue("layout(\"heat-model\", builder.model)" in heat, heat)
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

    val data =
      parseLayerSchemas(
        """{"layers":[{"name":"org.maplibre.mlnrs.plugin.clip","input":"geometry_data"}]}""",
      )
    val clip = layerSource("com.example.map", data[0], emptySet())
    assertTrue("source: Source," in clip, clip)
    assertTrue("sourceLayer: String = \"\"" in clip, clip)
    assertTrue("var filter: Expression<BooleanValue>? = null" in clip, clip)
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
  fun empty_enum_and_out_of_range_enum_default_fail_clearly() {
    val emptyEnum =
      parseLayerSchemas(
        """{"layers":[{"name":"com.example.bad","properties":[
          {"name":"bad-mode","scope":"layout","default":{"type":"enum","variants":[]}}
        ]}]}""",
      )
    assertFailsWith<IllegalArgumentException> {
      layerSource("com.example.map", emptyEnum[0], emptySet())
    }

    assertFailsWith<IllegalStateException> {
      parseLayerSchemas(
        """{"layers":[{"name":"com.example.bad","properties":[
          {"name":"bad-mode","scope":"layout","default":{"type":"enum","variants":["a"],"default_index":2}}
        ]}]}""",
      )
    }
  }

  @Test
  fun public_api_generates_explicit_public_declarations() {
    val publicHeat =
      layerSource(
        "com.example.map",
        layers[0],
        setOf("heat-radius"),
        publicApi = true,
        optInAnnotations = setOf("org.maplibre.compose.ExperimentalMaplibreComposeApi"),
      )
    assertTrue(
      "import org.maplibre.compose.ExperimentalMaplibreComposeApi" in publicHeat,
      publicHeat,
    )
    assertTrue("@Immutable\n@ExperimentalMaplibreComposeApi\n@JvmInline" in publicHeat, publicHeat)
    assertTrue("@ExperimentalMaplibreComposeApi\n@MapLayerDsl" in publicHeat, publicHeat)
    assertTrue("@ExperimentalMaplibreComposeApi\n@Composable" in publicHeat, publicHeat)
    assertTrue(
      "public value class HeatMapMode internal constructor(override val value: String) : EnumValue {" in
        publicHeat,
      publicHeat,
    )
    assertTrue("public companion object : EnumType<HeatMapMode> {" in publicHeat, publicHeat)
    assertTrue(
      "public class HeatMapLayerBuilder internal constructor() : LayerBuilder() {" in publicHeat,
      publicHeat,
    )
    assertTrue("public var radius: Expression<DpValue> = const(5.dp)" in publicHeat, publicHeat)
    assertTrue("public fun HeatMapLayer(" in publicHeat, publicHeat)
  }
}
