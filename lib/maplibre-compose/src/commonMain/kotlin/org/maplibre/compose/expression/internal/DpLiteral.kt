package org.maplibre.compose.expression.internal

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.DpValue

/** A [Literal] representing a [Dp] value. */
internal data class DpLiteral private constructor(override val value: Dp) : Literal<DpValue, Dp> {

  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value.value)

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val cache = FloatCache { DpLiteral(it.dp) }

    fun of(value: Dp): DpLiteral = cache[value.value]
  }
}
