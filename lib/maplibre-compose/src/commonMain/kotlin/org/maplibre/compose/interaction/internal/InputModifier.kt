package org.maplibre.compose.interaction.internal

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.generated.Res
import org.maplibre.compose.generated.map
import org.maplibre.compose.generated.map_engaged
import org.maplibre.compose.generated.map_not_engaged
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState

/**
 * The live camera target and click path of one presented [MapState]. [confirmInstantClick] returns
 * a [ClickPath] when a tap is a click at once, with no wait for a second tap.
 */
internal class MapInputAttachment(
  val target: GestureInputTarget,
  val captureClickPath: (TapFamily) -> ClickPath?,
  val confirmInstantClick: suspend (ClickEvent) -> ClickPath?,
  val gestureOptions: () -> GestureOptions,
  val interactions: () -> MapInteractions,
  val setEngaged: (Boolean) -> Unit,
)

/**
 * [input] recognizes input on the node that covers the map. [decoration] draws the box-zoom
 * selection and focus indication over the map.
 */
internal class MapInputModifiers(val input: Modifier, val decoration: Modifier)

/**
 * Holds one input node's focus and box-zoom state across changes of [source], and reports its
 * engagement to the current [source], again once that source's map is presented. A null [source]
 * yields empty modifiers.
 */
@Composable
internal fun rememberMapInput(state: MapState, source: MapInputAttachment?): MapInputModifiers {
  val target = source?.target
  val attached = target != null && state.currentMapAttachment?.session === target
  val currentSource = rememberUpdatedState(source)
  val focusRequester = remember { FocusRequester() }
  val focus = remember { InputFocus { engaged -> currentSource.value?.setEngaged(engaged) } }
  val boxZoom = remember(target) { BoxZoomPreview() }
  LaunchedEffect(target, attached) { if (attached) focus.replay() }
  if (source == null || target == null) return MapInputModifiers(Modifier, Modifier)

  // Scoped to target so a queued click on an outgoing map keeps reading that map's callbacks.
  val attachedSource = remember(target) { mutableStateOf(source) }.apply { value = source }
  // The semantics block observes no snapshot state, so engagement is read here.
  val engaged = focus.isEngaged
  val scope = rememberCoroutineScope()
  val haptics = rememberUpdatedState(rememberBearingHapticFeedback())
  val scrollConverter = rememberScrollConverter()
  val input =
    remember(target, focus) {
      EngineGestureInput(
        target = target,
        scope = scope,
        focusRequester = focusRequester,
        focus = focus,
        boxZoom = boxZoom,
        gestureOptions = { attachedSource.value.gestureOptions() },
        interactions = { attachedSource.value.interactions() },
        captureClickPath = { attachedSource.value.captureClickPath(it) },
        confirmInstantClick = { attachedSource.value.confirmInstantClick(it) },
        onHaptic = { haptics.value(it) },
      )
    }
  DisposableEffect(input) { onDispose { input.cancel() } }

  val rotaryNotchPixels = rotaryNotchPixels()
  val rotary = rotaryNotchPixels > 0f && rotaryNotchPixels.isFinite()
  val mapLabel = stringResource(Res.string.map)
  val engagedLabel = stringResource(Res.string.map_engaged)
  val notEngagedLabel = stringResource(Res.string.map_not_engaged)

  return MapInputModifiers(
    input =
      Modifier.semantics {
          contentDescription = mapLabel
          stateDescription = if (engaged) engagedLabel else notEngagedLabel
        }
        // Key and rotary events reach the focused node, so these precede the focus target in the
        // chain.
        .onKeyEvent {
          focus.isFocused &&
            (target.isGestureReady || it.type == KeyEventType.KeyUp) &&
            input.onKey(it)
        }
        .onRotaryScrollEvent {
          focus.isFocused &&
            target.isGestureReady &&
            rotary &&
            input.onRotary(it.verticalScrollPixels / rotaryNotchPixels)
        }
        .onFocusChanged {
          focus.onFocusChanged(it.isFocused)
          if (!it.isFocused) input.cancelKeys()
        }
        .focusRequester(focusRequester)
        .focusable()
        .pointerInput(input, scrollConverter) { with(input) { recognize(scrollConverter) } },
    decoration =
      Modifier.drawBoxZoom(boxZoom)
        .indication(focus.indicationInteractions, LocalIndication.current),
  )
}
