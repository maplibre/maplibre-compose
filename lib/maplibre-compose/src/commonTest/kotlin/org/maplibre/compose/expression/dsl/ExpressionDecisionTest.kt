package org.maplibre.compose.expression.dsl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.layer.CircleLayerBuilder

/** Compiles `case` and `match` expressions to their style-spec operators. */
class ExpressionDecisionTest {

  private fun json(expression: JsonElement): String = expression.toString()

  private fun compiled(expression: Expression<*>) = expression.compile(ExpressionContext.None)

  @Test
  fun case_with_no_branches_is_the_fallback() {
    assertEquals("\"fallback\"", json(compiled(case(fallback = const("fallback")))))
  }

  @Test
  fun case_with_one_branch_is_a_single_case() {
    assertEquals(
      """["case",true,"yes","no"]""",
      json(compiled(case(branch(const(true), const("yes")), fallback = const("no")))),
    )
  }

  @Test
  fun case_with_several_branches_is_one_case() {
    assertEquals(
      """["case",["==",["string",["get","icon"]],"1"],["image","one"],""" +
        """["==",["string",["get","icon"]],"2"],["image","two"],""" +
        """["==",["string",["get","icon"]],"3"],["image","three"],""" +
        """["image","fallback"]]""",
      json(compiled(iconCase())),
    )
  }

  @Test
  fun changing_caller_branches_does_not_change_literal_wrapping() {
    val branches = mutableListOf(branch(listOf("park", "forest"), const(listOf("green"))))
    val expression = match(feature["kind"].asString(), branches, fallback = const(listOf("gray")))
    val expected =
      """["match",["string",["get","kind"]],["park","forest"],["literal",["green"]],["literal",["gray"]]]"""
    assertEquals(expected, json(compiled(expression)))

    branches.add(branch("water", const(listOf("blue"))))
    assertEquals(expected, json(compiled(expression)))

    branches.clear()
    assertEquals(expected, json(compiled(expression)))
  }

  @Test
  fun let_resolves_cleanly_inside_a_layer_builder_receiver() {
    val builder =
      CircleLayerBuilder().apply {
        opacity = let("a", feature["alpha"].asNumber()) { a -> a * const(0.5f) }
      }
    assertEquals(
      """["let","a",["number",["get","alpha"]],["*",["var","a"],0.5]]""",
      json(compiled(builder.opacity)),
    )
  }

  private fun iconCase() =
    case(
      branch(feature["icon"].asString() eq const("1"), image("one")),
      branch(feature["icon"].asString() eq const("2"), image("two")),
      branch(feature["icon"].asString() eq const("3"), image("three")),
      fallback = image("fallback"),
    )
}
