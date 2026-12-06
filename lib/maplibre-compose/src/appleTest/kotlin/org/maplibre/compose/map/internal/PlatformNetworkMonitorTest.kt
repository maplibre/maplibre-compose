package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

class PlatformNetworkMonitorTest {
  @Test
  fun the_system_monitor_delivers_an_initial_status_and_can_restart() =
    runTest(timeout = 30.seconds) {
      repeat(3) {
        val received = CompletableDeferred<Unit>()
        startPlatformNetworkMonitor { received.complete(Unit) }.use { received.await() }
      }
    }
}
