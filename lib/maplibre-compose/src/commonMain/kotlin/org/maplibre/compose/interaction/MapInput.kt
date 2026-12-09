package org.maplibre.compose.interaction

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.interaction.internal.rememberMapInput
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap

/**
 * Lets this composable control the map that a presentation shows for [state], with the same
 * pointer, scroll, key, and rotary input as [MaplibreMap].
 *
 * The composable must cover the presented map exactly, at the same density as the presentation. The
 * view under it must not consume pointer events. The composable draws the box-zoom selection while
 * the user drags it, and draws the [androidx.compose.foundation.LocalIndication] while it has
 * focus.
 *
 * Gesture settings come from the presentation's [GestureOptions], and click and gesture-start
 * callbacks come from its [MapInteractions]. While no presentation shows [state], this modifier
 * does nothing.
 *
 * @param state The map to control. The caller controls its lifetime.
 * @see MapState.panBy
 */
@ExperimentalMaplibreComposeApi
@Composable
public fun Modifier.mapInput(state: MapState): Modifier {
  val input = rememberMapInput(state, state.inputAttachment)
  return then(input.decoration).then(input.input)
}
