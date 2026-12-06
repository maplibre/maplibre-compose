package org.maplibre.compose.expression.dsl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.ast.Expression
import org.maplibre.compose.expression.ast.ExpressionContext
import org.maplibre.compose.expression.ast.compile

/** Compiles condition `switch` to the style-spec `case` operator. */
class ExpressionSwitchTest {

  private fun json(expression: JsonElement): String = expression.toString()

  private fun compiled(expression: Expression<*>) = expression.compile(ExpressionContext.None)

  @Test
  fun switch_with_no_conditions_is_the_fallback() {
    assertEquals("\"fallback\"", json(compiled(switch(fallback = const("fallback")))))
  }

  @Test
  fun switch_with_one_condition_is_a_single_case() {
    assertEquals(
      """["case",true,"yes","no"]""",
      json(compiled(switch(condition(const(true), const("yes")), fallback = const("no")))),
    )
  }

  @Test
  fun switch_with_several_conditions_is_one_case() {
    assertEquals(
      """["case",["==",["string",["get","icon"]],"1"],["image","one"],""" +
        """["==",["string",["get","icon"]],"2"],["image","two"],""" +
        """["==",["string",["get","icon"]],"3"],["image","three"],""" +
        """["image","fallback"]]""",
      json(compiled(iconSwitch())),
    )
  }

  @Test
  fun changing_caller_cases_does_not_change_literal_wrapping() {
    val cases = mutableListOf(case(listOf("park", "forest"), const(listOf("green"))))
    val expression = switch(feature["kind"].asString(), cases, fallback = const(listOf("gray")))
    val expected =
      """["match",["string",["get","kind"]],["park","forest"],["literal",["green"]],["literal",["gray"]]]"""
    assertEquals(expected, json(compiled(expression)))

    cases.add(case("water", const(listOf("blue"))))
    assertEquals(expected, json(compiled(expression)))

    cases.clear()
    assertEquals(expected, json(compiled(expression)))
  }

  private fun iconSwitch() =
    switch(
      condition(feature["icon"].asString() eq const("1"), image("one")),
      condition(feature["icon"].asString() eq const("2"), image("two")),
      condition(feature["icon"].asString() eq const("3"), image("three")),
      fallback = image("fallback"),
    )
}
