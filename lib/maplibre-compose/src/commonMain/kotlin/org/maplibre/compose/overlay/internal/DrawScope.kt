package org.maplibre.compose.overlay.internal

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText

internal fun DrawScope.drawTextWithHalo(
  textLayoutResult: TextLayoutResult,
  topLeft: Offset = Offset.Zero,
  color: Color = Color.Unspecified,
  haloColor: Color = Color.Unspecified,
  haloWidth: Float = 0f,
) {
  if (haloWidth > 0f && haloColor != Color.Transparent) {
    // * 2 because the stroke is painted half outside and half inside of the text shape
    val stroke = Stroke(width = haloWidth * 2, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawText(
      textLayoutResult = textLayoutResult,
      color = haloColor,
      topLeft = topLeft,
      drawStyle = stroke,
    )
  }
  drawText(textLayoutResult = textLayoutResult, color = color, topLeft = topLeft, drawStyle = Fill)
}
