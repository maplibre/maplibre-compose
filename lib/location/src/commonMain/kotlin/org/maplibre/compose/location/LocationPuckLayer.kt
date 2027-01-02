package org.maplibre.compose.location

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.FeatureClickHandler
import org.maplibre.compose.interaction.MapInteractionDsl
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.LayerBuilder
import org.maplibre.compose.layer.MapLayerDsl
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.Rotation
import org.maplibre.spatialk.units.extensions.inDegrees
import org.maplibre.spatialk.units.extensions.inMeters

/**
 * The click handlers and hit padding of a [LocationPuckLayer].
 *
 * Click handlers target the puck and the bearing arrow where they show, but not the shadow, the
 * accuracy circle, or the bearing's accuracy sector. Each block describes the complete set of
 * handlers: handlers it does not set are absent.
 */
@MapInteractionDsl
public class LocationPuckInteractionsBuilder internal constructor() {
  /**
   * How far from the click the puck responds, in dp. Zero queries the clicked point; a positive
   * value queries a square with this half-width centered on the click. Must be finite and
   * nonnegative.
   */
  public var hitPadding: Dp = 0.dp
    set(value) {
      require(value.value.isFinite() && value.value >= 0f) {
        "hitPadding must be finite and nonnegative, was $value"
      }
      field = value
    }

  private var click: ClickHandler? = null
  private var clickSecondTapGestures = false
  private var doubleClick: ClickHandler? = null
  private var longClick: ClickHandler? = null

  /**
   * Responds to a click or tap on the puck or arrow. Null removes the handler.
   *
   * @param secondTapGestures whether the map gestures that a second tap starts, such as double-tap
   *   zoom and quick zoom, work on the puck. False: a second tap on it is another click, so the
   *   handler runs when the pointer lifts, without waiting. True: the handler waits about 300 ms
   *   and runs only if no second tap follows. A tap that a double-click handler could receive as a
   *   double click always waits.
   */
  public fun onClick(secondTapGestures: Boolean = false, handler: ClickHandler?) {
    click = handler
    clickSecondTapGestures = secondTapGestures
  }

  /**
   * Responds to a double click or double tap on the puck or arrow. Null removes the handler. While
   * the puck has this handler, a tap on it waits for the double-tap interval before it is a click.
   */
  public fun onDoubleClick(handler: ClickHandler?) {
    doubleClick = handler
  }

  /**
   * Responds to a touch long press or secondary mouse click on the puck or arrow. Null removes the
   * handler.
   */
  public fun onLongClick(handler: ClickHandler?) {
    longClick = handler
  }

  internal fun build(): PuckInteractions =
    PuckInteractions(
      hitPadding = hitPadding,
      onClick = click?.asFeatureClickHandler(),
      onDoubleClick = doubleClick?.asFeatureClickHandler(),
      onLongClick = longClick?.asFeatureClickHandler(),
      secondTapGestures = clickSecondTapGestures,
    )
}

@Immutable
internal data class PuckInteractions(
  val hitPadding: Dp = 0.dp,
  val onClick: FeatureClickHandler? = null,
  val onDoubleClick: FeatureClickHandler? = null,
  val onLongClick: FeatureClickHandler? = null,
  val secondTapGestures: Boolean = false,
)

/** Builder for styling, visibility, and interaction properties of [LocationPuckLayer]. */
@MapLayerDsl
public class LocationPuckLayerBuilder internal constructor() : LayerBuilder() {
  /** The puck's sizes and colors. */
  public var style: LocationPuckStyle = LocationPuckStyle.Standard

  /** Duration and delay for position changes. */
  public var locationTransition: TransitionOptions = TransitionOptions()

  private var customBearingTransition: TransitionOptions? = null

  /** Bearing transition timing, defaulting to [locationTransition]. */
  public var bearingTransition: TransitionOptions
    get() = customBearingTransition ?: locationTransition
    set(value) {
      customBearingTransition = value
    }

  private var customAccuracyRadiusTransition: TransitionOptions? = null

  /** Accuracy transition timing, defaulting to [locationTransition]. */
  public var accuracyRadiusTransition: TransitionOptions
    get() = customAccuracyRadiusTransition ?: locationTransition
    set(value) {
      customAccuracyRadiusTransition = value
    }

  private var customBearingAccuracyTransition: TransitionOptions? = null

  /** Timing for changes to the sector's angle, defaulting to [bearingTransition]. */
  public var bearingAccuracyTransition: TransitionOptions
    get() = customBearingAccuracyTransition ?: bearingTransition
    set(value) {
      customBearingAccuracyTransition = value
    }

  internal var puckInteractions: PuckInteractions = PuckInteractions()

  /**
   * Sets the puck's click handlers and hit padding. Calling this again replaces the previous
   * declaration; see [LocationPuckInteractionsBuilder].
   */
  public fun interactions(block: LocationPuckInteractionsBuilder.() -> Unit) {
    puckInteractions = LocationPuckInteractionsBuilder().apply(block).build()
  }
}

/**
 * Draws the latest location and the most accurate course or device heading from [locationState].
 *
 * Retained measurements remain visible when tracking stops. The layer does not apply stale styling
 * or an accuracy threshold. Use the value overload for other display policies. Other parameters
 * behave as in the [Position] overload.
 *
 * @param id Unique layer ID.
 * @param locationState By default, remembers lifecycle-aware location and heading providers.
 *   Permission is never requested automatically. Pass a hoisted [rememberLocationState] to request
 *   permission, inspect provider status, share measurements with camera tracking, or supply a
 *   custom provider.
 * @param block Configures visibility, zoom range, [LocationPuckStyle], transitions, and click
 *   interactions.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  locationState: LocationState =
    rememberLocationState(headingProvider = rememberDefaultHeadingProvider()),
  block: LocationPuckLayerBuilder.() -> Unit = {},
) {
  val measurement = locationState.mostAccurateBearingMeasurement()
  LocationPuckLayer(
    id = id,
    location = locationState.lastLocation?.position,
    bearing = measurement?.bearing,
    bearingAccuracy = measurement?.accuracy,
    accuracyRadius = locationState.lastLocation?.horizontalAccuracy,
    block = block,
  )
}

/**
 * Draws a location as a puck, with an arrow and an accuracy sector for its bearing and a circle for
 * its horizontal accuracy, as configured in [block].
 *
 * The first location appears immediately; later measurements animate with the supplied transition
 * options. Bearing and longitude changes take the shortest path across north and the antimeridian.
 *
 * Click handlers set via [LocationPuckLayerBuilder.interactions] target the puck and the bearing
 * arrow where they show, but not the shadow, the accuracy circle, or the bearing's accuracy sector.
 * Handlers receive the [ClickEvent]. Return [ClickResult.Pass] to continue to the next feature row
 * or [ClickResult.Consume] to stop dispatch.
 *
 * @param id Unique layer ID.
 * @param location Position of the puck, or null to hide it. Altitude is not rendered. A null
 *   [location] removes the puck and resets its animation history.
 * @param bearing The heading that the arrow and the sector point along, clockwise from north. Null
 *   hides the arrow and the sector. Its first available value appears immediately.
 * @param accuracyRadius Horizontal error radius, or null to hide the circle.
 * @param bearingAccuracy Angular error on either side of [bearing]. For example, 15 degrees draws a
 *   30-degree sector. Values at least 180 degrees draw a full circle; zero hides it. Must be finite
 *   and nonnegative. Null accuracy or bearing hides the sector immediately; its first complete
 *   measurement appears immediately.
 * @param block Configures visibility, zoom range, [LocationPuckStyle], transitions, and click
 *   interactions.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  location: Position?,
  bearing: Bearing? = null,
  accuracyRadius: Length? = null,
  bearingAccuracy: Rotation? = null,
  block: LocationPuckLayerBuilder.() -> Unit = {},
) {
  require(
    accuracyRadius == null || (accuracyRadius.inMeters.isFinite() && accuracyRadius.inMeters >= 0),
  ) {
    "accuracyRadius must be finite and nonnegative, was $accuracyRadius"
  }
  require(
    bearingAccuracy == null ||
      (bearingAccuracy.inDegrees.isFinite() && bearingAccuracy.inDegrees >= 0),
  ) {
    "bearingAccuracy must be finite and nonnegative, was $bearingAccuracy"
  }
  val config = LocationPuckLayerBuilder().apply(block)
  if (location == null) return
  key(id) {
    ComposeLocationPuck(
      id = id,
      location = location,
      bearing = bearing,
      accuracyRadius = accuracyRadius,
      bearingAccuracy = bearingAccuracy,
      minZoom = config.minZoom,
      maxZoom = config.maxZoom,
      visible = config.visible,
      style = config.style,
      locationTransition = config.locationTransition,
      bearingTransition = config.bearingTransition,
      accuracyRadiusTransition = config.accuracyRadiusTransition,
      bearingAccuracyTransition = config.bearingAccuracyTransition,
      interactions = config.puckInteractions,
    )
  }
}

/** The layer type that [LocationPuckPlugin] registers for the puck. */
internal const val LocationPuckLayerType = "org.maplibre.mlnrs.plugin.location-puck"

@Composable
@MaplibreComposable
private fun ComposeLocationPuck(
  id: String,
  location: Position,
  bearing: Bearing?,
  accuracyRadius: Length?,
  bearingAccuracy: Rotation?,
  minZoom: Float,
  maxZoom: Float,
  visible: Boolean,
  style: LocationPuckStyle,
  locationTransition: TransitionOptions,
  bearingTransition: TransitionOptions,
  accuracyRadiusTransition: TransitionOptions,
  bearingAccuracyTransition: TransitionOptions,
  interactions: PuckInteractions,
) {
  val history = remember { PuckHistory() }
  // A part's first measurement appears at once; later ones animate.
  val bearingTiming =
    remember(bearing, bearingTransition) {
      if (history.bearingAvailable && bearing != null) bearingTransition else Immediately
    }
  val accuracyTiming =
    remember(accuracyRadius, accuracyRadiusTransition) {
      if (history.accuracyAvailable && accuracyRadius != null) accuracyRadiusTransition
      else Immediately
    }
  val sectorAvailable = bearing != null && bearingAccuracy != null
  val sectorTiming =
    remember(sectorAvailable, bearingAccuracy, bearingAccuracyTransition) {
      if (history.sectorAvailable && sectorAvailable) bearingAccuracyTransition else Immediately
    }
  SideEffect {
    history.sectorAvailable = sectorAvailable
    history.bearingAvailable = bearing != null
    history.accuracyAvailable = accuracyRadius != null
  }
  Layer(id = id, type = LocationPuckLayerType) {
    interactions {
      hitPadding = interactions.hitPadding
      onClick(interactions.secondTapGestures, interactions.onClick)
      onDoubleClick(interactions.onDoubleClick)
      onLongClick(interactions.onLongClick)
    }
    root("minzoom", JsonPrimitive(minZoom))
    root("maxzoom", JsonPrimitive(maxZoom))
    layout("visibility", JsonPrimitive(if (visible) "visible" else "none"))
    paintTransition("puck-position", locationTransition)
    paintTransition("puck-bearing", bearingTiming)
    paintTransition("puck-accuracy-radius", accuracyTiming)
    paintTransition("puck-bearing-accuracy", sectorTiming)
    // The arrow shows as soon as there's a bearing and hides as soon as there's none.
    paintTransition("puck-bearing-visible", TransitionOptions(duration = Duration.ZERO))
    paint(
      "puck-position",
      JsonArray(listOf(JsonPrimitive(location.longitude), JsonPrimitive(location.latitude))),
    )
    paint("puck-bearing", number(bearing?.let { (it - Bearing.North).inDegrees } ?: 0.0))
    paint("puck-bearing-visible", JsonPrimitive(bearing != null))
    paint(
      "puck-bearing-accuracy",
      number(if (sectorAvailable) bearingAccuracy.inDegrees.coerceAtMost(180.0) else 0.0),
    )
    paint("puck-accuracy-radius", number(accuracyRadius?.inMeters ?: 0.0))
    paint("puck-radius", size(style.radius))
    paint("puck-color", const(style.color))
    paint("puck-border-width", size(style.borderWidth))
    paint("puck-border-color", const(style.borderColor))
    paint("puck-shadow-radius", size(style.shadowRadius))
    paint("puck-shadow-color", const(style.shadowColor))
    paint("puck-bearing-radius", size(style.bearingRadius))
    paint("puck-bearing-color", const(style.bearingArrowColor))
    paint("puck-bearing-accuracy-radius", size(style.bearingAccuracyRadius))
    paint("puck-bearing-accuracy-color", const(style.bearingAccuracyColor))
    paint("puck-accuracy-color", const(style.accuracyColor))
    paint("puck-accuracy-border-width", size(style.accuracyBorderWidth))
    paint("puck-accuracy-border-color", const(style.accuracyBorderColor))
    paint("puck-perspective-compensation", number(style.perspectiveCompensation.toDouble()))
    paint("puck-tilt-displacement", size(style.tiltDisplacement))
  }
}

private val Immediately = TransitionOptions(Duration.ZERO)

private fun number(value: Double) = JsonPrimitive(value)

/** Logical pixels, as the puck's sizes are. */
private fun size(value: Dp) = JsonPrimitive(value.value.toDouble())

private class PuckHistory {
  var bearingAvailable: Boolean = false
  var accuracyAvailable: Boolean = false
  var sectorAvailable: Boolean = false
}

private fun ClickHandler.asFeatureClickHandler(): FeatureClickHandler =
  FeatureClickHandler { event ->
    onClick(
      ClickEvent(
        uptimeMillis = event.uptimeMillis,
        screenOffset = event.screenOffset,
        position = event.position,
        pointerTypes = event.pointerTypes,
        buttons = event.buttons,
        modifierKeys = event.modifierKeys,
      ),
    )
  }
