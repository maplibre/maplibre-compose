package org.maplibre.compose.expressions.ast

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.value.ExpressionValue
import org.maplibre.compose.expressions.value.ListValue

/** An array whose elements are evaluated as expressions. */
internal data class Semiliteral<T : ExpressionValue?>(val elements: List<Expression<T>>) :
  ExpressionNode<ListValue<T>> {
  override fun compile(context: ExpressionContext): JsonElement =
    semiliteral(elements.map { it.compile(context) })

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    elements.forEach { it.visit(block) }
  }
}

/** `["semiliteral", [...]]`: an array whose [elements] MapLibre evaluates as expressions. */
internal fun semiliteral(elements: List<JsonElement>): JsonElement =
  JsonArray(listOf(JsonPrimitive("semiliteral"), JsonArray(elements)))
