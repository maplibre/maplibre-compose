package org.maplibre.compose.expression.dsl

import kotlin.jvm.JvmName
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyRequiredParameterAfterOptional
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.AnyValue
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.CollatorValue
import org.maplibre.compose.expression.value.ComparableValue
import org.maplibre.compose.expression.value.EnumValue
import org.maplibre.compose.expression.value.EquatableValue
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.MatchableValue
import org.maplibre.compose.expression.value.StringValue

/**
 * Selects the first output from the given [branches] whose condition evaluates to `true`, or the
 * [fallback] value otherwise.
 *
 * Example:
 * ```kt
 * case(
 *   branch(
 *     test = feature.has("color1") and feature.has("color2"),
 *     output = interpolate(
 *       linear(),
 *       zoom(),
 *       1 to feature["color1"].convertToColor(),
 *       20 to feature["color2"].convertToColor(),
 *     ),
 *   ),
 *   branch(
 *     test = feature.has("color"),
 *     output = feature["color"].convertToColor(),
 *   ),
 *   fallback = const(Color.Red),
 * )
 * ```
 *
 * If the feature has both a "color1" and "color2" property, the result is an interpolation between
 * these two colors based on the zoom level. Otherwise, if the feature has a "color" property, that
 * color is returned. If the feature has none of the three, the color red is returned.
 */
public fun <T : ExpressionValue?> case(
  branches: List<CaseBranch<T>>,
  fallback: Expression<T>,
): Expression<T> =
  if (branches.isEmpty()) fallback
  else call("case", branches.flatMap { listOf(it.test, it.output) } + fallback)

/**
 * Selects the first output from the given [branches] whose condition evaluates to `true`, or the
 * [fallback] value otherwise.
 *
 * Example:
 * ```kt
 * case(
 *   branch(
 *     test = feature.has("color1") and feature.has("color2"),
 *     output = interpolate(
 *       linear(),
 *       zoom(),
 *       1 to feature["color1"].convertToColor(),
 *       20 to feature["color2"].convertToColor(),
 *     ),
 *   ),
 *   branch(
 *     test = feature.has("color"),
 *     output = feature["color"].convertToColor(),
 *   ),
 *   fallback = const(Color.Red),
 * )
 * ```
 *
 * If the feature has both a "color1" and "color2" property, the result is an interpolation between
 * these two colors based on the zoom level. Otherwise, if the feature has a "color" property, that
 * color is returned. If the feature has none of the three, the color red is returned.
 */
@IntentionallyRequiredParameterAfterOptional(
  reason = ExemptionReason.API_DESIGN,
  description = "DSL places fallback after vararg branches so it reads in evaluation order.",
)
public fun <T : ExpressionValue?> case(
  vararg branches: CaseBranch<T>,
  fallback: Expression<T>,
): Expression<T> = case(branches.asList(), fallback)

/** A condition-output branch for [case]. Create one with [branch]. */
public data class CaseBranch<out T : ExpressionValue?>
internal constructor(
  internal val test: Expression<BooleanValue>,
  internal val output: Expression<T>,
)

/** Create a [CaseBranch], see [case]. */
public fun <T : ExpressionValue?> branch(
  test: Expression<BooleanValue>,
  output: Expression<T>,
): CaseBranch<T> = CaseBranch(test, output)

/**
 * Selects the output from the given [branches] whose label value matches the [input], or the
 * [fallback] value if no match is found.
 *
 * Each label must be unique. If the input type does not match the type of the labels, the result
 * will be the [fallback] value.
 *
 * Example:
 * ```kt
 * match(
 *   input = feature["building_type"],
 *   branch(
 *     label = "residential",
 *     output = const(Color.Cyan),
 *   ),
 *   branch(
 *     label = listOf("commercial", "industrial"),
 *     output = const(Color.Yellow),
 *   ),
 *   fallback = const(Color.Red),
 * )
 * ```
 *
 * If the feature has a property "building_type" with the value "residential", cyan is returned.
 * Otherwise, if the value of that property is either "commercial" or "industrial", yellow is
 * returned. If none of that is true, the fallback is returned, i.e. red.
 */
public fun <I : MatchableValue, O : ExpressionValue?> match(
  input: Expression<I?>,
  branches: List<MatchBranch<I, O>>,
  fallback: Expression<O>,
): Expression<O> = buildMatch(input, branches, fallback)

/**
 * Selects the output from the given [branches] whose label value matches the [input], or the
 * [fallback] value if no match is found.
 *
 * If the input type does not match the type of the labels, the result will be the [fallback] value.
 * See [AnyValue].
 *
 * @param input A value whose type is known only when the map evaluates the expression, such as a
 *   feature property, so the labels may be of any one matchable type.
 */
@JvmName("matchAny")
public fun <I : MatchableValue, O : ExpressionValue?> match(
  input: Expression<AnyValue?>,
  branches: List<MatchBranch<I, O>>,
  fallback: Expression<O>,
): Expression<O> = buildMatch(input, branches, fallback)

/**
 * Selects the output from the given [branches] whose label value matches the [input], or the
 * [fallback] value if no match is found.
 *
 * If the input type does not match the type of the labels, the result will be the [fallback] value.
 * See [AnyValue].
 *
 * @param input A value whose type is known only when the map evaluates the expression, such as a
 *   feature property, so the labels may be of any one matchable type.
 */
@JvmName("matchAny")
@IntentionallyRequiredParameterAfterOptional(
  reason = ExemptionReason.API_DESIGN,
  description = "DSL places fallback after vararg branches so it reads in evaluation order.",
)
public fun <I : MatchableValue, O : ExpressionValue?> match(
  input: Expression<AnyValue?>,
  vararg branches: MatchBranch<I, O>,
  fallback: Expression<O>,
): Expression<O> = buildMatch(input, branches.asList(), fallback)

private fun <O : ExpressionValue?> buildMatch(
  input: Expression<*>,
  branches: List<MatchBranch<*, O>>,
  fallback: Expression<O>,
): Expression<O> =
  if (branches.isEmpty()) fallback
  else {
    // MapLibre reads labels as plain JSON, not as expressions.
    val labeledOutputs = branches.flatMap { listOf(verbatim(it.label), it.output) }
    call("match", listOf(input) + labeledOutputs + fallback)
  }

/**
 * Selects the output from the given [branches] whose label value matches the [input], or the
 * [fallback] value if no match is found.
 *
 * Each label must be unique. If the input type does not match the type of the labels, the result
 * will be the [fallback] value.
 *
 * Example:
 * ```kt
 * match(
 *   input = feature["building_type"],
 *   branch(
 *     label = "residential",
 *     output = const(Color.Cyan),
 *   ),
 *   branch(
 *     label = listOf("commercial", "industrial"),
 *     output = const(Color.Yellow),
 *   ),
 *   fallback = const(Color.Red),
 * )
 * ```
 *
 * If the feature has a property "building_type" with the value "residential", cyan is returned.
 * Otherwise, if the value of that property is either "commercial" or "industrial", yellow is
 * returned. If none of that is true, the fallback is returned, i.e. red.
 */
@IntentionallyRequiredParameterAfterOptional(
  reason = ExemptionReason.API_DESIGN,
  description = "DSL places fallback after vararg branches so it reads in evaluation order.",
)
public fun <I : MatchableValue, O : ExpressionValue?> match(
  input: Expression<I?>,
  vararg branches: MatchBranch<I, O>,
  fallback: Expression<O>,
): Expression<O> = match(input, branches.asList(), fallback)

/** A label-output branch for [match]. Create one with [branch]. */
public data class MatchBranch<@Suppress("unused") in I : MatchableValue, out O : ExpressionValue?>
internal constructor(internal val label: JsonElement, internal val output: Expression<O>)

/** Create a [MatchBranch], see [match]. */
public fun <O : ExpressionValue?> branch(
  label: String,
  output: Expression<O>,
): MatchBranch<StringValue, O> = MatchBranch(JsonPrimitive(label), output)

/** Create a [MatchBranch], see [match]. */
public fun <O : ExpressionValue?, E : EnumValue> branch(
  label: E,
  output: Expression<O>,
): MatchBranch<E, O> = MatchBranch(JsonPrimitive(label.value), output)

/** Create a [MatchBranch], see [match]. */
public fun <O : ExpressionValue?> branch(
  label: Number,
  output: Expression<O>,
): MatchBranch<FloatValue, O> = MatchBranch(JsonPrimitive(label.toFloat()), output)

/** Create a [MatchBranch], see [match]. */
@JvmName("stringsBranch")
public fun <O : ExpressionValue?> branch(
  label: List<String>,
  output: Expression<O>,
): MatchBranch<StringValue, O> = MatchBranch(JsonArray(label.map { JsonPrimitive(it) }), output)

/** Create a [MatchBranch], see [match]. */
@JvmName("enumsBranch")
public fun <O : ExpressionValue?, E : EnumValue> branch(
  label: List<E>,
  output: Expression<O>,
): MatchBranch<E, O> = MatchBranch(JsonArray(label.map { JsonPrimitive(it.value) }), output)

/** Create a [MatchBranch], see [match]. */
@JvmName("numbersBranch")
public fun <O : ExpressionValue?> branch(
  label: List<Number>,
  output: Expression<O>,
): MatchBranch<FloatValue, O> =
  MatchBranch(JsonArray(label.map { JsonPrimitive(it.toFloat()) }), output)

/**
 * Evaluates each expression in [values] in turn until the first non-null value is obtained, and
 * returns that value. The result is null when every value is null.
 *
 * An assertion such as [asString] inside [values] aborts on a null input instead of moving on to
 * the next value. Pass the untyped source, or
 * [cast][org.maplibre.compose.expression.Expression.cast] it to a nullable type, and assert or
 * convert the result.
 */
public fun <T : ExpressionValue> coalesce(vararg values: Expression<T?>): Expression<T?> =
  call("coalesce", values.asList())

/**
 * Evaluates each expression in [values] in turn until the first non-null value is obtained, and
 * returns that value. Returns [fallback] when every value is null, so the result is not null when
 * [fallback] is not.
 *
 * An assertion such as [asString] inside [values] aborts on a null input instead of moving on to
 * the next value. Pass the untyped source, or
 * [cast][org.maplibre.compose.expression.Expression.cast] it to a nullable type, and assert or
 * convert the result.
 */
@IntentionallyRequiredParameterAfterOptional(
  reason = ExemptionReason.API_DESIGN,
  description = "DSL places fallback after vararg values so it reads in evaluation order.",
)
public fun <T : ExpressionValue> coalesce(
  vararg values: Expression<T?>,
  fallback: Expression<T>,
): Expression<T> = call("coalesce", values.asList() + fallback)

/**
 * Returns whether this expression is equal to [other].
 *
 * Values of unknown type, such as feature properties, are compared when the map evaluates the
 * expression. A value whose type differs from [other] is not equal.
 */
public infix fun Expression<EquatableValue?>.eq(
  other: Expression<EquatableValue?>,
): Expression<BooleanValue> = call("==", this, other)

/**
 * Returns whether the [left] string expression is equal to the [right] string expression.
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun eq(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call("==", left, right, collator)

/**
 * Returns whether this expression is not equal to [other].
 *
 * Values of unknown type, such as feature properties, are compared when the map evaluates the
 * expression. A value whose type differs from [other] is not equal.
 */
public infix fun Expression<EquatableValue?>.neq(
  other: Expression<EquatableValue?>,
): Expression<BooleanValue> = call("!=", this, other)

/**
 * Returns whether the [left] string expression is not equal to the [right] string expression.
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun neq(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call("!=", left, right, collator)

/**
 * Returns whether this expression is strictly greater than [other].
 *
 * Strings are compared lexicographically (`"b" > "a"`).
 */
public infix fun <T> Expression<ComparableValue<T>>.gt(
  other: Expression<ComparableValue<T>>,
): Expression<BooleanValue> = call(">", this, other)

/**
 * Returns whether the [left] string expression is strictly greater than the [right] string
 * expression.
 *
 * Strings are compared lexicographically (`"b" > "a"`).
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun gt(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call(">", left, right, collator)

/**
 * Returns whether this expression is strictly less than [other].
 *
 * Strings are compared lexicographically (`"a" < "b"`).
 */
public infix fun <T> Expression<ComparableValue<T>>.lt(
  other: Expression<ComparableValue<T>>,
): Expression<BooleanValue> = call("<", this, other)

/**
 * Returns whether the [left] string expression is strictly less than the [right] string expression.
 *
 * Strings are compared lexicographically (`"a" < "b"`).
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun lt(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call("<", left, right, collator)

/**
 * Returns whether this expression is greater than or equal to [other].
 *
 * Strings are compared lexicographically (`"b" ≥ "a"`).
 */
public infix fun <T> Expression<ComparableValue<T>>.gte(
  other: Expression<ComparableValue<T>>,
): Expression<BooleanValue> = call(">=", this, other)

/**
 * Returns whether the [left] string expression is greater than or equal to the [right] string
 * expression.
 *
 * Strings are compared lexicographically (`"b" ≥ "a"`).
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun gte(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call(">=", left, right, collator)

/**
 * Returns whether this string expression is less than or equal to [other].
 *
 * Strings are compared lexicographically (`"a" ≤ "b"`).
 */
public infix fun <T> Expression<ComparableValue<T>>.lte(
  other: Expression<ComparableValue<T>>,
): Expression<BooleanValue> = call("<=", this, other)

/**
 * Returns whether the [left] string expression is less than or equal to the [right] string
 * expression.
 *
 * Strings are compared lexicographically (`"a" < "b"`).
 *
 * @param collator The collator, from the [collator] function, that controls locale-dependent string
 *   comparisons.
 */
public fun lte(
  left: Expression<StringValue>,
  right: Expression<StringValue>,
  collator: Expression<CollatorValue>,
): Expression<BooleanValue> = call("<=", left, right, collator)

/** Returns whether all [expressions] are `true`. */
public fun all(vararg expressions: Expression<BooleanValue>): Expression<BooleanValue> =
  call("all", expressions.asList())

/** Returns whether both this and [other] expressions are `true`. */
public infix fun Expression<BooleanValue>.and(
  other: Expression<BooleanValue>,
): Expression<BooleanValue> = all(this, other)

/** Returns whether any [expressions] are `true`. */
public fun any(vararg expressions: Expression<BooleanValue>): Expression<BooleanValue> =
  call("any", expressions.asList())

/** Returns whether any of this or the [other] expressions are `true`. */
public infix fun Expression<BooleanValue>.or(
  other: Expression<BooleanValue>,
): Expression<BooleanValue> = any(this, other)

/** Negates this expression. */
@JvmName("notOperator")
public operator fun Expression<BooleanValue>.not(): Expression<BooleanValue> = call("!", this)
