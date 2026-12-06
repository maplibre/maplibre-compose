package org.maplibre.compose.expression.value

import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.format
import org.maplibre.compose.expression.dsl.gt
import org.maplibre.compose.expression.dsl.gte
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.lt
import org.maplibre.compose.expression.dsl.lte
import org.maplibre.compose.expression.dsl.match
import org.maplibre.compose.expression.dsl.neq

/** Represents an [Expression] that resolves to a value that can be an input to [format]. */
public sealed interface FormattableValue : ExpressionValue

/**
 * Represents an [Expression] that resolves to a value that can be compared for equality. See [eq]
 * and [neq].
 */
public sealed interface EquatableValue : ExpressionValue

/** Union type for an [Expression] that resolves to a value that can be matched. See [match]. */
public sealed interface MatchableValue : ExpressionValue

/**
 * Union type for an [Expression] that resolves to a value that can be ordered with other values of
 * its type. See [gt], [lt], [gte], and [lte].
 *
 * @param T the type of the value that can be compared against for ordering.
 */
public sealed interface ComparableValue<T> : ExpressionValue

/**
 * Union type for an [Expression] that resolves to a value that can be interpolated. See
 * [interpolate].
 *
 * @param T the type of values that can be interpolated between.
 */
public sealed interface InterpolatableValue<T> : ExpressionValue

/**
 * Union type for an [Expression] that resolves to either a single number or a list of numbers. The
 * style spec names this type `numberArray`. See [const].
 *
 * @param U the unit type of the numbers. For dimensionless quantities, use `Number`.
 */
public sealed interface FloatOrVectorValue<@Suppress("unused") out U> : ExpressionValue

/**
 * Union type for an [Expression] that resolves to either a single color or a list of colors. The
 * style spec names this type `colorArray`. See [const].
 */
public sealed interface ColorOrListValue : ExpressionValue
