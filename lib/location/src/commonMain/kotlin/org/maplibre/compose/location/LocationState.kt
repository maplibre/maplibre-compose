package org.maplibre.compose.location

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.TimeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Rotation
import org.maplibre.spatialk.units.extensions.degrees

/**
 * Lifecycle-aware state for foreground location and heading tracking.
 *
 * [availability] describes the provider setup for its lifetime. [permission] describes the current
 * foreground authorization. [status] describes only an active tracking session. [lastLocation] and
 * [lastHeading] retain their most recently received measurements when collection stops.
 */
@Stable
public class LocationState
internal constructor(
  initialAvailability: LocationBackendAvailability = LocationBackendAvailability.Available,
  initialPermission: LocationPermission = LocationPermission.NotDetermined,
) {
  /** The user's last known location measurement, or `null` before the first measurement arrives. */
  public var lastLocation: LocationMeasurement? by mutableStateOf(null)
    internal set

  /**
   * The device's last known heading, or `null` before the first heading arrives and while
   * [headingStatus] is [HeadingTrackingStatus.Unavailable].
   */
  public var lastHeading: HeadingMeasurement? by mutableStateOf(null)
    internal set

  /** Process-local monotonic mark for [lastLocation], or `null` before the first measurement. */
  public var lastLocationMeasurementMark: TimeMark? by mutableStateOf(null)
    internal set

  /** Whether the provider has a usable platform implementation. */
  public val availability: LocationBackendAvailability = initialAvailability

  /** Current foreground location authorization. */
  public var permission: LocationPermission by mutableStateOf(initialPermission)
    internal set

  /** Current foreground tracking state. */
  public var status: LocationTrackingStatus by mutableStateOf(LocationTrackingStatus.Stopped)
    internal set

  /** Current device-heading tracking state. */
  public var headingStatus: HeadingTrackingStatus by mutableStateOf(HeadingTrackingStatus.Stopped)
    internal set

  override fun toString(): String =
    "LocationState(availability=$availability, permission=$permission, status=$status, headingStatus=$headingStatus)"

  internal var requestPermissionAction: () -> Unit = {}

  internal var retryKey: Int by mutableIntStateOf(0)
    private set

  /** Requests foreground permission; the result is published to [permission]. */
  public fun requestPermission() {
    requestPermissionAction()
  }

  /**
   * Restarts a location or heading collection that ended in [LocationTrackingStatus.Unavailable] or
   * [HeadingTrackingStatus.Unavailable].
   *
   * A provider may end its updates on a condition it cannot observe changing, such as the macOS
   * location services toggle, which the user can flip without the window ever losing its lifecycle
   * state. Call this when the user asks to try again.
   */
  public fun retry() {
    retryKey++
  }

  internal fun accept(event: LocationEvent.Update) {
    lastLocation = event.measurement
    lastLocationMeasurementMark = event.measurementMark
    status = LocationTrackingStatus.Tracking
  }
}

/**
 * Current state of device-heading collection managed by [rememberLocationState].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface HeadingTrackingStatus {
  /** No platform heading request is active. */
  public data object Stopped : HeadingTrackingStatus

  /** A platform heading request is active and has not delivered a measurement. */
  public data object Starting : HeadingTrackingStatus

  /** The active heading request has delivered a measurement. */
  public data object Tracking : HeadingTrackingStatus

  /**
   * A condition or failure prevents the active request from delivering a heading.
   *
   * @property reason Portable classification of the condition, or `null` when the provider has no
   *   classification for it, such as an unexpected failure. [cause] then describes the failure.
   * @property cause Underlying platform or provider exception, when one is available.
   */
  public data class Unavailable
  internal constructor(
    val reason: HeadingUnavailableReason?,
    val cause: Throwable? = null,
  ) : HeadingTrackingStatus
}

/**
 * Keeps [HeadingTrackingStatus] open: callers' `when` needs an `else` branch. The library never
 * reports it.
 */
internal data object UnspecifiedHeadingTrackingStatus : HeadingTrackingStatus

/**
 * Current state of the foreground location updates managed by [rememberLocationState].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface LocationTrackingStatus {
  /** No platform location request is active. */
  public data object Stopped : LocationTrackingStatus

  /** A platform location request is active and has not delivered its first measurement. */
  public data object Starting : LocationTrackingStatus

  /** The active location request has delivered at least one measurement. */
  public data object Tracking : LocationTrackingStatus

  /**
   * An expected or unexpected condition prevents the active request from delivering a location.
   *
   * @property reason Portable classification of the condition, or `null` when the provider has no
   *   classification for it, such as an unexpected failure. [cause] then describes the failure.
   * @property cause Underlying platform or provider exception, when one is available.
   */
  public data class Unavailable
  internal constructor(
    val reason: LocationUnavailableReason?,
    val cause: Throwable? = null,
  ) : LocationTrackingStatus
}

/**
 * Keeps [LocationTrackingStatus] open: callers' `when` needs an `else` branch. The library never
 * reports it.
 */
internal data object UnspecifiedLocationTrackingStatus : LocationTrackingStatus

/**
 * Remembers foreground location and heading state.
 *
 * Location updates are collected while [enabled] is `true` and the lifecycle is active. This
 * function never requests permission automatically; the application chooses when to call
 * [LocationState.requestPermission]. Stopping collection releases the platform request while
 * retaining the last measurements in [LocationState]. [LocationState.availability] reports static
 * provider setup, [LocationState.permission] reports foreground authorization, and
 * [LocationState.status] reports only the tracking session.
 *
 * Permission that is not determined allows collection to retry a non-prompting permission check. A
 * known denial stops location collection. Heading collection does not depend on location
 * permission.
 *
 * @param provider The [LocationProvider] to use for obtaining location updates and for observing
 *   and requesting foreground location permission. A custom provider whose
 *   [LocationProvider.permission] keeps the granted default needs no permission handling.
 * @param request Preferences for location updates.
 * @param headingProvider The [HeadingProvider] to use for obtaining device-heading updates, or
 *   `null` to not track heading.
 * @param headingRequest Preferences for device-heading updates.
 * @param enabled Whether location and heading updates should run while lifecycle-active.
 * @param lifecycleOwner The [LifecycleOwner] to scope the collection of updates to. Defaults to the
 *   current [LocalLifecycleOwner].
 * @param minActiveState The minimum [Lifecycle.State] at which to collect updates. Defaults to
 *   [Lifecycle.State.STARTED].
 * @return A remembered [LocationState] instance.
 */
@Composable
public fun rememberLocationState(
  provider: LocationProvider = rememberDefaultLocationProvider(),
  request: LocationRequest = LocationRequest.Standard,
  headingProvider: HeadingProvider? = null,
  headingRequest: HeadingRequest = HeadingRequest.Standard,
  enabled: Boolean = true,
  lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
  minActiveState: Lifecycle.State = Lifecycle.State.STARTED,
): LocationState {
  val state =
    remember(provider) {
      LocationState(
        initialAvailability = provider.backendAvailability,
        initialPermission = provider.permission.value,
      )
    }
  val permission by provider.permission.collectAsState()
  val canCollectLocation =
    when (permission) {
      LocationPermission.NotDetermined,
      is LocationPermission.Granted -> true
      is LocationPermission.NotGranted -> false
      else -> false
    }
  SideEffect {
    state.permission = permission
    state.requestPermissionAction = provider::requestPermission
  }

  LaunchedEffect(
    enabled,
    provider,
    request,
    canCollectLocation,
    state,
    state.retryKey,
    lifecycleOwner.lifecycle,
    minActiveState,
  ) {
    if (
      !enabled || state.availability != LocationBackendAvailability.Available || !canCollectLocation
    ) {
      state.status = LocationTrackingStatus.Stopped
      return@LaunchedEffect
    }

    state.status = LocationTrackingStatus.Stopped
    lifecycleOwner.lifecycle.repeatOnLifecycle(minActiveState) {
      try {
        state.status = LocationTrackingStatus.Starting
        provider
          .updates(request)
          .catch { error ->
            if (error is CancellationException) throw error
            emit(LocationEvent.Unavailable(reason = null, cause = error))
          }
          .collect { event ->
            when (event) {
              is LocationEvent.Update -> state.accept(event)
              is LocationEvent.Unavailable ->
                state.status = LocationTrackingStatus.Unavailable(event.reason, event.cause)
              else -> Unit
            }
          }
        if (
          state.status == LocationTrackingStatus.Starting ||
            state.status == LocationTrackingStatus.Tracking
        ) {
          state.status = LocationTrackingStatus.Stopped
        }
      } catch (error: CancellationException) {
        state.status = LocationTrackingStatus.Stopped
        throw error
      }
    }
  }

  LaunchedEffect(
    enabled,
    headingProvider,
    headingRequest,
    state,
    lifecycleOwner.lifecycle,
    minActiveState,
    state.retryKey,
  ) {
    if (!enabled || headingProvider == null) {
      state.headingStatus = HeadingTrackingStatus.Stopped
      return@LaunchedEffect
    }
    lifecycleOwner.lifecycle.repeatOnLifecycle(minActiveState) {
      try {
        state.headingStatus = HeadingTrackingStatus.Starting
        headingProvider
          .updates(headingRequest)
          .catch { error ->
            if (error is CancellationException) throw error
            emit(HeadingEvent.Unavailable(reason = null, cause = error))
          }
          .collect { event ->
            when (event) {
              is HeadingEvent.Update -> {
                state.lastHeading = event.measurement
                state.headingStatus = HeadingTrackingStatus.Tracking
              }
              is HeadingEvent.Unavailable -> {
                state.lastHeading = null
                state.headingStatus = HeadingTrackingStatus.Unavailable(event.reason, event.cause)
              }
              else -> Unit
            }
          }
        if (
          state.headingStatus == HeadingTrackingStatus.Starting ||
            state.headingStatus == HeadingTrackingStatus.Tracking
        ) {
          state.headingStatus = HeadingTrackingStatus.Stopped
        }
      } catch (error: CancellationException) {
        state.headingStatus = HeadingTrackingStatus.Stopped
        throw error
      }
    }
  }

  return state
}

/**
 * Returns the most accurate bearing measurement available.
 *
 * Compares the travel course from [LocationMeasurement] with the device heading from
 * [HeadingMeasurement]. Returns the measurement with the smallest estimated error, treating an
 * unknown error as infinite.
 *
 * @return The bearing with the highest accuracy, or `null` when neither source provides a bearing.
 */
public fun LocationState.mostAccurateBearing(): Bearing? = mostAccurateBearingMeasurement()?.bearing

/** Returns the estimated error of [mostAccurateBearing], or `null` when unknown. */
public fun LocationState.mostAccurateBearingAccuracy(): Rotation? =
  mostAccurateBearingMeasurement()?.accuracy

internal data class BearingMeasurement(val bearing: Bearing, val accuracy: Rotation?)

internal fun LocationState.mostAccurateBearingMeasurement(): BearingMeasurement? =
  selectMostAccurateBearing(
    lastLocation?.course?.let { BearingMeasurement(it, lastLocation?.courseAccuracy) },
    lastHeading?.let { BearingMeasurement(it.bearing, it.accuracy) },
  )

internal fun selectMostAccurateBearing(
  first: BearingMeasurement?,
  second: BearingMeasurement?,
): BearingMeasurement? =
  listOfNotNull(first, second).minByOrNull { it.accuracy ?: Double.POSITIVE_INFINITY.degrees }
