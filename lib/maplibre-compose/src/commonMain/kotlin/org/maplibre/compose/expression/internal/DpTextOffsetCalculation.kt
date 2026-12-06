package org.maplibre.compose.expression.internal

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.value.TextUnitOffsetValue

internal data class DpTextOffsetCalculation(val x: Dp, val y: Dp) :
  ExpressionNode<TextUnitOffsetValue> {
  init {
    require(x.isSpecified && y.isSpecified) { "DP text offset must be specified" }
  }

  override fun compile(context: ExpressionContext): JsonElement =
    scaledTextOffset(x.value, y.value, context.dpScale, context)

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)
}
