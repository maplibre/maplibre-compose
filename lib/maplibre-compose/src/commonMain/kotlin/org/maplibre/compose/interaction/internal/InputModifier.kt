package org.maplibre.compose.interaction.internal

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.Density
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.camera.internal.GestureInputTarget
import org.maplibre.compose.generated.Res
import org.maplibre.compose.generated.map
import org.maplibre.compose.generated.map_engaged
import org.maplibre.compose.generated.map_not_engaged

/** The composition locals that one [mapInput] node reads, resolved where the node is composed. */
internal class InputEnvironment(
  val contentDescription: String,
  val engaged: String,
  val notEngaged: String,
  val indication: Indication?,
)

@Composable
internal fun inputEnvironment(): InputEnvironment =
  InputEnvironment(
    contentDescription = stringResource(Res.string.map),
    engaged = stringResource(Res.string.map_engaged),
    notEngaged = stringResource(Res.string.map_not_engaged),
    indication = LocalIndication.current,
  )

/**
 * MapLibre Native recognizes the gestures: this node passes the pointer, scroll, key, and rotary
 * events to the map's gesture recognizer, delivers the taps it reports to click handlers, and plays
 * its notches as haptic feedback.
 *
 * [rotaryNotchPixels] is the scroll distance of one rotary detent; zero disables rotary zoom.
 */
@Composable
internal fun Modifier.mapInput(
  target: GestureInputTarget,
  captureClickPath: (TapFamily) -> ClickPath?,
  hasClickHandlers: (TapFamily) -> Boolean,
  options: InputConfiguration,
  density: Density,
  focusRequester: FocusRequester,
  focus: InputFocus,
  environment: InputEnvironment,
  rotaryNotchPixels: Float,
  boxZoom: BoxZoomPreview,
): Modifier {
  val gestures = target as NativeGestureTarget
  // The semantics block observes no snapshot state, so engagement is read here.
  val engaged = focus.isEngaged
  val currentOptions = rememberUpdatedState(options)
  val scope = rememberCoroutineScope()
  val haptics = rememberUpdatedState(rememberBearingHapticFeedback())
  val scrollConverter = rememberScrollConverter()
  val input =
    remember(gestures, focus) {
      NativeGestureInput(
        gestures,
        scope,
        focusRequester,
        focus,
        boxZoom,
        { currentOptions.value },
        captureClickPath,
        hasClickHandlers,
        { haptics.value(it) },
      )
    }
  DisposableEffect(input) { onDispose { input.cancel() } }

  val rotary = rotaryNotchPixels > 0f && rotaryNotchPixels.isFinite()
  focus.hasKeyBindings = true

  return this.semantics {
      contentDescription = environment.contentDescription
      stateDescription = if (engaged) environment.engaged else environment.notEngaged
    }
    // Key and rotary events reach the focused node, so these precede the focus target in the chain.
    .onKeyEvent {
      focus.isFocused &&
        (gestures.isGestureReady || it.type == KeyEventType.KeyUp) &&
        input.onKey(it)
    }
    .onRotaryScrollEvent {
      focus.isFocused &&
        gestures.isGestureReady &&
        rotary &&
        input.onRotary(it.verticalScrollPixels / rotaryNotchPixels)
    }
    .onFocusChanged {
      focus.onFocusChanged(it.isFocused)
      if (!it.isFocused) input.cancelKeys()
    }
    .focusRequester(focusRequester)
    .focusable()
    .pointerInput(input, scrollConverter) { with(input) { recognize(scrollConverter) } }
}
