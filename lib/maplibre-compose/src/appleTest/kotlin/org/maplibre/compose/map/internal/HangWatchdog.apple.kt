package org.maplibre.compose.map.internal

import kotlin.time.Duration

/** Kotlin/Native cannot list other threads' stacks, so [block] runs without a watchdog. */
internal actual fun <T> withHangWatchdog(
  dumpAfter: Duration,
  haltAfter: Duration,
  block: () -> T,
): T = block()
