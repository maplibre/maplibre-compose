package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.NullValue

/** A [Literal] representing a `null` value. */
internal data object NullLiteral : Literal<NullValue, Nothing?> {
  override val value: Nothing? = null

  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement = JsonNull

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)
}
