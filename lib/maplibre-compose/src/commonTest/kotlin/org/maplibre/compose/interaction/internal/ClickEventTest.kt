package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.KeyModifier
import org.maplibre.compose.interaction.PointerButton

class ClickEventTest {
  @Test
  fun pointer_event_snapshots_metadata_without_fabricating_projection_or_buttons() {
    val types = mutableSetOf(PointerType.Touch, PointerType.Stylus)
    val modifiers = mutableSetOf(KeyModifier.Ctrl)
    val buttons = mutableSetOf<PointerButton>()
    val event =
      ClickEvent(GesturePointerSample(50L, DpOffset(12.dp, 34.dp), null, types, buttons, modifiers))
    types.clear()
    modifiers.clear()
    buttons += PointerButton.Primary
    assertEquals(50L, event.uptimeMillis)
    assertEquals(DpOffset(12.dp, 34.dp), event.screenOffset)
    assertEquals(null, event.position)
    assertEquals(setOf(PointerType.Touch, PointerType.Stylus), event.pointerTypes)
    assertEquals(setOf(KeyModifier.Ctrl), event.modifierKeys)
    assertTrue(event.buttons.isEmpty())
  }
}
