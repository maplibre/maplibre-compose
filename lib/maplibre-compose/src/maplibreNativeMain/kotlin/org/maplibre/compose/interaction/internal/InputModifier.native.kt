package org.maplibre.compose.interaction.internal

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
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
import org.maplibre.compose.camera.internal.GestureInputTarget

/**
 * MapLibre Native recognizes the gestures: this node translates the pointer, scroll, key, and
 * rotary events into the map's gesture recognizer's input, delivers the taps it reports to click
 * handlers, and plays its notches as haptic feedback.
 */
@Composable
internal actual fun Modifier.mapInput(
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
  SideEffect { input.configure(options) }

  val keys = options.hasCameraKeys
  val rotary =
    options.bindings.rotary.enabled &&
      options.camera.settings.zoom.enabled &&
      rotaryNotchPixels > 0f &&
      rotaryNotchPixels.isFinite()
  focus.hasKeyBindings = keys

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
    .focusable(enabled = keys || rotary || focus.claimedKeys.isNotEmpty())
    .pointerInput(input, scrollConverter) { with(input) { recognize(scrollConverter) } }
}
