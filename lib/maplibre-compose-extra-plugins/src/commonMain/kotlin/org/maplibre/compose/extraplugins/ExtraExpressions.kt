package org.maplibre.compose.extraplugins

import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.call
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.FloatValue

/**
 * Evaluates to the ground resolution at the camera center in meters per logical pixel
 * (`org.maplibre.camera-scale`).
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public fun cameraScale(): Expression<FloatValue> = call("org.maplibre.camera-scale")

/**
 * Linearly blends two straight-RGBA colors [first] and [second] by [factor] clamped to `0..1`
 * (`org.maplibre.mix-color`).
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public fun mixColor(
  first: Expression<ColorValue>,
  second: Expression<ColorValue>,
  factor: Expression<FloatValue>,
): Expression<ColorValue> = call("org.maplibre.mix-color", first, second, factor)

/**
 * Picks black or white for higher WCAG 2.1 contrast against [background]
 * (`org.maplibre.contrast-color`).
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public fun contrastColor(background: Expression<ColorValue>): Expression<ColorValue> =
  call("org.maplibre.contrast-color", background)

/**
 * Picks whichever of [first] or [second] has the higher WCAG 2.1 contrast ratio against
 * [background] (`org.maplibre.contrast-color`).
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public fun contrastColor(
  background: Expression<ColorValue>,
  first: Expression<ColorValue>,
  second: Expression<ColorValue>,
): Expression<ColorValue> = call("org.maplibre.contrast-color", background, first, second)
