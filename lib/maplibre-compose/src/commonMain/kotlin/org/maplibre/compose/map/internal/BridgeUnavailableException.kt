package org.maplibre.compose.map.internal

/**
 * Raised when a host finds that it can never share GPU memory with the Compose window it serves:
 * Compose draws with a renderer the host has no bridge for, or no graphics driver on the machine
 * can open the other side's memory. Retrying cannot help, so the map changes hosts.
 */
internal class BridgeUnavailableException(message: String, cause: Throwable? = null) :
  IllegalStateException(message, cause)
