package org.maplibre.compose.map.internal

import org.maplibre.nativeffi.LogicalExtent
import org.maplibre.nativeffi.LogicalSize

/**
 * The target's size in logical pixels, which the map's scale factor turns into pixels. MapLibre
 * rejects an empty size.
 */
internal fun MapExtent.toLogicalSize() =
  LogicalSize(width = width.coerceAtLeast(1).toUInt(), height = height.coerceAtLeast(1).toUInt())

/** The target's size in logical pixels, with its scale factor. MapLibre rejects an empty size. */
internal fun MapExtent.toLogicalExtent() =
  LogicalExtent(
    width = width.coerceAtLeast(1).toUInt(),
    height = height.coerceAtLeast(1).toUInt(),
    scaleFactor = scaleFactor,
  )
