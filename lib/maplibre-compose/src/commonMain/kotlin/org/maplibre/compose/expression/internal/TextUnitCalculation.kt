package org.maplibre.compose.expression.internal

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.TextUnitValue
import org.maplibre.compose.expression.visit

/**
 * An [Expression] representing a [TextUnit] value in EM or SP, which may be transformed into
 * multiplication function call to convert to the needed units upon compilation.
 */
internal data class TextUnitCalculation
private constructor(val value: Expression<FloatValue>, val type: TextUnitType) :
  ExpressionNode<TextUnitValue> {
  override fun compile(context: ExpressionContext): JsonElement {
    val scale =
      when (type) {
        TextUnitType.Sp -> context.spScale
        TextUnitType.Em -> context.emScale
        else -> error("Unrecognized TextUnitType: $type")
      }
    return UnitConversion(value, scale).compile(context)
  }

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    value.visit(block)
  }

  companion object {
    fun of(value: TextUnit): TextUnitCalculation {
      require(value.type != TextUnitType.Unspecified) { "TextUnit type must be specified" }
      return TextUnitCalculation(JsonLiteral(JsonPrimitive(value.value)), value.type)
    }

    fun of(value: Expression<FloatValue>, type: TextUnitType): TextUnitCalculation {
      require(type != TextUnitType.Unspecified) { "TextUnit type must be specified" }
      return TextUnitCalculation(value, type)
    }
  }
}
