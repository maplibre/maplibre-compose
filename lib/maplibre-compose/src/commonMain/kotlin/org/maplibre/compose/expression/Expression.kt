package org.maplibre.compose.expression

import org.maplibre.compose.expression.value.ExpressionValue

/**
 * An [Expression] that evaluates to a value of type [T].
 *
 * The functions to create expressions are defined in the
 * [`org.maplibre.compose.expression.dsl`](https://maplibre.org/maplibre-compose/api/lib/maplibre-compose/org.maplibre.compose.expression.dsl/index.html)
 * package.
 *
 * Most functions are named the same as in the
 * [MapLibre style specification](https://maplibre.org/maplibre-style-spec/expressions/), a few have
 * been renamed to be Kotlin-idiomatic or made into extension functions (to an [Expression]).
 *
 * # Nullability
 *
 * A nullable type argument, such as `Expression<StringValue?>`, marks an expression that may
 * evaluate to no value. Only a source of unknown type produces one: a feature property read with
 * `feature.`[get][org.maplibre.compose.expression.dsl.Feature.get], feature state, a map lookup, a
 * [coalesce][org.maplibre.compose.expression.dsl.coalesce] without a fallback, an
 * [image][org.maplibre.compose.expression.dsl.image] named by a string, which is null when the
 * style has no such image, or a [cast] to a nullable type.
 *
 * Functions that MapLibre defines for a null input accept a nullable expression:
 * [eq][org.maplibre.compose.expression.dsl.eq], [neq][org.maplibre.compose.expression.dsl.neq],
 * [contains][org.maplibre.compose.expression.dsl.contains],
 * [match][org.maplibre.compose.expression.dsl.match] on an input value,
 * [coalesce][org.maplibre.compose.expression.dsl.coalesce],
 * [type][org.maplibre.compose.expression.dsl.type], the `convertTo` functions, and
 * [format][org.maplibre.compose.expression.dsl.format]. A text or image layer property also accepts
 * one and renders a null as no text or no image. Every other function and property needs a value:
 * assert one with a function such as [asString][org.maplibre.compose.expression.dsl.asString],
 * which aborts the expression on a null unless a fallback matches, or supply one with
 * [coalesce][org.maplibre.compose.expression.dsl.coalesce] and a fallback.
 *
 * [nil][org.maplibre.compose.expression.dsl.nil] is a `null` literal, not a nullable expression.
 * See [NullValue][org.maplibre.compose.expression.value.NullValue] for where MapLibre accepts it.
 *
 * # Function overview
 *
 * ### Literals
 * - [const][org.maplibre.compose.expression.dsl.const] - literal expression
 * - [nil][org.maplibre.compose.expression.dsl.nil] - literal `null` expression
 *
 * ### Decision
 * - [case][org.maplibre.compose.expression.dsl.case] - conditional
 *   [branch][org.maplibre.compose.expression.dsl.branch]es
 * - [match][org.maplibre.compose.expression.dsl.match] - match an input value against
 *   [branch][org.maplibre.compose.expression.dsl.branch] labels
 * - [coalesce][org.maplibre.compose.expression.dsl.coalesce] - get first non-null value
 * - [eq][org.maplibre.compose.expression.dsl.eq], [neq][org.maplibre.compose.expression.dsl.neq],
 *   [gt][org.maplibre.compose.expression.dsl.gt], [gte][org.maplibre.compose.expression.dsl.gte],
 *   [lt][org.maplibre.compose.expression.dsl.lt], [lte][org.maplibre.compose.expression.dsl.lte] -
 *   infix comparison (`=`,`≠`,`>`,`≥`,`<`, `≤`)
 * - [not][org.maplibre.compose.expression.dsl.not], [all][org.maplibre.compose.expression.dsl.all],
 *   [any][org.maplibre.compose.expression.dsl.any] - boolean operators, also available as infix
 *   [and][org.maplibre.compose.expression.dsl.and], [or][org.maplibre.compose.expression.dsl.or]
 *
 * ### Ramps, scales, curves
 * - [step][org.maplibre.compose.expression.dsl.step] - produce stepped results
 * - [interpolate][org.maplibre.compose.expression.dsl.interpolate] - produce interpolation
 * - [interpolateHcl][org.maplibre.compose.expression.dsl.interpolateHcl] - produce interpolation in
 *   HCL color space
 * - [interpolateLab][org.maplibre.compose.expression.dsl.interpolateLab] - produce interpolation in
 *   CIELAB color space
 *
 * ### Math
 * - [+][org.maplibre.compose.expression.dsl.plus], [-][org.maplibre.compose.expression.dsl.minus],
 *   [*][org.maplibre.compose.expression.dsl.times], [/][org.maplibre.compose.expression.dsl.div],
 *   [%][org.maplibre.compose.expression.dsl.rem], [pow][org.maplibre.compose.expression.dsl.pow],
 *   [sqrt][org.maplibre.compose.expression.dsl.sqrt] - algebraic operations
 * - [log10][org.maplibre.compose.expression.dsl.log10], [log2][org.maplibre.compose.expression.dsl.log2],
 *   [ln][org.maplibre.compose.expression.dsl.ln] - logarithmic functions
 * - [sin][org.maplibre.compose.expression.dsl.sin], [cos][org.maplibre.compose.expression.dsl.cos],
 *   [tan][org.maplibre.compose.expression.dsl.tan],
 *   [asin][org.maplibre.compose.expression.dsl.asin],
 *   [acos][org.maplibre.compose.expression.dsl.acos],
 *   [atan][org.maplibre.compose.expression.dsl.atan] - trigonometric functions
 * - [floor][org.maplibre.compose.expression.dsl.floor], [ceil][org.maplibre.compose.expression.dsl.ceil],
 *   [round][org.maplibre.compose.expression.dsl.round],
 *   [abs][org.maplibre.compose.expression.dsl.abs] - rounding and absolute value
 * - [min][org.maplibre.compose.expression.dsl.min], [max][org.maplibre.compose.expression.dsl.max] -
 *   minimum and maximum
 * - [ln2][org.maplibre.compose.expression.dsl.ln2], [pi][org.maplibre.compose.expression.dsl.pi],
 *   [e][org.maplibre.compose.expression.dsl.e] - constants
 *
 * ### Inputs, feature data
 * - [zoom][org.maplibre.compose.expression.dsl.zoom] - get current zoom level
 * - [heatmapDensity][org.maplibre.compose.expression.dsl.heatmapDensity] - get heatmap density
 * - `feature.`[get][org.maplibre.compose.expression.dsl.Feature.get] - get feature attribute
 * - `feature.`[has][org.maplibre.compose.expression.dsl.Feature.has] - check presence of feature
 *   attribute
 * - `feature.`[properties][org.maplibre.compose.expression.dsl.Feature.properties] - get all
 *   feature attributes
 * - `feature.`[state][org.maplibre.compose.expression.dsl.Feature.state] - get property from
 *   feature state
 * - `feature.`[geometryType][org.maplibre.compose.expression.dsl.Feature.geometryType] - get
 *   feature's geometry type
 * - `feature.`[id][org.maplibre.compose.expression.dsl.Feature.id] - get feature id
 * - `feature.`[lineProgress][org.maplibre.compose.expression.dsl.Feature.lineProgress] - progress
 *   along a gradient line
 * - `feature.`[accumulated][org.maplibre.compose.expression.dsl.Feature.accumulated] - value of
 *   accumulated cluster property so far
 * - `feature.`[within][org.maplibre.compose.expression.dsl.Feature.within] - check whether feature
 *   is within geometry
 * - `feature.`[distance][org.maplibre.compose.expression.dsl.Feature.distance] - distance of
 *   feature to geometry
 *
 * ### Collections
 * - [list][org.maplibre.compose.expression.dsl.list] - build a list of expressions
 * - `Expression<ListValue<T>>.`[get][org.maplibre.compose.expression.dsl.get] - get value at index
 * - `Expression<ListValue<T>>.`[contains][org.maplibre.compose.expression.dsl.contains] - check
 *   whether list contains value
 * - `Expression<ListValue<T>>.`[indexOf][org.maplibre.compose.expression.dsl.indexOf] - check where
 *   the list contains value
 * - `Expression<ListValue<T>>.`[slice][org.maplibre.compose.expression.dsl.slice] - return a
 *   sub-list
 * - `Expression<ListValue<T>>.`[length][org.maplibre.compose.expression.dsl.length] - list length
 * - `Expression<ListValue<StringValue>>.`[join][org.maplibre.compose.expression.dsl.join] - join
 *   list items into a string
 * - `Expression<MapValue<T>>.`[get][org.maplibre.compose.expression.dsl.get] - get value
 * - `Expression<MapValue<T>>.`[has][org.maplibre.compose.expression.dsl.has] - check presence of
 *   key
 *
 * ### Strings
 * - `Expression<StringValue>.`[contains][org.maplibre.compose.expression.dsl.contains] - check if
 *   string contains another
 * - `Expression<StringValue>.`[indexOf][org.maplibre.compose.expression.dsl.indexOf] - check where
 *   string contains another
 * - `Expression<StringValue>.`[substring][org.maplibre.compose.expression.dsl.substring] - return a
 *   sub-string
 * - `Expression<StringValue>.`[length][org.maplibre.compose.expression.dsl.length] - string length
 * - `Expression<StringValue>.` [isSupportedScript][org.maplibre.compose.expression.dsl.isSupportedScript] -
 *   whether string is expected to render correctly
 * - `Expression<StringValue>.`[uppercase][org.maplibre.compose.expression.dsl.uppercase] -
 *   uppercase the string
 * - `Expression<StringValue>.`[lowercase][org.maplibre.compose.expression.dsl.lowercase] -
 *   lowercase the string
 * - `Expression<StringValue>.`[+][org.maplibre.compose.expression.dsl.plus] - concatenate the
 *   string
 * - `Expression<StringValue>.`[split][org.maplibre.compose.expression.dsl.split] - split the string
 *   into a list
 * - [resolvedLocale][org.maplibre.compose.expression.dsl.resolvedLocale] - return locale
 *
 * ### Format
 * - [format][org.maplibre.compose.expression.dsl.format] - format text with
 *   [span][org.maplibre.compose.expression.dsl.span]s of different text styling
 *
 * ### Color
 * - [rgb][org.maplibre.compose.expression.dsl.rgb], [rgba][org.maplibre.compose.expression.dsl.rgba] -
 *   create color from components
 * - `Expression<ColorValue>.` [toRgba][org.maplibre.compose.expression.dsl.toRgba] - deconstruct
 *   color into components
 *
 * ### Image
 * - [image][org.maplibre.compose.expression.dsl.image] - image for use in `iconImage`
 *
 * ### Variable binding
 * - [let][org.maplibre.compose.expression.dsl.let] - define variable within expression
 *
 * ### Other operators
 * - [call][org.maplibre.compose.expression.dsl.call] - call an operator that the DSL does not
 *   provide, with [verbatim][org.maplibre.compose.expression.dsl.verbatim] and
 *   [options][org.maplibre.compose.expression.dsl.options] arguments
 */
public sealed interface Expression<out T : ExpressionValue?> : CallArgument {
  /** Reinterprets this expression's static value type as [X] without changing the expression. */
  @Suppress("UNCHECKED_CAST")
  public fun <X : ExpressionValue?> cast(): Expression<X> = this as Expression<X>
}
