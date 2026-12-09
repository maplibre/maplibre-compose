package org.maplibre.compose.map.internal

/**
 * Calls [onPressure] whenever the app should give memory back, until the returned handle closes.
 * Runs [onPressure] on the main thread. Returns null on platforms without these notifications.
 */
internal expect fun observeAppMemoryPressure(onPressure: () -> Unit): AutoCloseable?
