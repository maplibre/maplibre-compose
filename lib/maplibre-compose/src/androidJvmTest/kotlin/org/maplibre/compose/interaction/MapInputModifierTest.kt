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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.internal.UnconfinedMain
import org.maplibre.compose.map.internal.runPlainComposeUiTest
import org.maplibre.compose.map.mapRuntimeForTest
import org.maplibre.compose.style.BaseStyle
import org.maplibre.nativeffi.GestureDragAction
import org.maplibre.nativeffi.GestureEvent
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureMode
import org.maplibre.nativeffi.GesturePointerFlag
import org.maplibre.nativeffi.GestureTap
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
  fun a_touch_reaches_the_recognizer_able_to_pan_and_pinch() = runPlainComposeUiTest {
    setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
    waitForIdle()
    mapNode().performTouchInput {
      down(center)
      moveBy(Offset(200f, 0f))
      up()
    }
    waitForIdle()
    val down = target.inputs.first()
    assertTrue(down is GestureInput.PointerDown, "inputs: ${target.inputs}")
    assertEquals(GestureDragAction.PAN, down.value.dragAction)
    assertTrue(GesturePointerFlag.ALLOW_PINCH in down.value.flags, "flags: ${down.value.flags}")
    assertTrue(target.inputs.any { it is GestureInput.PointerMove }, "inputs: ${target.inputs}")
    assertTrue(target.inputs.last() is GestureInput.PointerUp, "inputs: ${target.inputs}")
  }

  @Test
  fun the_recognizer_waits_for_compose_touch_slop() = runPlainComposeUiTest {
    var touchSlop = 0f
    setContent {
      touchSlop = LocalViewConfiguration.current.touchSlop / LocalDensity.current.density
      Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state))
    }
    waitForIdle()
    // Compose starts the node's pointer input with its first event.
    mapNode().performTouchInput {
      down(center)
      up()
    }
    waitForIdle()
    assertEquals(touchSlop.toDouble(), target.slops?.touch)
  }

  @Test
  fun a_tap_that_is_an_instant_click_is_confirmed_without_waiting_for_a_second_tap() =
    runPlainComposeUiTest {
      // The recognizer reports each lift as a tap that a second tap may still pair with.
      target.result = { input ->
        RecordingRecognizerTarget.NoResult.copy(
          events =
            when (input) {
              is GestureInput.PointerUp ->
                listOf(GestureEvent.Tap(GestureTap(input.value.id, input.value.position)))
              is GestureInput.ConfirmTap ->
                listOf(GestureEvent.SingleTap(GestureTap(input.value.id, ScreenPoint())))
              else -> emptyList()
            },
        )
      }
      setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
      waitForIdle()
      for (instant in listOf(false, true)) {
        target.inputs.clear()
        target.instantDeliveries = 0
        target.fallbackCaptures = 0
        target.isInstantClick = { instant }
        mapNode().performTouchInput {
          down(center)
          up()
        }
        waitForIdle()
        assertEquals(
          instant,
          target.inputs.any { it is GestureInput.ConfirmTap },
          "inputs: ${target.inputs}",
        )
        assertEquals(if (instant) 1 else 0, target.instantDeliveries)
        assertEquals(0, target.fallbackCaptures)
      }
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
    val modes = target.inputs.filterIsInstance<GestureInput.Modes>().last()
    assertTrue(GestureMode.BOX_ZOOM in modes.value, "modes: $modes")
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
  fun a_wheel_zooms_around_the_pointer_or_the_camera_center() = runPlainComposeUiTest {
    setContent { Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state)) }
    waitForIdle()
    fun scrollAnchored(): Boolean {
      target.inputs.clear()
      mapNode().performMouseInput {
        moveTo(Offset(10f, 10f))
        scroll(-1f)
      }
      waitForIdle()
      val delta = target.inputs.filterIsInstance<GestureInput.Delta>().single()
      assertTrue(delta.value.zoom > 0.0, "delta: ${delta.value}")
      return delta.value.hasAnchor
    }

    assertTrue(scrollAnchored(), "the wheel didn't zoom around the pointer")
    target.gestureOptions = GestureOptions { scroll { anchor = GestureAnchor.CameraCenter } }
    assertTrue(!scrollAnchored(), "the wheel didn't zoom around the camera center")
  }

  @Test
  fun a_camera_key_the_recognizer_does_not_use_reaches_the_parent() = runPlainComposeUiTest {
    val parentKeys = mutableListOf<Key>()
    setContent {
      Box(
        Modifier.onKeyEvent {
          if (it.type == KeyEventType.KeyDown) parentKeys += it.key
          false
        },
      ) {
        Box(Modifier.fillMaxSize().testTag(RecognitionMapTag).mapInput(state))
      }
    }
    waitForIdle()
    val map = mapNode()
    map.requestFocus()
    map.performKeyInput { pressKey(Key.Enter) }
    waitForIdle()

    // As when panning is off: the recognizer moves nothing.
    target.result = { RecordingRecognizerTarget.NoResult.copy(handled = false) }
    map.performKeyInput { pressKey(Key.DirectionLeft) }
    waitForIdle()
    assertEquals(listOf(Key.DirectionLeft), parentKeys)

    target.result = { RecordingRecognizerTarget.NoResult.copy(handled = true) }
    map.performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(listOf(Key.DirectionLeft), parentKeys, "the map didn't claim a key it used")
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

private const val RecognitionMapTag = "recognition-map"

private fun ComposeUiTest.mapNode(): SemanticsNodeInteraction =
  onNodeWithTag(RecognitionMapTag, useUnmergedTree = true)
