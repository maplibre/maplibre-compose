package org.maplibre.compose.interaction.internal

import org.maplibre.compose.interaction.MomentumDecay

/** Pans fling along Android's own `OverScroller` curve. */
internal actual val PlatformPanDecay: MomentumDecay = MomentumDefaults.AndroidFling
