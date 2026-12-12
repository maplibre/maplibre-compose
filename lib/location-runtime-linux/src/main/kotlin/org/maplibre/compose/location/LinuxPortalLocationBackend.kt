package org.maplibre.compose.location

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.location.internal.linux.*
import org.maplibre.compose.map.XdgPortalWindow

/** Linux desktop location backend backed by the XDG Location portal. */
public class LinuxPortalLocationBackend : DesktopLocationBackend {
  override val id: String = "xdg-location-portal"

  override fun isAvailable(): Boolean =
    System.getProperty("os.name").lowercase(Locale.ROOT).startsWith("linux")

  override fun createProvider(window: XdgPortalWindow?): LocationProvider =
    LinuxPortalLocationProvider(window)

  override fun toString(): String = "LinuxPortalLocationBackend(id=$id)"
}

// TODO: Add a Linux heading backend when an independent heading API is available.
// iio-sensor-proxy exposes its compass only through GeoClue's location `Heading` field. That field
// can also contain source-provided or derived course, so it cannot reliably provide a device-facing
// heading measurement.

internal suspend fun <T> XdgPortalWindow?.withPortalParentWindow(action: suspend (String) -> T): T =
  when (val window = this) {
    is XdgPortalWindow.X11 -> action("x11:${window.windowId.toString(16)}")
    is XdgPortalWindow.Wayland ->
      window.withXdgForeignHandle { handle -> action(handle?.let { "wayland:$it" }.orEmpty()) }
    // No window, or a kind this runtime can't name to the portal: the dialog has no parent.
    else -> action("")
  }

/**
 * A desktop provider that delegates to the
 * [XDG Location portal](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html).
 *
 * [LocationProvider.permission] and [LocationProvider.requestPermission] delegate to a
 * [LinuxPortalLocationPermissionRequester] that shares the provider's portal.
 *
 * [LocationAccuracy.BestForNavigation] and [LocationAccuracy.High] map to
 * [`EXACT`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html#org-freedesktop-portal-location-createsession),
 * [LocationAccuracy.Balanced] maps to
 * [`STREET`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html#org-freedesktop-portal-location-createsession),
 * [LocationAccuracy.Low] maps to
 * [`CITY`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html#org-freedesktop-portal-location-createsession),
 * and [LocationAccuracy.Lowest] maps to
 * [`COUNTRY`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html#org-freedesktop-portal-location-createsession).
 *
 * Unlike the other desktop backends, this provider ignores [LocationRequest.minimumDistance].
 *
 * A missing portal maps [LocationProvider.backendAvailability] to
 * [LocationBackendAvailability.Unsupported]. A cancelled
 * [`Request.Response`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Request.html#org-freedesktop-portal-request-response)
 * maps to [LocationUnavailableReason.PermissionDenied]. A closed session, a stopped portal service,
 * another non-success response, or a D-Bus transport failure maps to
 * [LocationUnavailableReason.TemporarilyUnavailable]. Malformed location data and other unexpected
 * failures report a `null` reason with the failure as the cause.
 */
public class LinuxPortalLocationProvider
internal constructor(
  private val portal: LinuxLocationPortal,
  coroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : LocationProvider {
  /**
   * Creates a provider backed by the XDG Location portal.
   *
   * @param window Optional parent window for the portal permission dialog.
   */
  public constructor(window: XdgPortalWindow? = null) : this(DbusLocationPortal(window))

  private val job = SupervisorJob(coroutineScope.coroutineContext[Job])
  private val scope = CoroutineScope(coroutineScope.coroutineContext + job)
  private val requester = LinuxPortalLocationPermissionRequester(portal, scope, ownsPortal = false)

  init {
    job.invokeOnCompletion { portal.close() }
  }

  override val backendAvailability: LocationBackendAvailability =
    if (portal.available) {
      LocationBackendAvailability.Available
    } else {
      LocationBackendAvailability.Unsupported
    }

  override val permission: StateFlow<LocationPermission>
    get() = requester.status

  override fun requestPermission() {
    check(job.isActive) { "The Linux location provider is closed" }
    requester.requestForegroundPermission()
  }

  override fun updates(request: LocationRequest): Flow<LocationEvent> = callbackFlow {
    check(job.isActive) { "The Linux location provider is closed" }
    if (backendAvailability == LocationBackendAvailability.Unsupported) {
      send(LocationEvent.Unavailable(LocationUnavailableReason.Unsupported))
      close()
      return@callbackFlow
    }
    check(backendAvailability == LocationBackendAvailability.Available) {
      "Location updates require an available backend: $backendAvailability"
    }
    val collection =
      scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          currentCoroutineContext().ensureActive()
          portal.updates(request).collect { send(it) }
        } catch (error: Throwable) {
          if (job.isActive) channel.close(error)
        }
      }
    collection.invokeOnCompletion { channel.close() }
    try {
      awaitClose()
    } finally {
      withContext(NonCancellable) { collection.cancelAndJoin() }
    }
  }

  override fun close() {
    job.cancel()
  }

  override fun toString(): String =
    "LinuxPortalLocationProvider(backendAvailability=$backendAvailability, permission=${permission.value})"
}

/**
 * Observes and requests permission through the XDG Location portal.
 *
 * [LinuxPortalLocationProvider] delegates [LocationProvider.permission] and
 * [LocationProvider.requestPermission] to an instance of this class. Use it directly when a custom
 * provider needs the same portal permission behavior.
 *
 * The portal has no permission-status query. Permission therefore remains
 * [LocationPermission.NotGranted] with `canRequest = null` until a successful
 * [`Location.Start`](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.Location.html#org-freedesktop-portal-location-start)
 * response maps it to [LocationPermission.Granted] with a `null` accuracy authorization. Denied and
 * unavailable responses remain `NotGranted` with `canRequest = null`. A missing portal maps
 * [backendAvailability] to [LocationBackendAvailability.Unsupported].
 */
public class LinuxPortalLocationPermissionRequester
internal constructor(
  private val portal: LinuxLocationPortal,
  private val coroutineScope: CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.Default),
  private val ownsPortal: Boolean = true,
) : AutoCloseable {
  /**
   * Creates a permission requester backed by the XDG Location portal.
   *
   * @param window Optional parent window for the portal permission dialog.
   */
  public constructor(window: XdgPortalWindow? = null) : this(DbusLocationPortal(window))

  /** Whether the XDG Location portal is installed. */
  public val backendAvailability: LocationBackendAvailability =
    if (portal.available) {
      LocationBackendAvailability.Available
    } else {
      LocationBackendAvailability.Unsupported
    }

  private val job = SupervisorJob(coroutineScope.coroutineContext[Job])
  private val scope = CoroutineScope(coroutineScope.coroutineContext + job)
  private val mutableStatus =
    MutableStateFlow<LocationPermission>(LocationPermission.NotGranted(canRequest = null))

  /** Current foreground location permission. */
  public val status: StateFlow<LocationPermission> = mutableStatus

  override fun toString(): String =
    "LinuxPortalLocationPermissionRequester(backendAvailability=$backendAvailability, status=${status.value})"

  private val requestPending = AtomicBoolean()

  init {
    job.invokeOnCompletion { if (ownsPortal) portal.close() }
  }

  /**
   * Starts a foreground permission request and returns immediately. The result is published to
   * [status].
   */
  public fun requestForegroundPermission() {
    check(job.isActive) { "The Linux permission requester is closed" }
    if (
      backendAvailability != LocationBackendAvailability.Available ||
        status.value is LocationPermission.Granted ||
        !requestPending.compareAndSet(false, true)
    ) {
      return
    }
    scope.launch {
      try {
        mutableStatus.value =
          if (portal.requestPermission()) {
            LocationPermission.Granted(accuracy = null)
          } else {
            LocationPermission.NotGranted(canRequest = null)
          }
      } finally {
        requestPending.set(false)
      }
    }
  }

  /** Cancels pending requests and closes the portal. */
  override fun close() {
    job.cancel()
  }
}

internal interface LinuxLocationPortal : AutoCloseable {
  val available: Boolean

  /**
   * Starts a portal session to ask for location access and returns whether the portal granted it.
   * Returns false when the user denies access or the request fails.
   */
  suspend fun requestPermission(): Boolean

  fun updates(request: LocationRequest): Flow<LocationEvent>
}
