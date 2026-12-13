package org.maplibre.compose.map.internal

/**
 * Queues [onPressure] on the main thread when the app should give memory back. Closing the handle
 * stops new notifications. Already queued calls can still run. Returns null on macOS.
 */
internal expect fun observeAppMemoryPressure(onPressure: () -> Unit): AutoCloseable?
