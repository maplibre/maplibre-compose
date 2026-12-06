package org.maplibre.compose.map.internal

/** Raised when a map's GPU bridge cannot be built or used. */
internal class MapHostException(message: String, cause: Throwable? = null) :
  RecoverableFrameException(message, cause)
