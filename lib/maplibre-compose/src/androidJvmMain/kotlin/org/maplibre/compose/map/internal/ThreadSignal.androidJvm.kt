package org.maplibre.compose.map.internal

import java.util.concurrent.Semaphore

internal actual class ThreadSignal actual constructor() {
  private val permits = Semaphore(0)

  actual fun signal() {
    permits.release()
  }

  actual fun await() {
    permits.acquireUninterruptibly()
    permits.drainPermits()
  }
}
