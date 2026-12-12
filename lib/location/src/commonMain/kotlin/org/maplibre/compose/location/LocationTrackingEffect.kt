package org.maplibre.compose.location

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen

/**
 * A form of [LaunchedEffect] that is specialized for tracking user location.
 *
 * @param locationState State to observe.
 * @param enabled Whether callbacks are enabled. If `false`, [onLocationChange] is never called.
 *   Disabling this effect stops observation but does not control [LocationState]'s platform
 *   location request. Pass the same enabled state to [rememberLocationState] when those lifetimes
 *   should match.
 * @param trackBearing Whether course or device-heading changes can trigger a callback.
 * @param onLocationChange Callback receiving the previous and current measurements. It is called
 *   when [LocationState.lastLocation] changes. Course or device-heading changes also trigger it
 *   when [trackBearing] is `true`.
 */
@Composable
public fun LocationTrackingEffect(
  locationState: LocationState,
  enabled: Boolean = true,
  trackBearing: Boolean = true,
  onLocationChange: LocationChangeHandler,
) {
  val changeCollector = remember(onLocationChange) { LocationChangeCollector(onLocationChange) }

  LaunchedEffect(locationState, enabled, trackBearing, changeCollector) {
    if (!enabled) return@LaunchedEffect

    // Read both mutable properties inside snapshotFlow; observing LocationState itself would not
    // emit when either property changes.
    snapshotFlow {
        locationState.lastLocation?.let { LocationSnapshot(it, locationState.lastHeading) }
      }
      .filterNotNull()
      .distinctUntilChanged { old, new ->
        if (trackBearing) old == new
        else
          old.location.copy(course = null, courseAccuracy = null) ==
            new.location.copy(course = null, courseAccuracy = null)
      }
      .collect(changeCollector)
  }
}

/** Handles a location or heading change from [LocationTrackingEffect]. */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Functional callback interface implemented by callers.",
)
public fun interface LocationChangeHandler {
  /**
   * Called sequentially on the effect's coroutine dispatcher for each observed [LocationChange].
   * Exceptions are not caught and cancel the effect.
   */
  public suspend fun onLocationChange(change: LocationChange)
}

/** The measurements that triggered a [LocationTrackingEffect] callback. */
@Immutable
public data class LocationChange
internal constructor(
  /** The location measurement from the previous callback, or `null` for the first callback. */
  public val previousLocation: LocationMeasurement?,
  /** The location measurement that triggered this callback. */
  public val currentLocation: LocationMeasurement,
  /** The value of [LocationState.lastHeading] for this callback. */
  public val currentHeading: HeadingMeasurement?,
)

private data class LocationSnapshot(
  val location: LocationMeasurement,
  val heading: HeadingMeasurement?,
)

private class LocationChangeCollector(private val onEmit: LocationChangeHandler) :
  FlowCollector<LocationSnapshot> {
  private var previousSnapshot: LocationSnapshot? = null

  override suspend fun emit(value: LocationSnapshot) {
    val change =
      LocationChange(
        previousLocation = previousSnapshot?.location,
        currentLocation = value.location,
        currentHeading = value.heading,
      )
    onEmit.onLocationChange(change)
    previousSnapshot = value
  }
}
