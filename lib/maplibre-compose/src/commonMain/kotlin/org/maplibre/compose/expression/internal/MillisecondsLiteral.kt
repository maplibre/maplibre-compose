package org.maplibre.compose.expression.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.MillisecondsValue

/** A [Literal] representing a [Duration] value. */
internal data class MillisecondsLiteral private constructor(override val value: Duration) :
  Literal<MillisecondsValue, Duration> {

  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonPrimitive(value.inWholeMilliseconds.toFloat())

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    private val cache = IntCache { MillisecondsLiteral(it.milliseconds) }

    fun of(value: Duration): MillisecondsLiteral = cache[value.inWholeMilliseconds.toInt()]
  }
}
