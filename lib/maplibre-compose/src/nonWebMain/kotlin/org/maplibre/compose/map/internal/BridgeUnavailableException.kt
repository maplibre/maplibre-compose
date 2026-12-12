package org.maplibre.compose.map.internal

/**
 * Raised when a host finds that it cannot share GPU memory with the Compose window it serves:
 * Compose draws with a renderer the host has no bridge for, or no graphics driver on the machine
 * can open the other side's memory. A host that has another way to draw the map changes to it. For
 * any other host this is a failed frame like any other.
 */
internal class BridgeUnavailableException(message: String, cause: Throwable? = null) :
  RecoverableFrameException(message, cause)
