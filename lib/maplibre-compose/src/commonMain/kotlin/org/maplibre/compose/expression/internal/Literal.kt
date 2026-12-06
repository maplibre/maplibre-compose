package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.ExpressionValue

/** An [Expression] representing a constant literal value. */
internal sealed interface Literal<out T : ExpressionValue?, out L : Any?> : ExpressionNode<T> {

  val value: L

  override fun compile(context: ExpressionContext): JsonElement =
    compile(context, inLiteral = false)

  /**
   * @param inLiteral whether this literal is already inside a `["literal", ...]` wrapper. Arrays
   *   need literal context because the style spec reads `[1, 2]` as a function call.
   */
  fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement

  @Suppress("UNCHECKED_CAST")
  override fun <X : ExpressionValue?> cast(): Literal<X, L> = this as Literal<X, L>
}

/** [values] as a JSON array, wrapped in `["literal", ...]` unless [inLiteral] already applies. */
internal fun literalArray(inLiteral: Boolean, values: List<JsonElement>): JsonElement =
  if (inLiteral) JsonArray(values)
  else JsonArray(listOf(JsonPrimitive("literal"), JsonArray(values)))
