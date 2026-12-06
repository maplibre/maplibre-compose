package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.style.internal.StyleReconciler.Placement
import org.maplibre.compose.style.internal.placement

class AnchorPlacementResolutionTest {
  private val base =
    listOf(
      layer("bg", "background"),
      layer("water-labels", "symbol"),
      layer("water", "background"),
      layer("road-labels", "symbol"),
      layer("top", "background"),
    )

  @Test
  fun top_and_bottom_ignore_the_base_layers() {
    assertEquals(Placement.Top, placement(Anchor.Top, base))
    assertEquals(Placement.Bottom, placement(Anchor.Bottom, base))
    assertEquals(Placement.Top, placement(Anchor.Top, emptyList()))
    assertEquals(Placement.Bottom, placement(Anchor.Bottom, emptyList()))
  }

  @Test
  fun below_lands_under_the_lowest_match() {
    assertEquals(
      Placement.Below("water-labels"),
      placement(Anchor.Below { it.type == "symbol" }, base),
    )
    assertEquals(Placement.Below("water"), placement(Anchor.Below("water"), base))
  }

  @Test
  fun above_lands_under_the_layer_over_the_highest_match() {
    assertEquals(Placement.Below("top"), placement(Anchor.Above { it.type == "symbol" }, base))
    assertEquals(Placement.Below("water-labels"), placement(Anchor.Above("bg"), base))
  }

  @Test
  fun above_the_topmost_layer_is_the_top() {
    assertEquals(Placement.Top, placement(Anchor.Above("top"), base))
  }

  @Test
  fun a_predicate_with_no_match_lands_at_the_end_of_its_scan() {
    assertEquals(Placement.Top, placement(Anchor.Below { it.type == "hillshade" }, base))
    assertEquals(Placement.Bottom, placement(Anchor.Above { it.type == "hillshade" }, base))
    assertEquals(Placement.Top, placement(Anchor.Below("missing"), base))
    assertEquals(Placement.Bottom, placement(Anchor.Above("missing"), base))
  }

  /** An empty base keeps the two ends apart: a scan with nothing to match reaches its end. */
  @Test
  fun an_empty_base_keeps_top_and_bottom_distinct() {
    assertEquals(Placement.Top, placement(Anchor.Below { it.type == "symbol" }, emptyList()))
    assertEquals(Placement.Bottom, placement(Anchor.Above { it.type == "symbol" }, emptyList()))
  }

  /** A predicate receives immutable layer metadata: its type, source, and source layer. */
  @Test
  fun a_predicate_can_read_a_layers_source_and_source_layer() {
    val layers =
      listOf(
        layer("bg", "background"),
        layer("pois", "symbol", source = "base", sourceLayer = "poi"),
        layer("roads", "symbol", source = "base", sourceLayer = "road"),
      )
    val belowRoads = Anchor.Below {
      it.type == "symbol" && it.source == "base" && it.sourceLayer == "road"
    }

    assertEquals(Placement.Below("roads"), placement(belowRoads, layers))
  }

  private fun layer(id: String, type: String, source: String? = null, sourceLayer: String? = null) =
    LayerSummary(id, type, source, sourceLayer)
}
