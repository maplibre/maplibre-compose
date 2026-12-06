package org.maplibre.compose.expression

import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.internal.ExpressionContext

/**
 * Returns this expression as
 * [MapLibre style-spec JSON](https://maplibre.org/maplibre-style-spec/expressions/), the same JSON
 * that a layer, source, or style property sends to the map for it. This works without a map or a
 * composition, so tests can evaluate the JSON with any style-spec implementation, and apps can log
 * it.
 *
 * The exact JSON can differ between platforms and between releases while meaning the same thing to
 * MapLibre. For example, a whole-number float is `1.0` on the JVM and `1` in Kotlin/JS. To test an
 * expression, evaluate the JSON or compare numbers by value, not JSON text or [JsonElement]
 * equality.
 *
 * @throws IllegalArgumentException if the expression contains a text unit (SP or EM), a DP text
 *   offset, or an image from a bitmap or painter, because only a map can resolve these. An image
 *   named by a string is allowed.
 */
public fun Expression<*>.toJson(): JsonElement = compile(ExpressionContext.None)
