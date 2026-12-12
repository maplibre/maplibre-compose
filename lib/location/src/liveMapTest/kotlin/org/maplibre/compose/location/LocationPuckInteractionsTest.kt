package org.maplibre.compose.location

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.FeatureClickEvent
import org.maplibre.compose.interaction.FeatureHit
import org.maplibre.compose.interaction.KeyModifier
import org.maplibre.compose.interaction.PointerButton
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

@OptIn(ExperimentalTestApi::class)
class LocationPuckInteractionsTest {

  @Test
  fun state_overload_forwards_interaction_handlers_and_updates_them_on_recomposition() =
    runComposeUiTest {
      val locationState =
        LocationState().apply {
          lastLocation =
            LocationMeasurement(position = Position(0.0, 0.0), measuredAt = Clock.System.now())
        }
      var clickEnabled by mutableStateOf(true)
      var includeInteractions by mutableStateOf(true)
      val calls = mutableListOf<Pair<String, ClickEvent>>()
      var observedId: String? = null
      var observed: PuckInteractions? = null
      var emissions = 0

      setContent {
        CompositionLocalProvider(
          LocalPuckInteractionsObserver provides
            { id, interactions ->
              observedId = id
              observed = interactions
              emissions++
            },
        ) {
          BasicLocationPuckLayer(id = "user", locationState = locationState) {
            if (includeInteractions) {
              interactions {
                hitPadding = 12.dp
                onClick(
                  if (clickEnabled) {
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
          }
        }
      }

      waitForIdle()
      assertEquals("user", observedId)
      val initial = assertNotNull(observed)
      assertEquals(12.dp, initial.hitPadding)

      val click =
        ClickEvent(
          uptimeMillis = 100L,
          screenOffset = DpOffset(10.dp, 20.dp),
          position = Position(1.0, 2.0),
          pointerTypes = setOf(PointerType.Mouse),
          buttons = setOf(PointerButton.Primary),
          modifierKeys = setOf(KeyModifier.Shift),
        )
      val longClick =
        ClickEvent(
          uptimeMillis = 200L,
          screenOffset = DpOffset(30.dp, 40.dp),
          position = Position(3.0, 4.0),
          pointerTypes = setOf(PointerType.Touch),
        )
      val doubleClick =
        ClickEvent(
          uptimeMillis = 300L,
          screenOffset = DpOffset(50.dp, 60.dp),
          position = Position(5.0, 6.0),
          pointerTypes = setOf(PointerType.Mouse),
          buttons = setOf(PointerButton.Primary),
        )
      val hit =
        listOf(FeatureHit("user", Feature(Point(Position(0.0, 0.0)), JsonObject(emptyMap()))))

      assertEquals(
        ClickResult.Pass,
        assertNotNull(initial.onClick).onClick(FeatureClickEvent(click, hit)),
      )
      assertEquals(
        ClickResult.Consume,
        assertNotNull(initial.onLongClick).onClick(FeatureClickEvent(longClick, hit)),
      )
      assertEquals(
        ClickResult.Consume,
        assertNotNull(initial.onDoubleClick).onClick(FeatureClickEvent(doubleClick, hit)),
      )

      assertEquals(listOf("click", "long", "double"), calls.map { it.first })
      assertClickEventEquals(click, calls[0].second)
      assertClickEventEquals(longClick, calls[1].second)
      assertClickEventEquals(doubleClick, calls[2].second)

      runOnIdle { clickEnabled = false }
      waitForIdle()
      val withoutClick = assertNotNull(observed)
      assertNull(withoutClick.onClick)
      assertNotNull(withoutClick.onLongClick)
      assertNotNull(withoutClick.onDoubleClick)

      runOnIdle { includeInteractions = false }
      waitForIdle()
      val cleared = assertNotNull(observed)
      assertEquals(0.dp, cleared.hitPadding)
      assertNull(cleared.onClick)
      assertNull(cleared.onLongClick)
      assertNull(cleared.onDoubleClick)

      val beforeNullLocation = emissions
      runOnIdle { locationState.lastLocation = null }
      waitForIdle()
      assertEquals(beforeNullLocation, emissions)
    }

  private fun assertClickEventEquals(expected: ClickEvent, actual: ClickEvent) {
    assertEquals(expected.uptimeMillis, actual.uptimeMillis)
    assertEquals(expected.screenOffset, actual.screenOffset)
    assertEquals(expected.position, actual.position)
    assertEquals(expected.pointerTypes, actual.pointerTypes)
    assertEquals(expected.buttons, actual.buttons)
    assertEquals(expected.modifierKeys, actual.modifierKeys)
  }
}
