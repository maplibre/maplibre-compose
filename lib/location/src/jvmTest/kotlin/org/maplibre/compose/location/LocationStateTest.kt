package org.maplibre.compose.location

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class LocationStateTest {
  @Test
  fun providerMisconfigurationPreventsCollection() = withMainDispatcher {
    runComposeUiTest {
      val cause = IllegalStateException("multiple backends")
      val provider =
        FakeLocationProvider.active(
          location(13.0),
          backendAvailability = LocationBackendAvailability.Misconfigured(cause),
        )
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = provider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil { state?.availability == LocationBackendAvailability.Misconfigured(cause) }
      assertEquals(LocationTrackingStatus.Stopped, state?.status)
      assertFalse(provider.active)
    }
  }

  @Test
  fun unknownPermissionRetriesFailureWithoutRestartingOnGrant() = withMainDispatcher {
    runComposeUiTest {
      val failure = IllegalStateException("permission initialization failed")
      val expected = location(13.0)
      var provider: FakeLocationProvider? = null
      provider =
        FakeLocationProvider(
          initialPermission = LocationPermission.NotDetermined,
          onUpdates = { attempt ->
            if (attempt == 1) {
              emit(LocationEvent.Unavailable(null, failure))
            } else {
              provider!!.setPermission(
                LocationPermission.Granted(LocationAccuracyAuthorization.Precise),
              )
              emit(locationUpdate(expected))
              awaitCancellation()
            }
          },
        )
      val lifecycleOwner = ResumedLifecycleOwner()
      var state: LocationState? = null
      setContent {
        state = rememberLocationState(provider = provider, lifecycleOwner = lifecycleOwner)
      }

      waitUntil { state?.status is LocationTrackingStatus.Unavailable }
      assertEquals(LocationPermission.NotDetermined, state?.permission)
      assertSame(failure, assertIs<LocationTrackingStatus.Unavailable>(state?.status).cause)
      runOnIdle { state?.retry() }
      waitUntil { state?.lastLocation == expected }
      waitForIdle()
      assertEquals(2, provider.attempts)
      assertEquals(1, provider.stopCount)
      assertEquals(0, provider.requestCount)

      runOnIdle { provider.setPermission(LocationPermission.NotGranted(canRequest = false)) }
      waitUntil { !provider.active }
      assertEquals(LocationTrackingStatus.Stopped, state?.status)
    }
  }

  @Test
  fun unknownPermissionStopsWhenAuthorizationIsDeniedWithoutRequestingIt() = withMainDispatcher {
    runComposeUiTest {
      var provider: FakeLocationProvider? = null
      provider =
        FakeLocationProvider(
          initialPermission = LocationPermission.NotDetermined,
          onUpdates = {
            provider!!.setPermission(LocationPermission.NotGranted(canRequest = true))
            awaitCancellation()
          },
        )
      val lifecycleOwner = ResumedLifecycleOwner()
      var state: LocationState? = null
      setContent {
        state = rememberLocationState(provider = provider, lifecycleOwner = lifecycleOwner)
      }
      waitUntil { provider.stopCount > 0 && state?.permission is LocationPermission.NotGranted }
      assertEquals(LocationTrackingStatus.Stopped, state?.status)
      assertEquals(1, provider.attempts)
      assertEquals(0, provider.requestCount)
    }
  }

  @Test
  fun permissionGrantStartsAndRevocationStopsProviderUpdates() = withMainDispatcher {
    runComposeUiTest {
      val lifecycleOwner = ResumedLifecycleOwner()
      val expected = location(13.0)
      val provider =
        FakeLocationProvider.active(
          expected,
          initialPermission = LocationPermission.NotGranted(canRequest = true),
        )
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = provider,
            lifecycleOwner = lifecycleOwner,
          )
      }

      waitUntil {
        state?.permission == LocationPermission.NotGranted(canRequest = true) &&
          state.status == LocationTrackingStatus.Stopped
      }
      assertFalse(provider.active)
      runOnIdle { state?.requestPermission() }
      assertEquals(1, provider.requestCount)

      runOnIdle {
        provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Precise))
      }
      waitUntil { provider.active && state?.lastLocation == expected }

      runOnIdle { provider.setPermission(LocationPermission.NotGranted(canRequest = false)) }
      waitUntil { !provider.active && state?.status == LocationTrackingStatus.Stopped }
      assertTrue(provider.stopCount > 0)
    }
  }

  @Test
  fun headingCollectsWithoutLocationPermission() = withMainDispatcher {
    runComposeUiTest {
      val headingProvider = FakeHeadingProvider.mutable()
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider =
              FakeLocationProvider.finite(
                initialPermission = LocationPermission.NotGranted(canRequest = true),
              ),
            headingProvider = headingProvider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil { headingProvider.activeCollectors == 1 }
      assertEquals(LocationPermission.NotGranted(canRequest = true), state?.permission)
    }
  }

  @Test
  fun lifecycleStartsAndStopsHeadingUpdates() = withMainDispatcher {
    runComposeUiTest {
      val lifecycleOwner = ResumedLifecycleOwner()
      val headingProvider = FakeHeadingProvider.mutable()
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = FakeLocationProvider.finite(),
            headingProvider = headingProvider,
            lifecycleOwner = lifecycleOwner,
          )
      }

      waitUntil { headingProvider.activeCollectors == 1 }
      runOnIdle { lifecycleOwner.moveTo(Lifecycle.State.CREATED) }
      waitUntil {
        headingProvider.activeCollectors == 0 &&
          state?.headingStatus == HeadingTrackingStatus.Stopped
      }
    }
  }

  @Test
  fun defaultPermissionProviderCollectsWithoutPermissionWiring() = withMainDispatcher {
    runComposeUiTest {
      val expected = location(13.0)
      val provider = FakeLocationProvider.active(expected)
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = provider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil { provider.active && state?.lastLocation == expected }
      assertEquals(
        LocationPermission.Granted(accuracy = null),
        state?.permission,
      )
    }
  }

  @Test
  fun headingFailureDoesNotStopLocationCollection() = withMainDispatcher {
    runComposeUiTest {
      val expected = location(13.0)
      val locationProvider = FakeLocationProvider.active(expected)
      val failure = IllegalStateException("sensor failed")
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = locationProvider,
            headingProvider = FakeHeadingProvider { throw failure },
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil {
        locationProvider.active &&
          state?.let {
            it.lastLocation == expected &&
              it.headingStatus == HeadingTrackingStatus.Unavailable(reason = null, cause = failure)
          } == true
      }
      assertEquals(LocationTrackingStatus.Tracking, state?.status)
    }
  }

  @Test
  fun unavailableHeadingClearsLastHeadingUntilRetry() = withMainDispatcher {
    runComposeUiTest {
      val expected = heading(90.0)
      val headingProvider = FakeHeadingProvider { attempt ->
        if (attempt == 1) {
          emit(HeadingEvent.Update(expected))
          emit(HeadingEvent.Unavailable(reason = null))
          return@FakeHeadingProvider
        }
        emit(HeadingEvent.Update(expected))
        awaitCancellation()
      }
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = FakeLocationProvider.active(location(13.0)),
            headingProvider = headingProvider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil {
        state?.headingStatus == HeadingTrackingStatus.Unavailable(reason = null) &&
          state.lastHeading == null
      }
      runOnIdle { state?.retry() }
      waitUntil {
        headingProvider.attempts == 2 &&
          state?.lastHeading == expected &&
          state.headingStatus == HeadingTrackingStatus.Tracking
      }
    }
  }

  @Test
  fun retryRestartsLocationAfterUnavailableSession() = withMainDispatcher {
    runComposeUiTest {
      val expected = location(13.0)
      val provider = FakeLocationProvider { attempt ->
        if (attempt == 1) {
          emit(LocationEvent.Unavailable(LocationUnavailableReason.ServicesDisabled))
          return@FakeLocationProvider
        }
        emit(locationUpdate(expected))
        awaitCancellation()
      }
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = provider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil {
        state?.status ==
          LocationTrackingStatus.Unavailable(LocationUnavailableReason.ServicesDisabled)
      }
      runOnIdle { state?.retry() }
      waitUntil {
        provider.attempts == 2 &&
          state?.lastLocation == expected &&
          state.status == LocationTrackingStatus.Tracking
      }
    }
  }

  @Test
  fun disablingStopsCollectionsAndRetainsLastValues() = withMainDispatcher {
    runComposeUiTest {
      val expectedLocation = location(13.0)
      val expectedHeading = heading(90.0)
      val locationProvider = FakeLocationProvider.active(expectedLocation)
      val headingProvider = FakeHeadingProvider.mutable()
      var enabled by mutableStateOf(true)
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            enabled = enabled,
            provider = locationProvider,
            headingProvider = headingProvider,
            lifecycleOwner = ResumedLifecycleOwner(),
          )
      }

      waitUntil { locationProvider.active && headingProvider.activeCollectors == 1 }
      runOnIdle { headingProvider.headings.tryEmit(expectedHeading) }
      waitUntil { state?.lastLocation == expectedLocation && state.lastHeading == expectedHeading }

      runOnIdle { enabled = false }
      waitUntil {
        !locationProvider.active &&
          headingProvider.activeCollectors == 0 &&
          state?.status == LocationTrackingStatus.Stopped &&
          state.headingStatus == HeadingTrackingStatus.Stopped
      }
      assertEquals(expectedLocation, state?.lastLocation)
      assertEquals(expectedHeading, state?.lastHeading)
    }
  }

  @Test
  fun completedProviderUpdatesStopTracking() = withMainDispatcher {
    runComposeUiTest {
      val expected = location(13.0)
      val lifecycleOwner = ResumedLifecycleOwner()
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = FakeLocationProvider.finite(expected),
            lifecycleOwner = lifecycleOwner,
          )
      }

      waitUntil {
        state?.let { it.lastLocation == expected && it.status == LocationTrackingStatus.Stopped } ==
          true
      }
    }
  }

  @Test
  fun replacingProviderMovesHeadingCollectionToNewState() = withMainDispatcher {
    runComposeUiTest {
      val lifecycleOwner = ResumedLifecycleOwner()
      val headingProvider = FakeHeadingProvider.mutable()
      var provider by mutableStateOf<LocationProvider>(FakeLocationProvider.finite())
      var state: LocationState? = null

      setContent {
        state =
          rememberLocationState(
            provider = provider,
            headingProvider = headingProvider,
            lifecycleOwner = lifecycleOwner,
          )
      }
      val originalState = state

      runOnIdle { provider = FakeLocationProvider.finite() }
      waitUntil { state !== originalState }
      val expected = heading(90.0)
      runOnIdle { headingProvider.headings.tryEmit(expected) }

      waitUntil { state?.lastHeading == expected }
      assertNull(originalState?.lastHeading)
    }
  }

  @Test
  fun replacingTrackedStateMovesLocationCollectionToNewState() = runComposeUiTest {
    val first = LocationState()
    val second = LocationState()
    var trackedState by mutableStateOf(first)
    val observed = mutableListOf<LocationMeasurement>()

    setContent {
      LocationTrackingEffect(trackedState) { change ->
        observed += change.currentLocation
      }
    }
    val firstLocation = location(13.0)
    runOnIdle { first.lastLocation = firstLocation }
    waitUntil { observed == listOf(firstLocation) }

    val secondLocation = location(14.0)
    runOnIdle {
      trackedState = second
      second.lastLocation = secondLocation
    }

    waitUntil { observed == listOf(firstLocation, secondLocation) }
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
private inline fun withMainDispatcher(block: () -> Unit) {
  Dispatchers.setMain(Dispatchers.Unconfined)
  try {
    block()
  } finally {
    Dispatchers.resetMain()
  }
}

private class ResumedLifecycleOwner : LifecycleOwner {
  private val registry =
    LifecycleRegistry.createUnsafe(this).apply {
      currentState = Lifecycle.State.RESUMED
    }

  override val lifecycle: Lifecycle = registry

  fun moveTo(state: Lifecycle.State) {
    registry.currentState = state
  }
}

private class FakeLocationProvider(
  initialPermission: LocationPermission? = null,
  override val backendAvailability: LocationBackendAvailability =
    LocationBackendAvailability.Available,
  private val onUpdates: suspend FlowCollector<LocationEvent>.(attempt: Int) -> Unit,
) : LocationProvider {
  private val permissionFlow = initialPermission?.let(::MutableStateFlow)

  override val permission: StateFlow<LocationPermission>
    get() = permissionFlow ?: super.permission

  var active = false
  var attempts = 0
  var stopCount = 0
  var requestCount = 0

  fun setPermission(value: LocationPermission) {
    checkNotNull(permissionFlow) { "FakeLocationProvider uses default permission" }.value = value
  }

  override fun requestPermission() {
    requestCount++
  }

  override fun updates(request: LocationRequest): Flow<LocationEvent> = flow {
    val attempt = ++attempts
    active = true
    try {
      onUpdates(attempt)
    } finally {
      active = false
      stopCount++
    }
  }

  companion object {
    fun active(
      location: LocationMeasurement,
      initialPermission: LocationPermission? = null,
      backendAvailability: LocationBackendAvailability = LocationBackendAvailability.Available,
    ) =
      FakeLocationProvider(initialPermission, backendAvailability) {
        emit(locationUpdate(location))
        awaitCancellation()
      }

    fun finite(
      vararg locations: LocationMeasurement,
      initialPermission: LocationPermission? = null,
    ) =
      FakeLocationProvider(initialPermission) {
        for (location in locations) emit(locationUpdate(location))
      }
  }
}

private class FakeHeadingProvider(
  private val onUpdates: suspend FlowCollector<HeadingEvent>.(attempt: Int) -> Unit,
) : HeadingProvider {
  val headings = MutableSharedFlow<HeadingMeasurement>(extraBufferCapacity = 1)
  var activeCollectors = 0
  var attempts = 0

  override fun updates(request: HeadingRequest): Flow<HeadingEvent> = flow {
    val attempt = ++attempts
    activeCollectors++
    try {
      onUpdates(attempt)
    } finally {
      activeCollectors--
    }
  }

  companion object {
    fun mutable(): FakeHeadingProvider {
      lateinit var provider: FakeHeadingProvider
      provider = FakeHeadingProvider { emitAll(provider.headings.map(HeadingEvent::Update)) }
      return provider
    }
  }
}

private fun locationUpdate(measurement: LocationMeasurement) =
  LocationEvent.Update(measurement = measurement, measurementMark = TimeSource.Monotonic.markNow())

private fun heading(degrees: Double): HeadingMeasurement =
  HeadingMeasurement(
    bearing = Bearing.North + degrees.degrees,
    reference = HeadingReference.TrueNorth,
    accuracy = null,
    measuredAt = Clock.System.now(),
  )

private fun location(longitude: Double): LocationMeasurement =
  LocationMeasurement(
    position = Position(longitude, 52.0),
    measuredAt = Clock.System.now(),
  )
