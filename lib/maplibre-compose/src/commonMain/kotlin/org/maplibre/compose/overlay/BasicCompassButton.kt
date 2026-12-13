package org.maplibre.compose.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.NorthDirection
import org.maplibre.compose.camera.UnspecifiedNorthDirection
import org.maplibre.compose.generated.Res
import org.maplibre.compose.generated.compass
import org.maplibre.compose.generated.compass_needle
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.overlay.internal.AngleMath

private val DefaultHomeUpdate: CameraUpdate = CameraUpdate(bearing = 0.0, pitch = 0.0)

/**
 * A compass that points north and returns the camera to [getHomeUpdate] when it is clicked.
 *
 * This component draws with Compose Foundation alone. The Material 3 module provides a themed
 * version of it.
 *
 * @param onClick Called after the camera animation starts.
 * @param style Colors, shape, and elevation of the button behind the needle.
 * @param contentDescription Accessibility label for the needle.
 * @param size Width and height of the button.
 * @param contentPadding Gap between the button edge and the needle.
 * @param needlePainter The needle artwork, drawn without a tint.
 * @param getHomeUpdate The properties that a click animates.
 */
@Composable
public fun BasicCompassButton(
  modifier: Modifier = Modifier,
  onClick: () -> Unit = {},
  style: CompassButtonStyle = CompassDefaults.style(),
  contentDescription: String = CompassDefaults.contentDescription(),
  size: Dp = 48.dp,
  contentPadding: PaddingValues = PaddingValues(size / 6),
  needlePainter: Painter = CompassDefaults.needlePainter(),
  getHomeUpdate: (CameraPosition) -> CameraUpdate = { DefaultHomeUpdate },
) {
  val currentMapState =
    checkNotNull(LocalMapState.current) {
      "BasicCompassButton must be inside a MaplibreMap overlay"
    }
  val coroutineScope = rememberCoroutineScope()
  val interactionSource = remember { MutableInteractionSource() }
  val hovered by interactionSource.collectIsHoveredAsState()
  val shadowModifier =
    if (style.shadowElevation > 0.dp || style.hoveredShadowElevation > 0.dp) {
      val shadowElevation by
        animateDpAsState(if (hovered) style.hoveredShadowElevation else style.shadowElevation)
      Modifier.shadow(shadowElevation, style.shape, clip = false)
    } else {
      Modifier
    }

  Box(
    modifier
      .requiredSize(size)
      .aspectRatio(1f)
      .then(shadowModifier)
      .background(style.containerColor, style.shape)
      .clip(style.shape)
      .clickable(
        interactionSource = interactionSource,
        indication = LocalIndication.current,
        role = Role.Button,
      ) {
        coroutineScope.launch {
          currentMapState.animateCamera(
            getHomeUpdate(currentMapState.cameraPosition),
            CameraAnimation.Ease.Standard,
          )
        }
        onClick()
      }
      .padding(contentPadding),
    contentAlignment = Alignment.Center,
  ) {
    Image(
      painter = needlePainter,
      contentDescription = contentDescription,
      modifier =
        Modifier.fillMaxSize().graphicsLayer {
          val viewport = currentMapState.viewport
          val camera = viewport?.cameraPosition ?: currentMapState.cameraPosition
          rotationZ =
            when (val north = viewport?.northDirection) {
              is NorthDirection.Angle -> north.angleDegrees.toFloat()
              null -> -camera.bearing.toFloat()
              is NorthDirection.AtPole,
              NorthDirection.Unavailable,
              UnspecifiedNorthDirection -> 0f
            }
          rotationX = camera.pitch.toFloat()
        },
    )
  }
}

/**
 * A [BasicCompassButton] that appears when the camera turns away from [getHomeUpdate] and fades out
 * once the camera returns to it.
 *
 * This component draws with Compose Foundation alone. The Material 3 module provides a themed
 * version of it.
 *
 * @param contentModifier Applied to the button inside the visibility animation. Padding here
 *   expands and shrinks with the button, unlike [modifier], which sits on the visibility wrapper.
 * @param visibilityDuration How long the button stays visible after the camera returns home.
 * @param slop How far the camera may turn from [getHomeUpdate] before the button appears, in
 *   degrees.
 */
@Composable
public fun BasicDisappearingCompassButton(
  modifier: Modifier = Modifier,
  contentModifier: Modifier = Modifier,
  onClick: () -> Unit = {},
  style: CompassButtonStyle = CompassDefaults.style(),
  contentDescription: String = CompassDefaults.contentDescription(),
  size: Dp = 48.dp,
  contentPadding: PaddingValues = PaddingValues(size / 6),
  needlePainter: Painter = CompassDefaults.needlePainter(),
  visibilityDuration: Duration = 1.seconds,
  enterTransition: EnterTransition = fadeIn(),
  exitTransition: ExitTransition = fadeOut(),
  getHomeUpdate: (CameraPosition) -> CameraUpdate = { DefaultHomeUpdate },
  slop: Double = 0.5,
) {
  val mapState =
    checkNotNull(LocalMapState.current) {
      "BasicDisappearingCompassButton must be inside a MaplibreMap overlay"
    }
  val visible = remember { MutableTransitionState(false) }

  val currentGetHomeUpdate by rememberUpdatedState(getHomeUpdate)
  val currentSlop by rememberUpdatedState(slop)

  val shouldBeVisible by
    remember(mapState) {
      derivedStateOf {
        val camera = mapState.cameraPosition
        val home = currentGetHomeUpdate(camera)
        val slopValue = currentSlop
        with(AngleMath) {
          val pitchDiff = camera.pitch.diff(home.pitch ?: camera.pitch).absoluteValue
          val bearingDiff = camera.bearing.diff(home.bearing ?: camera.bearing).absoluteValue
          pitchDiff > slopValue || bearingDiff > slopValue
        }
      }
    }

  LaunchedEffect(shouldBeVisible) {
    if (shouldBeVisible) {
      visible.targetState = true
    } else {
      delay(visibilityDuration)
      visible.targetState = false
    }
  }

  AnimatedVisibility(
    visibleState = visible,
    modifier = modifier,
    enter = enterTransition,
    exit = exitTransition,
  ) {
    BasicCompassButton(
      modifier = contentModifier,
      onClick = onClick,
      style = style,
      contentDescription = contentDescription,
      size = size,
      contentPadding = contentPadding,
      needlePainter = needlePainter,
      getHomeUpdate = getHomeUpdate,
    )
  }
}

/**
 * Default values, icon, and style for [BasicCompassButton] and [BasicDisappearingCompassButton].
 */
public object CompassDefaults {
  /** Reads over both light and dark basemaps, in the absence of a theme to draw colors from. */
  public val ContainerColor: Color = Color.White.copy(alpha = 0.9f)

  public val ShadowElevation: Dp = 0.dp

  public val HoveredShadowElevation: Dp = 0.dp

  /** Accessibility label for the needle. */
  @Composable public fun contentDescription(): String = stringResource(Res.string.compass)

  /** The two-tone needle that points north. */
  @Composable public fun needlePainter(): Painter = painterResource(Res.drawable.compass_needle)

  /** Default visual style for [BasicCompassButton]. */
  public fun style(): CompassButtonStyle = CompassButtonStyle()
}

/** Visual styling for [BasicCompassButton]. */
@Immutable
public data class CompassButtonStyle(
  /** Color of the button behind the needle. */
  public val containerColor: Color = CompassDefaults.ContainerColor,

  /** Shadow elevation of the button at rest. */
  public val shadowElevation: Dp = CompassDefaults.ShadowElevation,

  /** Shadow elevation of the button while a pointer hovers over it. */
  public val hoveredShadowElevation: Dp = CompassDefaults.HoveredShadowElevation,

  /** Shape of the button. */
  public val shape: Shape = CircleShape,
)
