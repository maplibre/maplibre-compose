package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.visit

// Only library-generated conversion arithmetic is eligible for folding.
internal data class UnitConversion(
  val value: Expression<FloatValue>,
  val scale: Expression<FloatValue>,
  val divide: Boolean = false,
) : ExpressionNode<FloatValue> {
  override fun compile(context: ExpressionContext): JsonElement =
    convertUnits(value.compile(context), scale.compile(context), divide)

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    value.visit(block)
    scale.visit(block)
  }
}

/** Multiplies or divides compiled [left] by compiled [right], folding numeric constants. */
internal fun convertUnits(left: JsonElement, right: JsonElement, divide: Boolean): JsonElement {
  // A number literal's JSON keeps the decimal text of the Float it was written from.
  val a = left.numberOrNull()
  val b = right.numberOrNull()
  if (b == 1.0) return left
  if (!divide && a == 1.0) return right
  if (a != null && b != null && a.isFinite() && b.isFinite() && (!divide || b != 0.0)) {
    // The engines calculate with doubles, using the decimal values written to JSON.
    val result = if (divide) a / b else a * b
    // Kotlin/JS otherwise retains double precision for Float operations.
    val folded = Float.fromBits(result.toFloat().toBits())
    if (folded.isFinite() && folded.toString().toDouble() == result) {
      return JsonPrimitive(folded)
    }
  }
  return JsonArray(listOf(JsonPrimitive(if (divide) "/" else "*"), left, right))
}

/** Whether this is a JSON number, not a string, boolean, or null. */
internal fun JsonElement.isNumber(): Boolean =
  this is JsonPrimitive && !isString && this !is JsonNull && booleanOrNull == null

private fun JsonElement.numberOrNull(): Double? =
  if (isNumber()) (this as JsonPrimitive).content.toDoubleOrNull() else null
