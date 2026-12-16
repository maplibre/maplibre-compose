package org.maplibre.compose.overlay

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.generated.Res
import org.maplibre.compose.generated.add
import org.maplibre.compose.generated.remove
import org.maplibre.compose.generated.zoom_in
import org.maplibre.compose.generated.zoom_out
import org.maplibre.compose.map.LocalMapState

/**
 * Buttons that zoom the camera in and out, drawn as one vertical segmented container.
 *
 * This component draws with Compose Foundation alone. The Material 3 module provides a themed
 * version of it.
 *
 * Each click zooms by [zoomLevels] with [org.maplibre.compose.map.MapState.zoomBy], so quick clicks
 * add up into one faster zoom.
 *
 * @param onZoomIn Called when the zoom-in button is clicked, after it starts zooming.
 * @param onZoomOut Called when the zoom-out button is clicked, after it starts zooming.
 * @param style Colors, shape, and elevation of the container behind the buttons.
 * @param contentDescriptionZoomIn Accessibility label for the zoom-in button.
 * @param contentDescriptionZoomOut Accessibility label for the zoom-out button.
 * @param width Width of the container. Each button is a square of this size.
 * @param contentPadding Gap between a button edge and its icon.
 * @param zoomInPainter The plus artwork, tinted with [ZoomButtonsStyle.contentColor].
 * @param zoomOutPainter The minus artwork, tinted with [ZoomButtonsStyle.contentColor].
 * @param zoomLevels Zoom levels that each click of the zoom-in button adds and of the zoom-out
 *   button removes.
 */
@Composable
public fun BasicZoomButtons(
  modifier: Modifier = Modifier,
  onZoomIn: () -> Unit = {},
  onZoomOut: () -> Unit = {},
  style: ZoomButtonsStyle = ZoomButtonsDefaults.style(),
  contentDescriptionZoomIn: String = ZoomButtonsDefaults.contentDescriptionZoomIn(),
  contentDescriptionZoomOut: String = ZoomButtonsDefaults.contentDescriptionZoomOut(),
  width: Dp = 48.dp,
  contentPadding: PaddingValues = PaddingValues(12.dp),
  zoomInPainter: Painter = ZoomButtonsDefaults.zoomInPainter(),
  zoomOutPainter: Painter = ZoomButtonsDefaults.zoomOutPainter(),
  zoomLevels: Double = 1.0,
) {
  val currentMapState =
    checkNotNull(LocalMapState.current) { "BasicZoomButtons must be inside a MaplibreMap overlay" }
  val zoomInInteractionSource = remember { MutableInteractionSource() }
  val zoomOutInteractionSource = remember { MutableInteractionSource() }
  val zoomInHovered by zoomInInteractionSource.collectIsHoveredAsState()
  val zoomOutHovered by zoomOutInteractionSource.collectIsHoveredAsState()
  val shadowElevation by
    animateDpAsState(
      if (zoomInHovered || zoomOutHovered) style.hoveredShadowElevation else style.shadowElevation,
    )

  Column(
    modifier
      .requiredWidth(width)
      .shadow(shadowElevation, style.shape, clip = false)
      .background(style.containerColor, style.shape)
      .clip(style.shape),
  ) {
    ZoomButton(
      onClick = {
        currentMapState.zoomBy(zoomLevels)
        onZoomIn()
      },
      interactionSource = zoomInInteractionSource,
      contentDescription = contentDescriptionZoomIn,
      painter = zoomInPainter,
      contentColor = style.contentColor,
      size = width,
      contentPadding = contentPadding,
    )
    Box(Modifier.fillMaxWidth().height(style.dividerThickness).background(style.dividerColor))
    ZoomButton(
      onClick = {
        currentMapState.zoomBy(-zoomLevels)
        onZoomOut()
      },
      interactionSource = zoomOutInteractionSource,
      contentDescription = contentDescriptionZoomOut,
      painter = zoomOutPainter,
      contentColor = style.contentColor,
      size = width,
      contentPadding = contentPadding,
    )
  }
}

@Composable
private fun ZoomButton(
  onClick: () -> Unit,
  interactionSource: MutableInteractionSource,
  contentDescription: String,
  painter: Painter,
  contentColor: Color,
  size: Dp,
  contentPadding: PaddingValues,
) {
  Box(
    Modifier.requiredSize(size)
      .clickable(
        interactionSource = interactionSource,
        indication = LocalIndication.current,
        role = Role.Button,
        onClick = onClick,
      )
      .padding(contentPadding),
    contentAlignment = Alignment.Center,
  ) {
    Image(
      painter = painter,
      contentDescription = contentDescription,
      modifier = Modifier.fillMaxSize(),
      colorFilter = ColorFilter.tint(contentColor),
    )
  }
}

/** Default values, icons, and style for [BasicZoomButtons]. */
public object ZoomButtonsDefaults {
  /** Contrasts with both light and dark basemaps, in the absence of a theme to draw colors from. */
  public val ContainerColor: Color = Color.White.copy(alpha = 0.9f)

  /** Contrasts with [ContainerColor], in the absence of a theme to draw colors from. */
  public val ContentColor: Color = Color.Black.copy(alpha = 0.75f)

  public val DividerColor: Color = ContentColor.copy(alpha = 0.2f)

  public val DividerThickness: Dp = 1.dp

  public val ShadowElevation: Dp = 0.dp

  public val HoveredShadowElevation: Dp = 0.dp

  /** Fully rounded ends, which make the container a vertical pill. */
  public val Shape: Shape = RoundedCornerShape(percent = 50)

  /** Accessibility label for the zoom-in button. */
  @Composable public fun contentDescriptionZoomIn(): String = stringResource(Res.string.zoom_in)

  /** Accessibility label for the zoom-out button. */
  @Composable public fun contentDescriptionZoomOut(): String = stringResource(Res.string.zoom_out)

  /** The plus icon that the zoom-in button draws. */
  @Composable public fun zoomInPainter(): Painter = painterResource(Res.drawable.add)

  /** The minus icon that the zoom-out button draws. */
  @Composable public fun zoomOutPainter(): Painter = painterResource(Res.drawable.remove)

  /** Default visual style for [BasicZoomButtons]. */
  public fun style(): ZoomButtonsStyle = ZoomButtonsStyle()
}

/** Visual styling for [BasicZoomButtons]. */
@Immutable
public data class ZoomButtonsStyle(
  /** Color of the container behind the buttons. */
  public val containerColor: Color = ZoomButtonsDefaults.ContainerColor,

  /** Color of the button icons. */
  public val contentColor: Color = ZoomButtonsDefaults.ContentColor,

  /** Color of the divider between the buttons. */
  public val dividerColor: Color = ZoomButtonsDefaults.DividerColor,

  /** Thickness of the divider between the buttons. */
  public val dividerThickness: Dp = ZoomButtonsDefaults.DividerThickness,

  /** Shadow elevation of the container at rest. */
  public val shadowElevation: Dp = ZoomButtonsDefaults.ShadowElevation,

  /** Shadow elevation of the container while a pointer hovers over a button. */
  public val hoveredShadowElevation: Dp = ZoomButtonsDefaults.HoveredShadowElevation,

  /** Shape of the container. */
  public val shape: Shape = ZoomButtonsDefaults.Shape,
)
