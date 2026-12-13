package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.NullValue

/** A context-free constant [Expression] already represented as its JSON value. */
internal data class JsonLiteral<out T : ExpressionValue?>(
  val json: JsonElement,
  val wrapArray: Boolean = false,
) : ExpressionNode<T> {
  override fun compile(context: ExpressionContext): JsonElement =
    if (wrapArray) literalArray(json) else json

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    val Null: JsonLiteral<NullValue> = JsonLiteral(JsonNull)
    val True: JsonLiteral<BooleanValue> = JsonLiteral(JsonPrimitive(true))
    val False: JsonLiteral<BooleanValue> = JsonLiteral(JsonPrimitive(false))
  }
}

/**
 * Wraps a JSON array in `["literal", ...]` so the style spec does not read it as a function call.
 */
internal fun literalArray(values: JsonElement): JsonElement =
  JsonArray(listOf(JsonPrimitive("literal"), values))

/** Wraps [values] in `["literal", [...]]`. */
internal fun literalArray(values: List<JsonElement>): JsonElement =
  JsonArray(listOf(JsonPrimitive("literal"), JsonArray(values)))
