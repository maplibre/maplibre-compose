package org.maplibre.compose.location.internal.windows

import org.maplibre.compose.location.LocationBackendAvailability

internal interface WindowsLocationListener {
  fun onPosition(measurement: WindowsLocationMeasurement)

  fun onStatus(status: WindowsPositionStatus)

  fun onFailure(error: Throwable)
}

internal interface WindowsLocationClient : AutoCloseable {
  val backendAvailability: LocationBackendAvailability

  fun checkAccess(): WindowsAccessStatus

  fun observeAccess(onChanged: (WindowsAccessStatus) -> Unit): AutoCloseable

  fun requestAccess(onCompleted: (WindowsAccessStatus) -> Unit)

  fun createSession(
    configuration: WindowsLocationConfiguration,
    listener: WindowsLocationListener,
  ): AutoCloseable
}
