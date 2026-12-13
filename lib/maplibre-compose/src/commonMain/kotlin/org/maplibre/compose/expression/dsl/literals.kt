package org.maplibre.compose.expression.dsl

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import kotlin.jvm.JvmName
import kotlin.time.Duration
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyPairOrTriple
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.internal.DpTextOffsetCalculation
import org.maplibre.compose.expression.internal.JsonLiteral
import org.maplibre.compose.expression.internal.TextUnitCalculation
import org.maplibre.compose.expression.internal.TextUnitOffsetCalculation
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.ColorListValue
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.DpPaddingValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.EnumValue
import org.maplibre.compose.expression.value.FloatOffsetValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.IntValue
import org.maplibre.compose.expression.value.ListValue
import org.maplibre.compose.expression.value.MillisecondsValue
import org.maplibre.compose.expression.value.NullValue
import org.maplibre.compose.expression.value.ProjectionValue
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.expression.value.SymbolAnchor
import org.maplibre.compose.expression.value.TextUnitOffsetValue
import org.maplibre.compose.expression.value.TextUnitValue
import org.maplibre.compose.expression.value.TextVariableAnchorOffsetValue
import org.maplibre.compose.expression.value.VectorValue
import org.maplibre.compose.style.ProjectionTransition

/** Creates a literal expression for a [String] value. */
public fun const(string: String): Expression<StringValue> = JsonLiteral(JsonPrimitive(string))

/** Creates a literal expression for a named style value. */
public fun <T : EnumValue> const(value: T): Expression<T> = JsonLiteral(JsonPrimitive(value.value))

/** Creates a literal expression for a dimensionless [Float] value. */
public fun const(float: Float): Expression<FloatValue> = JsonLiteral(JsonPrimitive(float))

/** Creates a literal expression for an dimensionless [Int] value. */
public fun const(int: Int): Expression<IntValue> = JsonLiteral(JsonPrimitive(int.toFloat()))

/** Creates a literal expression for a [Dp] value. */
public fun const(dp: Dp): Expression<DpValue> = JsonLiteral(JsonPrimitive(dp.value))

/**
 * Creates a literal expression for a specified [TextUnit] value in SP or EM. It can be provided in
 * either unit, and will resolve to one at runtime depending on the property it is used in.
 */
public fun const(textUnit: TextUnit): Expression<TextUnitValue> = TextUnitCalculation.of(textUnit)

/**
 * Creates a literal expression for a [Duration] value.
 *
 * The duration will be rounded to the nearest whole milliseconds.
 */
public fun const(duration: Duration): Expression<MillisecondsValue> =
  JsonLiteral(JsonPrimitive(duration.inWholeMilliseconds.toFloat()))

/** Creates a literal expression for a [Boolean] value. */
public fun const(bool: Boolean): Expression<BooleanValue> =
  if (bool) JsonLiteral.True else JsonLiteral.False

/** Creates a literal expression for a [Color] value. */
public fun const(color: Color): Expression<ColorValue> = JsonLiteral(color.toRgbaJson())

/** Creates a literal expression for an [Offset] value. */
public fun const(offset: Offset): Expression<FloatOffsetValue> =
  JsonLiteral(JsonArray(listOf(JsonPrimitive(offset.x), JsonPrimitive(offset.y))), wrapArray = true)

/** Creates a literal expression for a [DpOffset] value. */
public fun const(dpOffset: DpOffset): Expression<DpOffsetValue> =
  JsonLiteral(
    JsonArray(listOf(JsonPrimitive(dpOffset.x.value), JsonPrimitive(dpOffset.y.value))),
    wrapArray = true,
  )

/** Creates a literal expression for a [DpPadding] value. */
public fun const(padding: DpPadding): Expression<DpPaddingValue> =
  // Style order is top, right, bottom, left.
  JsonLiteral(
    JsonArray(
      listOf(
        JsonPrimitive(padding.top.value),
        JsonPrimitive(padding.right.value),
        JsonPrimitive(padding.bottom.value),
        JsonPrimitive(padding.left.value),
      ),
    ),
    wrapArray = true,
  )

/** Creates a literal expression for a [ProjectionTransition] value. */
@ExperimentalMaplibreComposeApi
public fun const(transition: ProjectionTransition): Expression<ProjectionValue> =
  // Never wrapped: the spec reads a bare `[from, to, progress]` as a projection transition state,
  // while a `literal` array is typed as an array and fails projection validation.
  JsonLiteral(
    JsonArray(
      listOf(
        JsonPrimitive(transition.from.value),
        JsonPrimitive(transition.to.value),
        JsonPrimitive(transition.progress),
      ),
    ),
  )

/** Creates a literal expression for a list of strings. */
@JvmName("constStringList")
public fun const(list: List<String>): Expression<ListValue<StringValue>> =
  JsonLiteral(JsonArray(list.map(::JsonPrimitive)), wrapArray = true)

/** Creates a literal expression for a list of named style values. */
@JvmName("constEnumList")
public fun <T : EnumValue> const(list: List<T>): Expression<ListValue<T>> =
  JsonLiteral(JsonArray(list.map { JsonPrimitive(it.value) }), wrapArray = true)

/** Creates a literal expression for a list of numbers. */
@JvmName("constNumberList")
public fun const(list: List<Number>): Expression<VectorValue<Number>> =
  JsonLiteral(JsonArray(list.map { JsonPrimitive(it.toFloat()) }), wrapArray = true)

/** Creates a literal expression for a list of colors. */
@JvmName("constColorList")
public fun const(list: List<Color>): Expression<ColorListValue> =
  JsonLiteral(JsonArray(list.map { it.toRgbaJson() }), wrapArray = true)

/**
 * Creates an expression for [TextVariableAnchorOffsetValue], used by
 * [SymbolLayer][org.maplibre.compose.layer.SymbolLayer]'s `textVariableAnchorOffset` parameter.
 *
 * Offsets use the same SP, EM, and DP conversion as [textOffset], relative to the layer's text
 * size. Anchors may repeat, and their order determines the placement preference.
 */
public fun textVariableAnchorOffset(
  @IntentionallyPairOrTriple(
    reason = ExemptionReason.API_DESIGN,
    description = "Matches Kotlin's `anchor to offset` DSL syntax.",
  )
  vararg pairs: Pair<SymbolAnchor, Expression<TextUnitOffsetValue>>,
): Expression<TextVariableAnchorOffsetValue> =
  list(pairs.flatMap { (anchor, offset) -> listOf(const(anchor), offset) }).cast()

/** Creates a literal expression for a 2D [Offset]. */
public fun offset(x: Float, y: Float): Expression<FloatOffsetValue> = const(Offset(x, y))

/** Creates a literal expression for a 2D [DpOffset]. */
public fun offset(x: Dp, y: Dp): Expression<DpOffsetValue> = const(DpOffset(x, y))

/**
 * Creates a text offset with a fixed DP distance, independent of font scale and label size.
 *
 * As with SP offsets, the layer's text size must not use zoom interpolation.
 *
 * Use the [TextUnit] overload for offsets that scale with accessibility text size (SP) or the
 * label's text size (EM).
 */
public fun textOffset(x: Dp, y: Dp): Expression<TextUnitOffsetValue> = DpTextOffsetCalculation(x, y)

/**
 * Creates a text offset in SP or EM. Both components must have the same [TextUnitType].
 *
 * SP offsets scale with accessibility text size; EM offsets also scale with the label's text size.
 */
public fun textOffset(x: TextUnit, y: TextUnit): Expression<TextUnitOffsetValue> =
  TextUnitOffsetCalculation.of(x, y)

/** Creates a literal expression for a [DpPadding] value. */
public fun padding(left: Dp, top: Dp, right: Dp, bottom: Dp): Expression<DpPaddingValue> =
  const(DpPadding(left = left, top = top, right = right, bottom = bottom))

/**
 * Creates a literal expression for a `null` value.
 *
 * MapLibre accepts a `null` literal only where it expects a value of unknown type, so the result
 * has the type [NullValue] and is not assignable to a nullable expression type such as
 * `Expression<StringValue?>`. See [NullValue] for where it can be used. To leave a layer property
 * unset, pass Kotlin `null` to the layer instead.
 */
public fun nil(): Expression<NullValue> = JsonLiteral.Null

private fun Color.toRgbaJson(): JsonPrimitive =
  toArgb().let {
    JsonPrimitive("rgba(${(it shr 16) and 0xFF}, ${(it shr 8) and 0xFF}, ${it and 0xFF}, $alpha)")
  }
