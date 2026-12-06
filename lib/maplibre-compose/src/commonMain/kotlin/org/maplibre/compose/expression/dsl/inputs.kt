package org.maplibre.compose.expression.dsl

import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.AnyValue
import org.maplibre.compose.expression.value.FloatValue

/**
 * Gets the current zoom level. Note that in layer style properties, [zoom] may only appear as the
 * input to a top-level [step] or [interpolate] ([interpolateHcl], [interpolateLab],
 * [interpolateOklab], [interpolateOklch]) expression.
 */
public fun zoom(): Expression<FloatValue> = call("zoom")

/**
 * Gets the current pitch of the map in degrees.
 *
 * Can be used only in the filter of a [SymbolLayer][org.maplibre.compose.layer.SymbolLayer], where
 * it is evaluated each time symbols are placed.
 */
public fun pitch(): Expression<FloatValue> = call("pitch")

/**
 * Gets the current bearing of the map in degrees.
 *
 * Can be used only in the filter of a [SymbolLayer][org.maplibre.compose.layer.SymbolLayer], where
 * it is evaluated each time symbols are placed.
 */
public fun bearing(): Expression<FloatValue> = call("bearing")

/**
 * Gets the kernel density estimation of a pixel in a heatmap layer, which is a relative measure of
 * how many data points are crowded around a particular pixel. Can only be used in the expression
 * for the `color` parameter in a [HeatmapLayer][org.maplibre.compose.layer.HeatmapLayer].
 */
public fun heatmapDensity(): Expression<FloatValue> = call("heatmap-density")

/**
 * Gets the elevation in meters at the current point.
 *
 * For a [ColorReliefLayer][org.maplibre.compose.layer.ColorReliefLayer] `color` expression, this is
 * the elevation of a pixel above the vertical datum reference of the DEM tiles. For a
 * [FillExtrusionLayer][org.maplibre.compose.layer.FillExtrusionLayer] `color` expression, this is
 * the height above the ground.
 */
public fun elevation(): Expression<FloatValue> = call("elevation")

/**
 * Evaluates to null when [key] has no value.
 *
 * Use assertions such as [asBoolean], [asNumber], or [asString], or a conversion such as
 * [convertToColor], to give the runtime value a type and fallback. Set values through
 * [org.maplibre.compose.style.MapStyleState.globalState]. The base style's root `state` object
 * supplies defaults; replacing the base style resets all runtime values.
 */
public fun globalState(key: String): Expression<AnyValue?> = call("global-state", const(key))
