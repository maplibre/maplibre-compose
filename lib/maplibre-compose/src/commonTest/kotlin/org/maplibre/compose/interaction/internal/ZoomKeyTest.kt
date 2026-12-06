package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ZoomKeyTest {
  @Test
  fun the_typed_character_decides_on_any_key() {
    // German types `+` on the US `]` key and `-` on the US `/` key.
    assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.RightBracket, '+'.code, shift = false))
    assertEquals(CameraAction.ZoomOut, zoomKeyAction(Key.Slash, '-'.code, shift = false))
    assertNull(zoomKeyAction(Key.Minus, 'ß'.code, shift = false))
    // Swedish types `+` on the US `-` key.
    assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.Minus, '+'.code, shift = false))
    assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.NumPadAdd, '+'.code, shift = false))
    assertEquals(CameraAction.ZoomOut, zoomKeyAction(Key.NumPadSubtract, '-'.code, shift = false))
    assertNull(zoomKeyAction(Key.Minus, '_'.code, shift = true))
  }

  @Test
  fun equals_zooms_in_only_without_shift() {
    assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.Equals, '='.code, shift = false))
    assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.Equals, '+'.code, shift = true))
    // Japanese types `=` with Shift on the `-` key.
    assertNull(zoomKeyAction(Key.Minus, '='.code, shift = true))
  }

  @Test
  fun an_event_without_a_character_goes_by_its_key() {
    for (none in listOf(0, 0xFFFF)) {
      assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.Plus, none, shift = false))
      assertEquals(CameraAction.ZoomIn, zoomKeyAction(Key.Equals, none, shift = true))
      assertEquals(CameraAction.ZoomOut, zoomKeyAction(Key.Minus, none, shift = false))
      assertNull(zoomKeyAction(Key.Minus, none, shift = true))
      assertNull(zoomKeyAction(Key.RightBracket, none, shift = false))
    }
  }

  @Test
  fun insert_does_not_zoom_out_on_its_browser_key_code() {
    assertNull(zoomKeyAction(Key.Insert, '-'.code, shift = false))
  }
}
