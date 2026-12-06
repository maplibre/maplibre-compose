package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.IntValue

/** A [Literal] representing an [Int] value. */
internal data class IntLiteral private constructor(override val value: Int) :
  Literal<IntValue, Int> {

  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value.toFloat())

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val cache = IntCache(::IntLiteral)

    fun of(value: Int): IntLiteral = cache[value]
  }
}
