package org.maplibre.compose.interaction.internal

/** Pans fling along Android's own `OverScroller` curve. */
internal actual val PlatformPanDecay: MomentumDecay = MomentumDefaults.AndroidFling
