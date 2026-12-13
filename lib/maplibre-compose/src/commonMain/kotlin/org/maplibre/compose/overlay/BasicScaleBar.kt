package org.maplibre.compose.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.maplibre.compose.overlay.internal.rememberNumberFormatter
import org.maplibre.spatialk.units.International.Meters
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.extensions.meters

/**
 * A scale bar composable that shows the current scale of the map in feet, meters or feet and meters
 * when zoomed in to the map, changing to miles and kilometers, respectively, when zooming out.
 *
 * The Material 3 module provides a themed version.
 *
 * @param metersPerDp how many meters are displayed in one device independent pixel (dp), i.e. the
 *   scale. See
 *   [Viewport.metersPerDpAtCenter][org.maplibre.compose.camera.Viewport.metersPerDpAtCenter]. It is
 *   called while drawing. Read map state inside it rather than capturing a value.
 * @param modifier the [Modifier] to be applied to this layout node
 * @param measures which measures to show on the scale bar. The default follows the system settings,
 *   or otherwise the user's locale.
 * @param color scale bar and text color.
 * @param haloColor halo for better visibility when displayed on top of the map
 * @param haloWidth scale bar and text halo width
 * @param barWidth scale bar width
 * @param textStyle Text style. The font size determines the scale bar height.
 * @param alignment horizontal alignment of the scale bar and text
 */
@Composable
public fun BasicScaleBar(
  metersPerDp: () -> Double,
  modifier: Modifier = Modifier,
  measures: ScaleBarMeasures = ScaleBarDefaults.measures(),
  color: Color = ScaleBarDefaults.ContentColor,
  haloColor: Color = ScaleBarDefaults.HaloColor,
  haloWidth: Dp = ScaleBarDefaults.HaloWidth,
  barWidth: Dp = ScaleBarDefaults.BarWidth,
  textStyle: TextStyle = ScaleBarDefaults.ContentTextStyle,
  alignment: Alignment.Horizontal = Alignment.Start,
) {
  val currentMetersPerDp by rememberUpdatedState(metersPerDp)

  // A zero scale means the map is not initialized yet: emit no layout node.
  val initialized by remember { derivedStateOf { currentMetersPerDp() > 0.0 } }
  if (!initialized) return

  val textMeasurer = rememberTextMeasurer()

  // longest possible text
  val formatter = rememberNumberFormatter(LocalLocale.current)
  val maxTextSizePx =
    remember(textMeasurer, textStyle, formatter) {
      textMeasurer.measure("${formatter.format(50000)}\u202Fkm", textStyle).size
    }
  val density = LocalDensity.current
  val maxTextSize = with(density) { maxTextSizePx.toSize().toDpSize() }

  val textHorizontalPadding = 4.dp
  val textVerticalPadding = 0.dp

  // Adjacent stops can differ by a factor of 2.5, such as 2 km and 5 km. Reserve enough
  // width to keep the text inside the bar at the shorter stop.
  val totalMaxWidth = maxTextSize.width * 2.5f + (textHorizontalPadding + barWidth) * 2f

  val fullStrokeWidth = haloWidth * 2 + barWidth

  val textCount = if (measures.secondary != null) 2 else 1
  val totalHeight = (maxTextSize.height + textVerticalPadding) * textCount + fullStrokeWidth

  BoxWithConstraints(modifier.size(totalMaxWidth, totalHeight)) {
    // scale bar start/end should not overlap horizontally with canvas bounds
    val maxBarLength = maxWidth - fullStrokeWidth

    val layoutState =
      remember(measures, maxBarLength, density) {
        derivedStateOf {
          val scale = currentMetersPerDp().takeIf { it > 0.0 } ?: return@derivedStateOf null
          val max = scale.meters * maxBarLength.value.toDouble()
          val primaryStop = findStop(max, measures.primary.stops)
          val secondaryStop = measures.secondary?.let { findStop(max, it.stops) }
          with(density) {
            ScaleBarLayout(
              primaryStop = primaryStop,
              secondaryStop = secondaryStop,
              primaryBarLengthPx = (primaryStop.toDouble(Meters) / scale).dp.toPx().roundToInt(),
              secondaryBarLengthPx =
                secondaryStop?.let { (it.toDouble(Meters) / scale).dp.toPx().roundToInt() } ?: 0,
            )
          }
        }
      }
    val stops by
      remember(layoutState) {
        derivedStateOf { layoutState.value?.let { Pair(it.primaryStop, it.secondaryStop) } }
      }
    val (primaryStop, secondaryStop) = stops ?: return@BoxWithConstraints
    val primaryText = measures.primary.getText(primaryStop)
    val secondaryText = secondaryStop?.let { checkNotNull(measures.secondary).getText(it) }

    ScaleBarBars(
      layout = { layoutState.value },
      color = color,
      haloColor = haloColor,
      haloWidth = haloWidth,
      barWidth = barWidth,
      fullStrokeWidth = fullStrokeWidth,
      textHeightPx = maxTextSizePx.height,
      textVerticalPadding = textVerticalPadding,
      alignment = alignment,
    )

    ScaleBarLabels(
      textMeasurer = textMeasurer,
      primary = primaryText,
      secondary = secondaryText,
      textStyle = textStyle,
      color = color,
      haloColor = haloColor,
      haloWidth = haloWidth,
      fullStrokeWidth = fullStrokeWidth,
      textHeightPx = maxTextSizePx.height,
      textHorizontalPadding = textHorizontalPadding,
      textVerticalPadding = textVerticalPadding,
      alignment = alignment,
    )
  }
}

@Immutable
private data class ScaleBarLayout(
  val primaryStop: Length,
  val secondaryStop: Length?,
  val primaryBarLengthPx: Int,
  val secondaryBarLengthPx: Int,
)

@Composable
private fun ScaleBarBars(
  layout: () -> ScaleBarLayout?,
  color: Color,
  haloColor: Color,
  haloWidth: Dp,
  barWidth: Dp,
  fullStrokeWidth: Dp,
  textHeightPx: Int,
  textVerticalPadding: Dp,
  alignment: Alignment.Horizontal,
) {
  Canvas(Modifier.fillMaxSize()) {
    val currentLayout = layout() ?: return@Canvas
    val fullStrokeWidthPx = fullStrokeWidth.toPx()
    val textVerticalPaddingPx = textVerticalPadding.toPx()
    val barWidthPx = barWidth.toPx()
    val haloWidthPx = haloWidth.toPx()

    // bar ends should go to the vertical center of the text
    val barEndsHeightPx = textHeightPx / 2f + textVerticalPaddingPx + fullStrokeWidthPx / 2f
    val alignmentSpacePx = ceil(size.width - fullStrokeWidthPx).toInt()
    val primaryX =
      alignment.align(
        size = currentLayout.primaryBarLengthPx,
        space = alignmentSpacePx,
        layoutDirection = layoutDirection,
      ) + fullStrokeWidthPx / 2f
    val primaryY = textHeightPx / 2f
    val primaryLength = currentLayout.primaryBarLengthPx.toFloat()

    val hasSecondary = currentLayout.secondaryStop != null
    val secondaryX =
      if (hasSecondary) {
        alignment.align(
          size = currentLayout.secondaryBarLengthPx,
          space = alignmentSpacePx,
          layoutDirection = layoutDirection,
        ) + fullStrokeWidthPx / 2f
      } else {
        0f
      }
    val secondaryY = textHeightPx + textVerticalPaddingPx + fullStrokeWidthPx / 2f + barEndsHeightPx
    val secondaryLength = currentLayout.secondaryBarLengthPx.toFloat()

    fun drawBrackets(strokeColor: Color, strokeWidth: Float) {
      drawScaleBarBracket(
        x = primaryX,
        y = primaryY,
        length = primaryLength,
        tickDy = barEndsHeightPx,
        color = strokeColor,
        strokeWidth = strokeWidth,
      )
      if (hasSecondary) {
        drawScaleBarBracket(
          x = secondaryX,
          y = secondaryY,
          length = secondaryLength,
          tickDy = -barEndsHeightPx,
          color = strokeColor,
          strokeWidth = strokeWidth,
        )
      }
    }

    if (haloWidthPx > 0f && haloColor != Color.Transparent) {
      drawBrackets(haloColor, barWidthPx + haloWidthPx * 2)
    }
    drawBrackets(color, barWidthPx)
  }
}

private fun DrawScope.drawScaleBarBracket(
  x: Float,
  y: Float,
  length: Float,
  tickDy: Float,
  color: Color,
  strokeWidth: Float,
) {
  val barY = y + tickDy
  val endX = x + length
  drawLine(
    color = color,
    start = Offset(x, y),
    end = Offset(x, barY),
    strokeWidth = strokeWidth,
    cap = StrokeCap.Round,
  )
  drawLine(
    color = color,
    start = Offset(x, barY),
    end = Offset(endX, barY),
    strokeWidth = strokeWidth,
    cap = StrokeCap.Round,
  )
  drawLine(
    color = color,
    start = Offset(endX, barY),
    end = Offset(endX, y),
    strokeWidth = strokeWidth,
    cap = StrokeCap.Round,
  )
}

@Composable
private fun ScaleBarLabels(
  textMeasurer: TextMeasurer,
  primary: String,
  secondary: String?,
  textStyle: TextStyle,
  color: Color,
  haloColor: Color,
  haloWidth: Dp,
  fullStrokeWidth: Dp,
  textHeightPx: Int,
  textHorizontalPadding: Dp,
  textVerticalPadding: Dp,
  alignment: Alignment.Horizontal,
) {
  val primaryLayout =
    remember(textMeasurer, primary, textStyle) { textMeasurer.measure(primary, textStyle) }
  val secondaryLayout =
    remember(textMeasurer, secondary, textStyle) {
      secondary?.let { textMeasurer.measure(it, textStyle) }
    }
  Canvas(Modifier.fillMaxSize().graphicsLayer()) {
    val fullStrokeWidthPx = fullStrokeWidth.toPx()
    val textVerticalPaddingPx = textVerticalPadding.toPx()
    val haloWidthPx = haloWidth.toPx()
    val haloStroke =
      if (haloWidthPx > 0f && haloColor != Color.Transparent) {
        // * 2 because the stroke is painted half outside and half inside of the text shape.
        Stroke(width = haloWidthPx * 2, cap = StrokeCap.Round, join = StrokeJoin.Round)
      } else {
        null
      }
    val x = textHorizontalPadding.toPx() + fullStrokeWidthPx
    val space = ceil(size.width - 2 * x).toInt()

    fun drawLabel(y: Float, textLayoutResult: TextLayoutResult) {
      val topLeft =
        Offset(alignment.align(textLayoutResult.size.width, space, layoutDirection) + x, y)
      if (haloStroke != null) {
        drawText(textLayoutResult, color = haloColor, topLeft = topLeft, drawStyle = haloStroke)
      }
      drawText(textLayoutResult, color = color, topLeft = topLeft, drawStyle = Fill)
    }

    drawLabel(0f, primaryLayout)
    if (secondaryLayout != null) {
      drawLabel(textHeightPx + textVerticalPaddingPx * 2 + fullStrokeWidthPx, secondaryLayout)
    }
  }
}

/** Default colors, sizing, and measurement selection for [BasicScaleBar]. */
public object ScaleBarDefaults {
  /** Default content color for light and dark basemaps. */
  public val ContentColor: Color = Color.Black.copy(alpha = 0.75f)

  /** Halo color that contrasts with [ContentColor]. */
  public val HaloColor: Color = Color.White.copy(alpha = 0.75f)

  public val ContentTextStyle: TextStyle = TextStyle(fontSize = 11.sp, color = ContentColor)

  public val HaloWidth: Dp = 1.dp

  public val BarWidth: Dp = 2.dp

  /** Uses the system measurement settings, with the user's locale as a fallback. */
  @Composable
  public fun measures(): ScaleBarMeasures {
    val region = LocalLocale.current.region
    val system = systemDefaultPrimaryMeasure()
    return remember(system, region) {
      val primary = system ?: fallbackDefaultPrimaryMeasure(region)
      ScaleBarMeasures(primary = primary, secondary = defaultSecondaryMeasure(primary, region))
    }
  }
}

/** Finds the largest stop at or below [max], or the first stop if all are larger. */
private fun findStop(max: Length, stops: List<Length>): Length {
  val i = stops.binarySearch { it.compareTo(max) }
  // A negative result encodes the insertion point; select the preceding stop.
  return if (i >= 0) stops[i] else stops[(-i - 2).coerceAtLeast(0)]
}
