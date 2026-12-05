package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Density
import org.maplibre.compose.camera.internal.CameraInputTarget
import org.maplibre.compose.camera.internal.GestureInputTarget

/** GL JS takes no input of its own, so compose's recognizers drive its camera. */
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
): Modifier =
  composeMapInput(
    target as CameraInputTarget,
    captureClickPath,
    hasClickHandlers,
    options,
    density,
    focusRequester,
    focus,
    environment,
    rotaryNotchPixels,
    boxZoom,
  )
