package org.maplibre.compose.map.internal

/**
 * Calls [onPressure] whenever the app should give memory back, until the returned handle closes.
 * Returns null on a platform that doesn't signal it. [onPressure] runs on the thread that posted
 * the signal and must be safe to call from any thread.
 */
internal expect fun observeAppMemoryPressure(onPressure: () -> Unit): AutoCloseable?
