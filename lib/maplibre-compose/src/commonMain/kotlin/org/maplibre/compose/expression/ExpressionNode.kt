package org.maplibre.compose.expression

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.expression.value.ExpressionValue

/** The library's implementation of [Expression], which every expression is. */
internal interface ExpressionNode<out T : ExpressionValue?> : Expression<T> {
  /** Encodes this expression as MapLibre style JSON. */
  fun compile(context: ExpressionContext): JsonElement

  fun visit(block: (Expression<*>) -> Unit)
}

/** Encodes this expression as MapLibre style JSON. */
internal fun Expression<*>.compile(context: ExpressionContext): JsonElement =
  (this as ExpressionNode<*>).compile(context)

internal fun Expression<*>.visit(block: (Expression<*>) -> Unit) =
  (this as ExpressionNode<*>).visit(block)
