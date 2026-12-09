package org.maplibre.compose.map

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions

class MapOptionsTest {
  @Test
  fun options_inherit_omitted_settings_and_compare_by_value() {
    val capped = RenderOptions { maximumFps = 30 }
    val performance = RenderOptions(capped) { tileLod = TileLodOptions.Performance }
    assertEquals(30, performance.maximumFps)
    assertEquals(RenderOptions { maximumFps = 30 }, capped)
    assertNotEquals(RenderOptions.Standard, capped)
    assertEquals(
      TileLodOptions.Performance,
      RenderOptions { tileLod = TileLodOptions.Performance }.tileLod,
    )
    assertEquals(TileLodOptions.Standard, TileLodOptions {})
    assertEquals(
      "maximumFps must be positive, was 0",
      assertFailsWith<IllegalArgumentException> { RenderOptions { maximumFps = 0 } }.message,
    )

    val red = MapUiOptions { loadColor = Color.Red }
    assertEquals(Color.Red, MapUiOptions(red) {}.loadColor)
    assertNotEquals(MapUiOptions.Standard, red)
  }

  @Test
  fun options_to_string_shows_settings() {
    val render = RenderOptions { maximumFps = 30 }.toString()
    assertTrue(render.startsWith("RenderOptions(maximumFps=30, "), render)

    val interactions = MapInteractions {
      onClick { ClickResult.Pass }
      onGestureStart {}
    }
      .toString()
    assertTrue(interactions.startsWith("MapInteractions("), interactions)
    assertTrue("callbacks=[click, gestureStart]" in interactions, interactions)
  }

  @Test
  fun none_gesture_options_disallow_every_camera_movement() {
    val options = GestureOptions.None
    assertFalse(
      options.pan.enabled ||
        options.zoom.enabled ||
        options.rotate.enabled ||
        options.pitch.enabled,
    )
    val panOnly = GestureOptions(GestureOptions.None) { pan { enabled = true } }
    assertTrue(panOnly.pan.enabled)
    assertFalse(panOnly.zoom.enabled)
    assertEquals(GestureOptions.Standard, GestureOptions {})
    assertNotEquals(GestureOptions.Standard, GestureOptions.None)
  }
}
