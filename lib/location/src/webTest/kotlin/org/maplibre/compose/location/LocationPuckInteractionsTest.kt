@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.maplibre.compose.location

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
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
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.browser.window
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Rotation
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

@OptIn(ExperimentalTestApi::class)
class LocationPuckInteractionsTest {

  @Test
  fun updates_animate_and_reset_without_sources_or_viewport_reads() = runComposeUiTest {
    val runtime = createMapRuntime { plugins += LocationPuckPlugin }
    var location by mutableStateOf<Position?>(Position(179.0, 52.0))
    var bearing by mutableStateOf<Bearing?>(null)
    var accuracy by mutableStateOf<Rotation?>(15.degrees)
    var viewportReads = 0
    lateinit var mapState: MapState

    try {
      setContent {
        mapState =
          rememberMapState(
            runtime = runtime,
            initialCameraPosition = CameraPosition(center = Position(179.0, 52.0), zoom = 10.0),
            baseStyle = BaseStyle.Empty,
          ) {
            CompositionLocalProvider(
              LocalViewport providesComputed
                {
                  viewportReads++
                  null
                },
            ) {
              LocationPuckLayer(
                id = PuckId,
                location = location,
                bearing = bearing,
                bearingAccuracy = accuracy,
                accuracyRadius = 20.meters,
              ) {
                locationTransition = TransitionOptions(2.seconds)
              }
            }
          }
        MaplibreMap(state = mapState, modifier = Modifier.fillMaxSize())
      }

      awaitBrowserCondition("puck layer installed") {
        mapState.style.loadState is StyleLoadState.Ready && mapState.style.layers[PuckId] != null
      }
      val layer = checkNotNull(mapState.style.layers[PuckId])
      assertEquals(listOf(PuckId), mapState.style.layers.map { it.id })
      assertTrue(mapState.style.sources.toList().isEmpty())
      assertEquals(0, viewportReads)
      assertEquals(
        0.0,
        checkNotNull(layer.getProperty("puck-bearing-accuracy")).jsonPrimitive.double,
      )
      assertEquals(
        20.0,
        checkNotNull(layer.getProperty("puck-accuracy-radius")).jsonPrimitive.double,
      )
      assertEquals(2.seconds, checkNotNull(layer.getPaintTransition("puck-position")).duration)

      // First bearing measurement appears immediately (0ms transition); position moves across the
      // antimeridian.
      runOnIdle {
        location = Position(-179.0, 52.0)
        bearing = Bearing.North + 350.degrees
      }
      awaitBrowserCondition("first bearing applied") {
        layer.getProperty("puck-position")?.jsonArray?.get(0)?.jsonPrimitive?.double == -179.0
      }
      assertEquals(Duration.ZERO, checkNotNull(layer.getPaintTransition("puck-bearing")).duration)

      // Subsequent bearing update animates with the configured transition; sector shows accuracy.
      runOnIdle { bearing = Bearing.North + 10.degrees }
      awaitBrowserCondition("animated bearing applied") {
        layer.getProperty("puck-bearing")?.jsonPrimitive?.double == 10.0
      }
      assertEquals(2.seconds, checkNotNull(layer.getPaintTransition("puck-bearing")).duration)
      assertEquals(
        15.0,
        checkNotNull(layer.getProperty("puck-bearing-accuracy")).jsonPrimitive.double,
      )

      // Subsequent accuracy update animates.
      runOnIdle { accuracy = 25.degrees }
      awaitBrowserCondition("animated bearing accuracy applied") {
        layer.getProperty("puck-bearing-accuracy")?.jsonPrimitive?.double == 25.0
      }
      assertEquals(
        2.seconds,
        checkNotNull(layer.getPaintTransition("puck-bearing-accuracy")).duration,
      )

      // Clearing accuracy resets the sector to 0 immediately.
      runOnIdle { accuracy = null }
      awaitBrowserCondition("cleared bearing accuracy applied") {
        layer.getProperty("puck-bearing-accuracy")?.jsonPrimitive?.double == 0.0
      }
      assertEquals(
        Duration.ZERO,
        checkNotNull(layer.getPaintTransition("puck-bearing-accuracy")).duration,
      )

      // Clearing bearing resets bearing animation history so the next bearing appears immediately.
      runOnIdle { bearing = null }
      awaitBrowserCondition("cleared bearing applied") {
        layer.getPaintTransition("puck-bearing")?.duration == Duration.ZERO
      }
      runOnIdle { bearing = Bearing.North + 90.degrees }
      awaitBrowserCondition("restored bearing applied") {
        layer.getProperty("puck-bearing")?.jsonPrimitive?.double == 90.0
      }
      assertEquals(Duration.ZERO, checkNotNull(layer.getPaintTransition("puck-bearing")).duration)
    } finally {
      withContext(NonCancellable) {
        runtime.close()
        runtime.awaitClosed()
      }
    }
  }

  @Test
  fun state_overload_selects_the_more_accurate_heading() = runComposeUiTest {
    val runtime = createMapRuntime { plugins += LocationPuckPlugin }
    val state =
      LocationState().apply {
        lastLocation =
          LocationMeasurement(
            position = Position(11.0, 48.0),
            horizontalAccuracy = 12.meters,
            course = Bearing.North + 60.degrees,
            courseAccuracy = 30.degrees,
            measuredAt = Clock.System.now(),
          )
        lastHeading =
          HeadingMeasurement(
            bearing = Bearing.North + 90.degrees,
            reference = HeadingReference.TrueNorth,
            accuracy = 5.degrees,
            measuredAt = Clock.System.now(),
          )
      }
    lateinit var mapState: MapState

    try {
      setContent {
        mapState =
          rememberMapState(
            runtime = runtime,
            initialCameraPosition = CameraPosition(center = Position(11.0, 48.0), zoom = 12.0),
            baseStyle = BaseStyle.Empty,
          ) {
            LocationPuckLayer(id = PuckId, locationState = state)
          }
        MaplibreMap(state = mapState, modifier = Modifier.fillMaxSize())
      }

      awaitBrowserCondition("puck layer installed for heading selection") {
        mapState.style.loadState is StyleLoadState.Ready && mapState.style.layers[PuckId] != null
      }
      val layer = checkNotNull(mapState.style.layers[PuckId])
      assertEquals(90.0, checkNotNull(layer.getProperty("puck-bearing")).jsonPrimitive.double)
      assertEquals(
        12.0,
        checkNotNull(layer.getProperty("puck-accuracy-radius")).jsonPrimitive.double,
      )
      assertEquals(
        5.0,
        checkNotNull(layer.getProperty("puck-bearing-accuracy")).jsonPrimitive.double,
      )

      // When heading becomes less accurate than course, the puck switches to course.
      runOnIdle { state.lastHeading = state.lastHeading!!.copy(accuracy = 40.degrees) }
      awaitBrowserCondition("course selected over less accurate heading") {
        layer.getProperty("puck-bearing")?.jsonPrimitive?.double == 60.0
      }
      assertEquals(
        30.0,
        checkNotNull(layer.getProperty("puck-bearing-accuracy")).jsonPrimitive.double,
      )

      // Clearing heading and course accuracy keeps course bearing with 0 accuracy sector.
      runOnIdle {
        state.lastHeading = null
        state.lastLocation = state.lastLocation!!.copy(courseAccuracy = null)
      }
      awaitBrowserCondition("course accuracy cleared") {
        layer.getProperty("puck-bearing-accuracy")?.jsonPrimitive?.double == 0.0
      }
      assertEquals(60.0, checkNotNull(layer.getProperty("puck-bearing")).jsonPrimitive.double)
    } finally {
      withContext(NonCancellable) {
        runtime.close()
        runtime.awaitClosed()
      }
    }
  }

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
            LocationPuckLayer(id = PuckId, locationState = locationState) {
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
                  handler =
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
