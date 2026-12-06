package org.maplibre.compose.expression.dsl

import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.IntValue
import org.maplibre.compose.expression.value.VectorValue

/**
 * Returns a four-element list containing the color's red, green, blue, and alpha components, in
 * that order.
 */
public fun Expression<ColorValue>.toRgba(): Expression<VectorValue<Number>> = call("to-rgba", this)

/**
 * Creates a color value from [red], [green], and [blue] components, which must range between 0
 * and 255.
 *
 * If any component is out of range, the expression is an error.
 */
public fun rgb(
  red: Expression<IntValue>,
  green: Expression<IntValue>,
  blue: Expression<IntValue>,
): Expression<ColorValue> = call("rgb", red, green, blue)

/**
 * Creates a color value from [red], [green], and [blue] components ranging between 0 and 255, and
 * an [alpha] component ranging between 0 and 1.
 *
 * If any component is out of range, the expression is an error.
 */
public fun rgba(
  red: Expression<IntValue>,
  green: Expression<IntValue>,
  blue: Expression<IntValue>,
  alpha: Expression<FloatValue>,
): Expression<ColorValue> = call("rgba", red, green, blue, alpha)
