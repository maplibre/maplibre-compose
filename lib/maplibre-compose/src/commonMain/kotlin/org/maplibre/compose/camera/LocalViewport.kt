package org.maplibre.compose.camera

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf

/**
 * The viewport of the enclosing map overlay or style content.
 *
 * An interactive map provides [org.maplibre.compose.map.MapState.viewport], which is null until the
 * map has rendered a frame. A snapshotter provides the viewport of the capture request it is
 * evaluating for. A composition that reads this value recomposes when the viewport changes.
 */
public val LocalViewport: ProvidableCompositionLocal<Viewport?> = compositionLocalOf { null }
