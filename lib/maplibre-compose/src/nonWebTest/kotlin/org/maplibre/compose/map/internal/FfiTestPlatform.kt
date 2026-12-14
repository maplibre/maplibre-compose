package org.maplibre.compose.map.internal

import kotlin.time.Duration
import kotlinx.io.files.Path
import org.maplibre.compose.testing.RgbaPixel

/** Platform services required by otherwise shared MapLibre Native FFI tests. */
internal expect object FfiTestPlatform {
  /** Initializes the packaged native runtime and any process-wide platform services. */
  fun initialize()

  /** A writable, test-unique cache database path. */
  fun createCacheFile(): Path

  /** Removes the cache path and any platform-owned directory containing it. */
  fun deleteCacheFile(file: Path)

  /** The backend this test process renders with, as an application would choose it. */
  val renderBackend: MapRenderBackend

  /** Creates the render driver for [renderBackend]. */
  fun createRenderDriver(): FfiTestRenderDriver

  /** Records a test as skipped in the platform's test runner. */
  fun skip(reason: String): Nothing
}

/**
 * The `file:` URL naming [path], built the way the platform builds one.
 *
 * A Windows path carries a drive letter and a backslash separator, and any path may carry
 * characters a URL must percent-encode, so this conversion belongs to the platform rather than to
 * string concatenation.
 */
internal expect fun fileUrlOf(path: Path): String

/** The path [url] names. Inverse of [fileUrlOf], so that a test can check the round trip. */
internal expect fun pathOfFileUrl(url: String): Path

/**
 * A loopback TCP port nothing listens on.
 *
 * The port is bound only long enough to learn that it is free, so a connection to it is refused
 * rather than answered or left hanging.
 */
internal expect fun unusedLoopbackPort(): Int

/**
 * Runs [block] on the calling thread under a hang watchdog.
 *
 * A test thread that is blocked in a GPU or native call ignores coroutine cancellation, so the
 * `runTest` timeout cannot end it, and the whole test process waits. If [block] is still running
 * after [dumpAfter], the watchdog prints every thread's stack to standard error. If it is still
 * running after [haltAfter], the watchdog prints the stacks again and ends the test process, so the
 * hung test fails its run instead of holding it until the CI job times out. Where the platform
 * cannot list threads, [block] runs without a watchdog.
 *
 * The watchdog starts a thread for each call and needs the runtime to stop every thread to list
 * them, so it cannot report a hang that keeps new threads from starting or the runtime from
 * stopping its threads. CI's step timeout ends those.
 */
internal expect fun <T> withHangWatchdog(
  dumpAfter: Duration,
  haltAfter: Duration,
  block: () -> T,
): T

/**
 * Platform/backend mechanics underneath the shared real-map fixture.
 *
 * One test process renders with one backend, [FfiTestPlatform.renderBackend]; CI supplies another
 * process for every other backend of the platform.
 */
internal interface FfiTestRenderDriver : MapHost {
  /** Presents one completed producer frame through the platform's production bridge. */
  fun present(frame: MapFrame): Boolean

  /** Reads one pixel after presentation. */
  fun readPixel(x: Int, y: Int): RgbaPixel

  /**
   * Forgets the last presented consumer frame.
   *
   * A replaced surface has a new producer. The previous destination still names the old session's
   * GPU objects, and a readback through that destination can stall the test thread.
   */
  fun discardPresentedFrame() {}
}
