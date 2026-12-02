@file:OptIn(
  ExperimentalAtomicApi::class,
  ExperimentalMaplibreComposeApi::class,
  ExperimentalTestApi::class,
)

package org.maplibre.compose.interaction

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.internal.RecognitionMapTag
import org.maplibre.compose.interaction.internal.mapNode
import org.maplibre.compose.map.UnconfinedMain
import org.maplibre.compose.map.mapRuntimeForTest
import org.maplibre.compose.mlnffi.runPlainComposeUiTest
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi
import org.maplibre.nativeffi.GestureAnchor as FfiGestureAnchor
import org.maplibre.nativeffi.GestureDragAction
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.ScreenBox
import org.maplibre.nativeffi.ScreenPoint

class MapInputModifierTest {
  private val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
  private val state = runtime.createMapState(BaseStyle.Empty)
  private val target = RecordingRecognizerTarget(state)

  @AfterTest
  fun closeMap() {
    state.close()
    runtime.close()
  }

  @Test
  fun a_presented_map_pans_when_the_modifier_recognizes_a_drag() = runPlainComposeUiTest {
    setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
    waitForIdle()
    mapNode().performTouchInput {
      down(center)
      moveBy(Offset(200f, 0f))
      up()
    }
    waitForIdle()
    assertTrue(target.inputs.first() is GestureInput.PointerDown, "inputs: ${target.inputs}")
    assertTrue(target.inputs.any { it is GestureInput.PointerMove }, "inputs: ${target.inputs}")
    assertTrue(target.inputs.last() is GestureInput.PointerUp, "inputs: ${target.inputs}")
  }

  @Test
  fun a_disabled_drag_binding_does_not_pan() = runPlainComposeUiTest {
    setContent {
      Box(
        Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state) {
          drag { enabled = false }
        },
      )
    }
    waitForIdle()
    mapNode().performTouchInput {
      down(center)
      moveBy(Offset(200f, 0f))
      up()
    }
    waitForIdle()
    assertTrue(
      target.inputs.none { it is GestureInput.PointerMove },
      "a disabled drag binding still moved a pointer: ${target.inputs}",
    )
  }

  @Test
  fun the_quick_zoom_binding_sets_the_recognizer_direction_and_anchor() = runPlainComposeUiTest {
    setContent {
      Box(
        Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state) {
          tapDrag {
            direction = QuickZoomDirection.UpZoomsIn
            anchor = GestureAnchor.Input
          }
        },
      )
    }
    waitForIdle()
    val options = checkNotNull(target.options)
    val tapDrag = options.gestures.tapDrag
    assertTrue(checkNotNull(tapDrag.zoomPerPx) < 0.0, "dragging up didn't zoom in: $options")
    assertEquals(FfiGestureAnchor.FOCAL_POINT, tapDrag.anchor)
  }

  @Test
  fun starting_from_no_bindings_ignores_a_drag() = runPlainComposeUiTest {
    setContent {
      Box(
        Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state, InteractionBindings.None),
      )
    }
    waitForIdle()
    mapNode().performTouchInput {
      down(center)
      moveBy(Offset(200f, 0f))
      up()
    }
    waitForIdle()
    assertEquals(emptyList(), target.inputs, "a drag reached the map without bindings")
  }

  @Test
  fun the_modifier_does_nothing_while_no_map_is_presented() = runPlainComposeUiTest {
    val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
    val state = runtime.createMapState(BaseStyle.Empty)
    try {
      setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
      waitForIdle()
      mapNode().performTouchInput {
        down(center)
        moveBy(Offset(200f, 0f))
        up()
      }
      waitForIdle()
    } finally {
      state.close()
      runtime.close()
    }
  }

  @Test
  fun a_shift_drag_draws_the_selection_over_the_presented_map() = runPlainComposeUiTest {
    target.result = { input ->
      RecordingRecognizerTarget.NoResult.copy(
        boxZoomActive = input is GestureInput.PointerMove,
        boxZoom = ScreenBox(ScreenPoint(20.0, 20.0), ScreenPoint(120.0, 80.0)),
      )
    }
    setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
    waitForIdle()
    val map = mapNode()
    // The middle of the selection, which the recognizer reports in dp.
    val probeX = with(density) { 70.dp.roundToPx() }
    val probeY = with(density) { 50.dp.roundToPx() }
    val before = map.captureToImage().toPixelMap()[probeX, probeY]
    map.performKeyInput { keyDown(Key.ShiftLeft) }
    map.performMouseInput {
      moveTo(Offset(20f, 20f))
      press()
      moveTo(Offset(120f, 80f))
    }
    waitForIdle()
    val down = target.inputs.filterIsInstance<GestureInput.PointerDown>().single()
    assertEquals(GestureDragAction.BOX_ZOOM, down.value.dragAction)
    assertTrue(
      before != map.captureToImage().toPixelMap()[probeX, probeY],
      "no selection was drawn",
    )
    map.performMouseInput { release() }
    map.performKeyInput { keyUp(Key.ShiftLeft) }
    waitForIdle()
    assertEquals(before, map.captureToImage().toPixelMap()[probeX, probeY])
  }

  @Test
  fun focus_shows_the_current_indication() = runPlainComposeUiTest {
    val indication = RecordingIndication()
    setContent {
      CompositionLocalProvider(LocalIndication provides indication) {
        Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state))
      }
    }
    waitForIdle()
    mapNode().requestFocus()
    waitForIdle()
    assertTrue(indication.interactions.any { it is FocusInteraction.Focus })
  }
}

private class RecordingIndication : IndicationNodeFactory {
  val interactions = mutableListOf<Interaction>()

  override fun create(interactionSource: InteractionSource): DelegatableNode =
    object : Modifier.Node() {
      override fun onAttach() {
        coroutineScope.launch { interactionSource.interactions.collect { interactions += it } }
      }
    }

  override fun equals(other: Any?): Boolean = other === this

  override fun hashCode(): Int = System.identityHashCode(this)
}
