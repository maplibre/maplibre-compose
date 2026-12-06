package org.maplibre.compose.expression.dsl

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ColorOrListValue
import org.maplibre.compose.expression.value.LayerBlend
import org.maplibre.compose.expression.value.LineCap
import org.maplibre.compose.expression.value.ListValue
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.expression.value.ProjectionValue
import org.maplibre.compose.expression.value.TextRotationAlignment
import org.maplibre.compose.style.ProjectionTransition

class EnumValueTest {
  @Test
  fun named_values_compile_to_style_strings() {
    val cap: Expression<LineCap> = const(LineCap.Round)
    assertEquals("\"round\"", styleJson(cap))
    assertEquals("\"viewport-glyph\"", styleJson(const(TextRotationAlignment.ViewportGlyph)))
  }

  @Test
  fun lists_keep_the_concrete_style_type() {
    val caps: Expression<ListValue<LineCap>> = const(LineCap.entries)
    assertEquals("""["literal",["butt","round","square"]]""", styleJson(caps))
  }

  @Test
  fun dynamic_inputs_select_typed_outputs_with_an_explicit_fallback() {
    val cap: Expression<LineCap> =
      match(
        input = feature["cap"],
        branch("round", const(LineCap.Round)),
        branch("square", const(LineCap.Square)),
        fallback = const(LineCap.Butt),
      )
    assertEquals(
      """["match",["get","cap"],"round","round","square","square","butt"]""",
      styleJson(cap),
    )
  }

  @Test
  fun assertions_take_the_type_from_the_companion_and_check_fallbacks_in_order() {
    val cap: Expression<LineCap> =
      feature["cap"].asEnum(LineCap, feature["fallback"], const(LineCap.Round))
    val values = """["literal",["butt","round","square"]]"""
    assertEquals(
      """["string",["case",["in",["get","cap"],$values],["get","cap"],""" +
        """["in",["get","fallback"],$values],["get","fallback"],""" +
        """["in","round",$values],"round",null]]""",
      styleJson(cap),
    )
  }

  @Test
  fun projections_keep_their_string_and_transition_encodings() {
    val projection: Expression<ProjectionValue> = const(ProjectionType.VerticalPerspective)
    assertEquals("\"vertical-perspective\"", styleJson(projection))
    assertEquals("\"identity\"", styleJson(const(ProjectionType.Identity)))
    assertEquals("\"EPSG:3413\"", styleJson(const(ProjectionType.custom("EPSG:3413"))))
    assertFailsWith<IllegalArgumentException> { ProjectionType.custom("custom") }
    assertFailsWith<IllegalArgumentException> { ProjectionType.custom("") }
    assertEquals(
      """["vertical-perspective","mercator",0.5]""",
      styleJson(
        const(
          ProjectionTransition(ProjectionType.VerticalPerspective, ProjectionType.Mercator, 0.5f),
        ),
      ),
    )
  }

  @Test
  fun layer_blend_modes_compile_to_style_strings() {
    assertEquals(17, LayerBlend.entries.size)
    assertEquals("\"normal\"", styleJson(const(LayerBlend.Normal)))
    assertEquals("\"multiply\"", styleJson(const(LayerBlend.Multiply)))
    assertEquals("\"color-dodge\"", styleJson(const(LayerBlend.ColorDodge)))
    assertEquals("\"luminosity\"", styleJson(const(LayerBlend.Luminosity)))
  }

  @Test
  fun color_lists_compile_for_color_or_list_properties() {
    val colors: Expression<ColorOrListValue> = const(listOf(Color.Red, Color.Blue))
    assertEquals(
      """["literal",["rgba(255, 0, 0, 1)","rgba(0, 0, 255, 1)"]]""",
      styleJson(colors),
    )
  }

  @Test
  fun camera_inputs_and_oklab_oklch_ramps_compile_to_spec_expressions() {
    assertEquals("""["pitch"]""", styleJson(pitch()))
    assertEquals("""["bearing"]""", styleJson(bearing()))
    assertEquals(
      """["interpolate-oklab",["linear"],["zoom"],0,"rgba(255, 0, 0, 1)",10,"rgba(0, 0, 255, 1)"]""",
      styleJson(
        interpolateOklab(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue)),
      ),
    )
    assertEquals(
      """["interpolate-oklch",["linear"],["zoom"],0,"rgba(255, 0, 0, 1)",10,"rgba(0, 0, 255, 1)"]""",
      styleJson(
        interpolateOklch(linear(), zoom(), 0f to const(Color.Red), 10f to const(Color.Blue)),
      ),
    )
  }
}
