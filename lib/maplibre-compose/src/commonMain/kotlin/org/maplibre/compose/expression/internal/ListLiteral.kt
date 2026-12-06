package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.ListValue
import org.maplibre.compose.expression.visit

/** A [Literal] representing a JSON array. */
internal data class ListLiteral<T : ExpressionValue?>
private constructor(override val value: List<Literal<T, *>>) :
  Literal<ListValue<T>, List<Literal<T, *>>> {

  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    literalArray(inLiteral, value.map { it.compile(context, inLiteral = true) })

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    value.forEach { it.visit(block) }
  }

  companion object {
    fun <T : ExpressionValue?> of(value: List<Literal<T, *>>): ListLiteral<T> = ListLiteral(value)
  }
}
