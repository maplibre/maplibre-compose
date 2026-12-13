package org.maplibre.compose.layer.internal

import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnitType
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.internal.BitmapLiteral
import org.maplibre.compose.expression.internal.ExpressionContext
import org.maplibre.compose.expression.internal.JsonLiteral
import org.maplibre.compose.expression.internal.PainterLiteral
import org.maplibre.compose.expression.internal.UnitConversion
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.layer.LayerExpressionContext
import org.maplibre.compose.style.internal.StyleImageRequest

internal class LayerPropertyCompiler(
  private val density: Density,
  private val layoutDirection: LayoutDirection,
  private val fontScale: Expression<FloatValue>,
  private val graphicsContext: () -> GraphicsContext,
) {
  /**
   * Compiles [expression]. A null [expression] compiles to a null literal, which leaves the
   * property unset.
   */
  fun <T : ExpressionValue?> compile(
    expression: Expression<T>?,
    units: LayerExpressionContext,
  ): LayerProperty<T> {
    val expression = expression ?: JsonLiteral.Null.cast()
    val images =
      layerPropertyImages(
        listOfNotNull(expression, units.emScale, units.spScale, fontScale),
        density,
        layoutDirection,
        graphicsContext,
      )
    return if (images.requests.isEmpty()) {
      val value = expression.compile(context(images, emptyMap(), units))
      LayerProperty { value }
    } else {
      LayerProperty(images.requests) { resolved ->
        expression.compile(context(images, resolved, units))
      }
    }
  }

  private fun context(
    images: LayerPropertyImages,
    resolved: Map<StyleImageRequest, String>,
    units: LayerExpressionContext,
  ) =
    object : ExpressionContext {
      private var seenTextUnitType: TextUnitType? = null

      private fun unscaledUnit(type: TextUnitType): Expression<FloatValue> {
        check(seenTextUnitType == null || seenTextUnitType == type) {
          "mixing EM and SP units is not supported in most expressions"
        }
        seenTextUnitType = type
        return const(1f)
      }

      override val emScale: Expression<FloatValue>
        get() = units.emScale ?: unscaledUnit(TextUnitType.Em)

      override val spScale: Expression<FloatValue>
        get() = units.spScale ?: unscaledUnit(TextUnitType.Sp)

      // Use the same linear font scale as SymbolLayer's rendered text size.
      override val dpScale: Expression<FloatValue>
        get() =
          UnitConversion(
            units.spScale ?: error("DP text offsets require a text-unit compiler"),
            fontScale,
            divide = true,
          )

      override fun resolveBitmap(bitmap: BitmapLiteral): String =
        resolved.getValue(images.bitmaps.getValue(bitmap))

      override fun resolvePainter(painter: PainterLiteral): String =
        resolved.getValue(images.painters.getValue(painter))
    }
}
