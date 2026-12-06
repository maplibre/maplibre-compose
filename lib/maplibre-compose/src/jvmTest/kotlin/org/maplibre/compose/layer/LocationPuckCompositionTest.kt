package org.maplibre.compose.layer

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.testClickEvent
import org.maplibre.compose.interaction.testFeatureClickEvent
import org.maplibre.compose.location.HeadingMeasurement
import org.maplibre.compose.location.HeadingReference
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.internal.BaseStyleContext
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.rememberStyleComposition
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Rotation
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

@OptIn(ExperimentalTestApi::class)
class LocationPuckCompositionTest {
  @Test
  fun updatesAnimateAndResetWithoutSourcesOrViewportReads() = runComposeUiTest {
    var latest: StyleSnapshot? = null
    var location by mutableStateOf<Position?>(Position(179.0, 52.0))
    var bearing by mutableStateOf<Bearing?>(null)
    var accuracy by mutableStateOf<Rotation?>(15.degrees)
    var viewportReads = 0
    setContent {
      val revision by
        rememberStyleComposition(
          maybeStyle = Style,
          baseStyle = { it },
          content = {
            CompositionLocalProvider(
              LocalViewport providesComputed
                {
                  viewportReads++
                  null
                },
            ) {
              BasicLocationPuckLayer(
                id = "user",
                location = location,
                bearing = bearing,
                bearingAccuracy = accuracy,
                accuracyRadius = 20.meters,
              ) {
                locationTransition = TransitionOptions(2.seconds)
              }
            }
          },
        )
      LaunchedEffect(revision) { latest = revision }
    }
    fun paint(name: String): JsonElement = checkNotNull(latest).paint("user").getValue(name)
    waitForIdle()
    assertEquals(listOf("user"), checkNotNull(latest).layers.map { it.definition.id })
    assertTrue(checkNotNull(latest).sources.isEmpty())
    assertEquals(0, viewportReads)
    assertEquals(0.0, paint("puck-bearing-accuracy").jsonPrimitive.double)
    assertEquals(20.0, paint("puck-accuracy-radius").jsonPrimitive.double)
    assertEquals(
      2000.0,
      paint("puck-position-transition").jsonObject.getValue("duration").jsonPrimitive.double,
    )

    runOnIdle {
      location = Position(-179.0, 52.0)
      bearing = Bearing.North + 350.degrees
    }
    waitForIdle()
    // The puck itself moves the shorter way, across the antimeridian.
    assertEquals(-179.0, paint("puck-position").jsonArray[0].jsonPrimitive.double)
    assertEquals(
      0.0,
      paint("puck-bearing-transition").jsonObject.getValue("duration").jsonPrimitive.double,
    )
    runOnIdle { bearing = Bearing.North + 10.degrees }
    waitForIdle()
    assertEquals(
      2000.0,
      paint("puck-bearing-transition").jsonObject.getValue("duration").jsonPrimitive.double,
    )
    assertEquals(15.0, paint("puck-bearing-accuracy").jsonPrimitive.double)
    runOnIdle { accuracy = 25.degrees }
    waitForIdle()
    assertEquals(25.0, paint("puck-bearing-accuracy").jsonPrimitive.double)
    assertEquals(
      2000.0,
      paint("puck-bearing-accuracy-transition")
        .jsonObject
        .getValue("duration")
        .jsonPrimitive
        .double,
    )
    runOnIdle { accuracy = null }
    waitForIdle()
    assertEquals(0.0, paint("puck-bearing-accuracy").jsonPrimitive.double)
    assertEquals(
      0.0,
      paint("puck-bearing-accuracy-transition")
        .jsonObject
        .getValue("duration")
        .jsonPrimitive
        .double,
    )
    runOnIdle { accuracy = 250.degrees }
    waitForIdle()
    assertEquals(180.0, paint("puck-bearing-accuracy").jsonPrimitive.double)
    assertEquals(
      0.0,
      paint("puck-bearing-accuracy-transition")
        .jsonObject
        .getValue("duration")
        .jsonPrimitive
        .double,
    )
    runOnIdle { location = null }
    waitForIdle()
    assertTrue(checkNotNull(latest).layers.isEmpty())
    runOnIdle { location = Position(-178.0, 52.0) }
    waitForIdle()
    assertEquals(-178.0, paint("puck-position").jsonArray[0].jsonPrimitive.double)
    assertEquals(
      0.0,
      paint("puck-bearing-transition").jsonObject.getValue("duration").jsonPrimitive.double,
    )
  }

  @Test
  fun stateOverloadSelectsTheMoreAccurateHeading() = runComposeUiTest {
    var latest: StyleSnapshot? = null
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
    setContent {
      val revision by
        rememberStyleComposition(
          maybeStyle = Style,
          baseStyle = { it },
          content = {
            BasicLocationPuckLayer(id = "user", locationState = state)
          },
        )
      LaunchedEffect(revision) { latest = revision }
    }
    waitForIdle()
    val paint = checkNotNull(latest).paint("user")
    assertEquals(90.0, paint.getValue("puck-bearing").jsonPrimitive.double)
    assertEquals(12.0, paint.getValue("puck-accuracy-radius").jsonPrimitive.double)
    assertEquals(5.0, paint.getValue("puck-bearing-accuracy").jsonPrimitive.double)
    runOnIdle { state.lastHeading = state.lastHeading!!.copy(accuracy = 40.degrees) }
    waitForIdle()
    val course = checkNotNull(latest).paint("user")
    assertEquals(60.0, course.getValue("puck-bearing").jsonPrimitive.double)
    assertEquals(30.0, course.getValue("puck-bearing-accuracy").jsonPrimitive.double)
    runOnIdle {
      state.lastHeading = null
      state.lastLocation = state.lastLocation!!.copy(courseAccuracy = null)
    }
    waitForIdle()
    val unknown = checkNotNull(latest).paint("user")
    assertEquals(60.0, unknown.getValue("puck-bearing").jsonPrimitive.double)
    assertEquals(0.0, unknown.getValue("puck-bearing-accuracy").jsonPrimitive.double)
  }

  @Test
  fun stateOverloadForwardsInteractionHandlersAndUpdatesThem() = runComposeUiTest {
    val locationState =
      LocationState().apply {
        lastLocation =
          LocationMeasurement(position = Position(0.0, 0.0), measuredAt = Clock.System.now())
      }
    var enabled by mutableStateOf(true)
    val calls = mutableListOf<Pair<String, ClickEvent>>()
    var latest: StyleSnapshot? = null
    setContent {
      val revision by
        rememberStyleComposition(
          maybeStyle = Style,
          baseStyle = { it },
          content = {
            BasicLocationPuckLayer(id = "user", locationState = locationState) {
              interactions {
                hitPadding = 12.dp
                onClick(
                  if (enabled) {
                    { event ->
                      calls += "click" to event
                      ClickResult.Pass
                    }
                  } else {
                    null
                  },
                )
                onLongClick { event ->
                  calls += "long" to event
                  ClickResult.Consume
                }
                onDoubleClick { event ->
                  calls += "double" to event
                  ClickResult.Consume
                }
              }
            }
          },
        )
      LaunchedEffect(revision) { latest = revision }
    }
    waitForIdle()
    val node = checkNotNull(latest).layers.single()
    assertEquals(12.dp, node.interactions.hitPadding)
    val click = testClickEvent()
    val longClick = testClickEvent()
    val doubleClick = testClickEvent()
    assertEquals(
      ClickResult.Pass,
      node.interactions.onClick!!.onClick(testFeatureClickEvent(click)),
    )
    assertEquals(
      ClickResult.Consume,
      node.interactions.onLongClick!!.onClick(testFeatureClickEvent(longClick)),
    )
    assertEquals(
      ClickResult.Consume,
      node.interactions.onDoubleClick!!.onClick(testFeatureClickEvent(doubleClick)),
    )
    assertEquals(listOf("click" to click, "long" to longClick, "double" to doubleClick), calls)
    runOnIdle { enabled = false }
    waitForIdle()
    assertEquals(null, checkNotNull(latest).layers.single().interactions.onClick)
  }

  private companion object {
    /** A loaded style with no base layers or sources. */
    val Style = BaseStyleContext()

    /** The paint properties that the revision declares for the layer [id]. */
    fun StyleSnapshot.paint(id: String): JsonObject =
      layers.single { it.definition.id == id }.definition.value.getValue("paint").jsonObject
  }
}
