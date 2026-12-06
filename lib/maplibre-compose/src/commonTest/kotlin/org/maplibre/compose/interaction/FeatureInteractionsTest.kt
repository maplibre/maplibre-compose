package org.maplibre.compose.interaction

import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.maplibre.compose.layer.LocationPuckInteractionsBuilder
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

class FeatureInteractionsTest {
  @Test
  fun rows_require_layer_ids_and_finite_nonnegative_padding() {
    for (padding in listOf((-1).dp, Float.NaN.dp, Float.POSITIVE_INFINITY.dp)) {
      val error =
        assertFailsWith<IllegalArgumentException> {
          FeatureInteractionsBuilder().hitPadding = padding
        }
      assertTrue("was $padding" in error.message.orEmpty(), error.message)
      val puckError =
        assertFailsWith<IllegalArgumentException> {
          LocationPuckInteractionsBuilder().hitPadding = padding
        }
      assertTrue("was $padding" in puckError.message.orEmpty(), puckError.message)
    }
    assertFailsWith<IllegalArgumentException> {
      MapInteractions { callbacks { features { layers { onClick { ClickResult.Pass } } } } }
    }
    val blank =
      assertFailsWith<IllegalArgumentException> {
        MapInteractions {
          callbacks { features { layers("roads", " ") { onClick { ClickResult.Pass } } } }
        }
      }
    assertTrue("[roads,  ]" in blank.message.orEmpty(), blank.message)
  }

  @Test
  fun rows_are_inherited_unless_a_features_block_replaces_them() {
    val original = MapInteractions {
      callbacks { features { layers("front", "front") { onClick { ClickResult.Consume } } } }
    }
    assertEquals(setOf("front"), original.callbacks.features.single().layerIds)
    val inherited =
      MapInteractions(original) { callbacks { click { onEvent { ClickResult.Pass } } } }
    assertEquals(original.callbacks.features, inherited.callbacks.features)
    val cleared = MapInteractions(original) { callbacks { features {} } }
    assertEquals(emptyList(), cleared.callbacks.features)
  }

  @Test
  fun public_factories_build_events_for_handler_tests() {
    val buttons = mutableSetOf<PointerButton>(PointerButton.Secondary)
    val click =
      ClickEvent(
        screenOffset = DpOffset(3.dp, 4.dp),
        position = Position(1.0, 2.0),
        buttons = buttons,
        modifierKeys = setOf(KeyModifier.Shift),
      )
    buttons.clear()
    assertEquals(setOf(PointerType.Touch), click.pointerTypes)
    assertEquals(setOf(PointerButton.Secondary), click.buttons)
    val hits = mutableListOf(FeatureHit("roads", Feature(Point(Position(1.0, 2.0)), null)))
    val event = FeatureClickEvent(hits, click)
    hits.clear()
    assertEquals("roads", event.hits.single().layerId)
    assertEquals(DpOffset(3.dp, 4.dp), event.screenOffset)
    assertEquals(Position(1.0, 2.0), event.position)
    assertEquals(setOf(KeyModifier.Shift), event.modifierKeys)
    assertFailsWith<IllegalArgumentException> { FeatureClickEvent(emptyList()) }
  }
}
