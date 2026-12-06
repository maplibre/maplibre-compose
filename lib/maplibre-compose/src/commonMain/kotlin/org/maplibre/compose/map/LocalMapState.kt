package org.maplibre.compose.map

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The interactive map enclosing the overlay or style content, or null outside a map and in the
 * style content of a [MapSnapshotter].
 */
public val LocalMapState: ProvidableCompositionLocal<MapState?> = staticCompositionLocalOf { null }
