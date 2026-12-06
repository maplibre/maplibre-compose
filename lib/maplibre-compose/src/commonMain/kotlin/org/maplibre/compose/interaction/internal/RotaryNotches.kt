package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable

/**
 * The scroll distance, in pixels, that one detent of a rotary input such as a watch crown produces
 * in a rotary scroll event. Zero on hosts without rotary input, which disables rotary zoom.
 */
@Composable @ReadOnlyComposable internal expect fun rotaryNotchPixels(): Float
