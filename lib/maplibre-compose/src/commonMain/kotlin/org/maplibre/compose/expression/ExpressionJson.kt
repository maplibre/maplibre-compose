package org.maplibre.compose.expression

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.internal.ExpressionContext

/**
 * Encodes this expression as
 * [MapLibre style-spec JSON](https://maplibre.org/maplibre-style-spec/expressions/), the form the
 * library sends to the map. It needs no map and no composition, so tests can evaluate the result
 * with any style-spec implementation, and apps can log it to debug a style.
 *
 * The result is equivalent to what a map receives, but its exact form, such as number formatting or
 * how a literal is wrapped, may change between releases. Compare its meaning, not its text.
 *
 * @throws IllegalArgumentException if the expression contains a text unit (SP or EM), a DP text
 *   offset, or an image from a bitmap or painter. A map resolves these from the property that uses
 *   the expression. Images named by a string need no map.
 */
public fun Expression<*>.toJson(): JsonElement = compile(ExpressionContext.None)
