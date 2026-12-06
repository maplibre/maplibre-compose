package org.maplibre.compose.map.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal actual fun <T> withHangWatchdog(
  dumpAfter: Duration,
  haltAfter: Duration,
  block: () -> T,
): T {
  require(haltAfter > dumpAfter) { "The watchdog must dump the stacks before it halts" }
  val watchdog = Thread {
    try {
      Thread.sleep(dumpAfter.inWholeMilliseconds)
      dumpAllThreads("A map test has run for $dumpAfter; dumping all threads:")
      Thread.sleep((haltAfter - dumpAfter).inWholeMilliseconds)
      dumpAllThreads(
        "A map test is still running after $haltAfter, past its own timeout; dumping all threads " +
          "and ending the test process:",
      )
      // The test runner forwards standard error asynchronously; give it a moment to send the dump.
      Thread.sleep(FlushGrace.inWholeMilliseconds)
    } catch (_: InterruptedException) {
      return@Thread
    }
    Runtime.getRuntime().halt(1)
  }
  watchdog.name = "map-test-hang-watchdog"
  watchdog.isDaemon = true
  watchdog.start()
  try {
    return block()
  } finally {
    watchdog.interrupt()
    // Tests share a process; a dump left printing here would interleave into the next test's
    // output. Bounded, so a wedged stderr could never hold up teardown for the daemon thread's
    // sake.
    watchdog.join(1_000)
  }
}

private fun dumpAllThreads(heading: String) {
  System.err.println(heading)
  for ((thread, stack) in Thread.getAllStackTraces()) {
    System.err.println(thread)
    for (frame in stack) System.err.println("\tat $frame")
  }
  System.err.flush()
}

private val FlushGrace = 2.seconds
