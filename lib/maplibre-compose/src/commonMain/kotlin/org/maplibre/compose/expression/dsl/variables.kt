package org.maplibre.compose.expression.dsl

import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ExpressionValue

/**
 * Binds expression [value] to a variable with the given [name] and passes a reference to it into
 * [block]. For example:
 * ```kt
 * val result = let("x", const(5)) { x ->
 *   x + const(3)
 * }
 * ```
 */
public fun <V : ExpressionValue?, R : ExpressionValue?> let(
  name: String,
  value: Expression<V>,
  block: (Expression<V>) -> Expression<R>,
): Expression<R> = call("let", const(name), value, block(call("var", const(name))))
