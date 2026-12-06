package org.maplibre.compose.expression.internal

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.isSpecified
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.TextUnitOffsetValue

/**
 * An [Expression] representing a [TextUnitOffsetValue] in EM or SP, converted component by
 * component to the needed units upon compilation.
 */
internal data class TextUnitOffsetCalculation
private constructor(val x: TextUnit, val y: TextUnit) : ExpressionNode<TextUnitOffsetValue> {
  override fun compile(context: ExpressionContext): JsonElement {
    val scale =
      when (x.type) {
        TextUnitType.Sp -> context.spScale
        TextUnitType.Em -> context.emScale
        else -> error("Unrecognized TextUnitType: ${x.type}")
      }

    return scaledTextOffset(x.value, y.value, scale, context)
  }

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    fun of(x: TextUnit, y: TextUnit): TextUnitOffsetCalculation {
      require(x.isSpecified && y.isSpecified) { "TextUnit type must be specified" }
      require(x.type == y.type) {
        "X and Y text units must have the same type, were $x and $y"
      }
      return TextUnitOffsetCalculation(x, y)
    }
  }
}

internal fun scaledTextOffset(
  x: Float,
  y: Float,
  scale: Expression<FloatValue>,
  context: ExpressionContext,
): JsonElement {
  val compiledScale = scale.compile(context)
  val components =
    listOf(x, y).map { convertUnits(JsonPrimitive(it), compiledScale, divide = false) }
  return if (components.all { it.isNumber() }) {
    literalArray(inLiteral = false, components)
  } else {
    semiliteral(components)
  }
}
