package org.maplibre.compose.location

import java.util.Locale
import org.maplibre.compose.map.XdgPortalWindow

/**
 * Creates the default desktop location provider for the current operating system:
 * [LinuxPortalLocationProvider] on Linux, [MacosLocationProvider] on macOS, and
 * [WindowsLocationProvider] on Windows. Any other operating system gets
 * [UnsupportedLocationProvider].
 *
 * An exception while creating the provider maps [LocationProvider.backendAvailability] to
 * [LocationBackendAvailability.Misconfigured]. The Linux provider parents its system dialogs to
 * [window], and [LocationProvider.close] releases the provider's process resources.
 */
public fun createDefaultLocationProvider(window: XdgPortalWindow? = null): LocationProvider =
  createDesktopLocationProvider(
    osName = System.getProperty("os.name"),
    linux = { LinuxPortalLocationProvider(window) },
    macos = { MacosLocationProvider() },
    windows = { WindowsLocationProvider() },
  )

internal fun createDesktopLocationProvider(
  osName: String?,
  linux: () -> LocationProvider,
  macos: () -> LocationProvider,
  windows: () -> LocationProvider,
): LocationProvider {
  val os = osName.orEmpty().lowercase(Locale.ROOT)
  val create =
    when {
      os.startsWith("linux") -> linux
      os.startsWith("mac") -> macos
      os.startsWith("windows") -> windows
      else -> return UnsupportedLocationProvider
    }
  return try {
    create()
  } catch (error: Throwable) {
    UnavailableLocationProvider(LocationBackendAvailability.Misconfigured(error))
  }
}
