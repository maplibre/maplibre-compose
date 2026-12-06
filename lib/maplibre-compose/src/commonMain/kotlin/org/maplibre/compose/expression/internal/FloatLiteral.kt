package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.FloatValue

/** A [Literal] representing a [Number] value. */
internal data class FloatLiteral private constructor(override val value: Float) :
  Literal<FloatValue, Float> {
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value)

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val cache = FloatCache(::FloatLiteral)

    fun of(value: Float): FloatLiteral = cache[value]
  }
}
