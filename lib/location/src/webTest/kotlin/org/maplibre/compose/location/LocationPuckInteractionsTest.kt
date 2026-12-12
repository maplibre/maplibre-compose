@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.maplibre.compose.location

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.browser.window
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.spatialk.geojson.Position

@OptIn(ExperimentalTestApi::class)
class LocationPuckInteractionsTest {

  @Test
  fun state_overload_dispatches_and_updates_interaction_handlers_on_live_map() = runComposeUiTest {
    val runtime = createMapRuntime { plugins += LocationPuckPlugin }
    val locationState =
      LocationState().apply {
        lastLocation =
          LocationMeasurement(position = Position(0.0, 0.0), measuredAt = Clock.System.now())
      }
    var clickEnabled by mutableStateOf(true)
    val calls = mutableListOf<Pair<String, ClickEvent>>()
    lateinit var mapState: MapState

    try {
      setContent {
        mapState =
          rememberMapState(
            runtime = runtime,
            initialCameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 14.0),
            baseStyle = BaseStyle.Empty,
          ) {
            BasicLocationPuckLayer(id = PuckId, locationState = locationState) {
              style =
                LocationPuckStyle(
                  color = Color.Red,
                  borderColor = Color.Red,
                  borderWidth = 0.dp,
                  shadowColor = Color.Transparent,
                  radius = 32.dp,
                )
              interactions {
                hitPadding = 12.dp
                onClick(
                  if (clickEnabled) {
                    { event ->
                      calls += "click" to event
                      ClickResult.Consume
                    }
                  } else {
                    null
                  },
                )
                onDoubleClick { event ->
                  calls += "double" to event
                  ClickResult.Consume
                }
                onLongClick { event ->
                  calls += "long" to event
                  ClickResult.Consume
                }
              }
            }
          }
        MaplibreMap(state = mapState, modifier = Modifier.fillMaxSize())
      }

      awaitBrowserCondition("style ready") { mapState.style.loadState is StyleLoadState.Ready }
      val size = onRoot().fetchSemanticsNode().size
      val centerPx = Offset(size.width / 2f, size.height / 2f)
      val centerDp = with(density) { DpOffset((size.width / 2).toDp(), (size.height / 2).toDp()) }

      awaitBrowserCondition("puck hittable") {
        mapState.queryRenderedFeatures(offset = centerDp, layerIds = setOf(PuckId)).isNotEmpty()
      }

      // Single click dispatches to onClick (waits past double-click timeout because onDoubleClick
      // is also registered).
      waitForIdle()
      onRoot().performMouseInput { click(centerPx) }
      mainClock.advanceTimeBy(1_000)
      awaitBrowserCondition("single click dispatched") { calls.any { it.first == "click" } }
      waitForIdle()
      assertEquals(listOf("click"), calls.map { it.first })

      // Double click dispatches to onDoubleClick.
      calls.clear()
      waitForIdle()
      onRoot().performMouseInput { doubleClick(centerPx) }
      awaitBrowserCondition("double click dispatched") { calls.any { it.first == "double" } }
      waitForIdle()
      assertEquals(listOf("double"), calls.map { it.first })

      // Long click dispatches to onLongClick.
      calls.clear()
      waitForIdle()
      onRoot().performTouchInput { down(0, centerPx) }
      mainClock.advanceTimeBy(1_000)
      awaitBrowserCondition("long click dispatched") { calls.any { it.first == "long" } }
      onRoot().performTouchInput { up(0) }
      waitForIdle()
      assertEquals(listOf("long"), calls.map { it.first })

      // Removing onClick on recomposition stops single-click dispatch while keeping onLongClick.
      calls.clear()
      runOnIdle { clickEnabled = false }
      waitForIdle()
      onRoot().performMouseInput { click(centerPx) }
      mainClock.advanceTimeBy(1_000)
      yieldBrowserLoop(50)
      waitForIdle()
      assertEquals(emptyList(), calls)

      onRoot().performTouchInput { down(0, centerPx) }
      mainClock.advanceTimeBy(1_000)
      awaitBrowserCondition("long click still dispatched after removing onClick") {
        calls.any { it.first == "long" }
      }
      onRoot().performTouchInput { up(0) }
      waitForIdle()
      assertEquals(listOf("long"), calls.map { it.first })

      // Clearing the location unmounts the puck layer from the live map.
      calls.clear()
      runOnIdle { locationState.lastLocation = null }
      awaitBrowserCondition("puck unmounted") {
        mapState.queryRenderedFeatures(offset = centerDp, layerIds = setOf(PuckId)).isEmpty()
      }

      onRoot().performTouchInput { down(0, centerPx) }
      mainClock.advanceTimeBy(1_000)
      onRoot().performTouchInput { up(0) }
      yieldBrowserLoop(50)
      waitForIdle()
      assertEquals(emptyList(), calls)
    } finally {
      withContext(NonCancellable) {
        runtime.close()
        runtime.awaitClosed()
      }
    }
  }

  private suspend fun ComposeUiTest.awaitBrowserCondition(
    description: String,
    timeoutMillis: Long = Timeout,
    condition: suspend () -> Boolean,
  ) {
    val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
    while (true) {
      mainClock.advanceTimeByFrame()
      if (condition()) return
      if (deadline.hasPassedNow()) {
        error("Timed out after ${timeoutMillis}ms waiting for: $description")
      }
      yieldBrowserLoop(16)
    }
  }

  private suspend fun yieldBrowserLoop(millis: Int) {
    Promise<JsAny?> { resolve, _ ->
        window.setTimeout(
          {
            resolve(null)
            null
          },
          millis,
        )
      }
      .await()
  }

  private companion object {
    const val PuckId = "user"
    const val Timeout = 30_000L
  }
}
