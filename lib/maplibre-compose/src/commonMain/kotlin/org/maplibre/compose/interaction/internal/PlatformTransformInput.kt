package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.pointer.PointerEventType

internal fun isPlatformTransform(type: PointerEventType): Boolean =
  type == PointerEventType.ScaleStart ||
    type == PointerEventType.ScaleChange ||
    type == PointerEventType.ScaleEnd ||
    type == PointerEventType.PanStart ||
    type == PointerEventType.PanMove ||
    type == PointerEventType.PanEnd
