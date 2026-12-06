package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.visit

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
