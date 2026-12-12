package org.maplibre.compose.style.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.style.TransitionOptions

/** The style spec's suffix for a property's own transition. */
internal const val TransitionSuffix: String = "-transition"

/**
 * Clears a `<property>-transition` key. MapLibre rejects a null transition and keeps the previous
 * one; an empty object returns the property to the style's global transition.
 */
internal val ClearedTransition: JsonObject = JsonObject(emptyMap())

/**
 * Writes [expression] under [name], omitting a null literal because the style spec permits no null
 * property values.
 *
 * The root style objects take no context: none of their properties measures text or refers to an
 * image.
 */
internal fun JsonObjectBuilder.putExpression(name: String, expression: Expression<*>?) {
  if (expression == null) return
  val json = expression.compile(ExpressionContext.None)
  if (json !is JsonNull) put(name, json)
}

/**
 * Encodes [this] as the spec's transition object, in milliseconds. The timing is the declared one;
 * the binding scales it by the platform's animator duration scale when it reaches the engine.
 */
internal fun TransitionOptions.toTransitionJson(): JsonObject = buildJsonObject {
  put("duration", duration.toDouble(DurationUnit.MILLISECONDS))
  put("delay", delay.toDouble(DurationUnit.MILLISECONDS))
}

/**
 * Reads a transition object that the engine reported. Returns null unless the object states both a
 * usable duration and a usable delay.
 *
 * The engine times a field that a transition object omits with the style's global transition, and
 * [TransitionOptions] states no such partial timing.
 */
internal fun JsonElement.toTransitionOptions(): TransitionOptions? {
  val json = this as? JsonObject ?: return null
  val duration = json.transitionMillis("duration") ?: return null
  val delay = json.transitionMillis("delay") ?: return null
  return TransitionOptions(duration, delay)
}

internal fun JsonObject.transitionMillis(name: String): Duration? =
  (this[name] as? JsonPrimitive)
    ?.doubleOrNull
    ?.takeIf { it >= 0.0 }
    ?.milliseconds
    ?.takeIf { it.isFinite() }

/**
 * Writes the transition of the property [property] as the spec's `<property>-transition` object, if
 * it is set. [property] is the spec name without the suffix.
 */
internal fun JsonObjectBuilder.putTransition(property: String, options: TransitionOptions?) {
  if (options != null) put(property + TransitionSuffix, options.toTransitionJson())
}
