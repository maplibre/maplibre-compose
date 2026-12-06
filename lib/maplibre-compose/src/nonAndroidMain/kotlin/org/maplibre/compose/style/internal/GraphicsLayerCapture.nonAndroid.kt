package org.maplibre.compose.style.internal

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

internal actual suspend fun GraphicsLayer.captureImage(
  density: Density,
  layoutDirection: LayoutDirection,
): ImageBitmap = toImageBitmap()
