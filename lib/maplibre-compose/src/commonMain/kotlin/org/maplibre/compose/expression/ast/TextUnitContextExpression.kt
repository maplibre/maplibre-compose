package org.maplibre.compose.expression.ast

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.FloatValue

/** Captures text-unit conversion without resolving image references. */
internal data class TextUnitContextExpression<T : ExpressionValue?>(
  val expression: Expression<T>,
  val emScale: Expression<FloatValue>,
  val spScale: Expression<FloatValue>,
) : ExpressionNode<T> {
  override fun compile(context: ExpressionContext): JsonElement =
    expression.compile(
      object : ExpressionContext by context {
        override val emScale = this@TextUnitContextExpression.emScale
        override val spScale = this@TextUnitContextExpression.spScale
      },
    )

  override fun visit(block: (Expression<*>) -> Unit) {
    expression.visit(block)
    emScale.visit(block)
    spScale.visit(block)
  }
}
