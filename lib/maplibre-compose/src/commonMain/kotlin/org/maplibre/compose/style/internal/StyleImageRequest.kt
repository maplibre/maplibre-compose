package org.maplibre.compose.style.internal

import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.maplibre.compose.expression.internal.BitmapLiteral
import org.maplibre.compose.expression.internal.PainterLiteral
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.style.prepareInEngineContext

internal sealed interface StyleImageRequest {
  data class Bitmap(val literal: BitmapLiteral) : StyleImageRequest

  data class Painter(
    val literal: PainterLiteral,
    val graphicsContext: GraphicsContext,
    val density: Density,
    val layoutDirection: LayoutDirection,
  ) : StyleImageRequest
}

internal suspend fun StyleImageRequest.prepare(): ResolvedStyleImage =
  when (this) {
    is StyleImageRequest.Bitmap -> prepare()
    is StyleImageRequest.Painter -> prepare()
  }

private suspend fun StyleImageRequest.Bitmap.prepare() =
  ResolvedStyleImage(prepareInEngineContext(literal.value), literal.sdf, literal.stretch)

private suspend fun StyleImageRequest.Painter.prepare(): ResolvedStyleImage {
  val bitmap =
    renderPainter(
      literal.value,
      graphicsContext,
      density,
      layoutDirection,
      literal.size,
      literal.sdf,
      literal.alpha,
      literal.colorFilter,
    )
  return ResolvedStyleImage(prepareInEngineContext(bitmap), literal.sdf, literal.stretch)
}
