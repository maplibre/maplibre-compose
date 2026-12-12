package org.maplibre.compose.map.internal.desktop.bridge

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertIsNot
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogger
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.FakeMapHost
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.RecoverableFrameException

class FallbackMapHostTest {
  private val thread = MapRendererThread("maplibre-fallback-test")
  private var fallbacks = 0

  @AfterTest
  fun closeThread() {
    thread.close()
  }

  private fun countedFallback(): MapHost {
    fallbacks++
    return FakeMapHost()
  }

  private fun fallbackHost(
    preferred: ReplaceableMapHost,
    createFallback: (MapRendererThread) -> MapHost = { countedFallback() },
  ) = FallbackMapHost(preferred, "a test window", createFallback)

  @Test
  fun a_bridge_that_is_unavailable_on_its_first_frame_hands_the_map_to_the_fallback() {
    val fallback = FakeMapHost()
    val preferred = TestBridge(thread, unavailableAfter = 0)
    var fallbackThread: MapRendererThread? = null
    val host =
      fallbackHost(preferred) {
        fallbackThread = it
        fallback
      }

    assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(Extent))
    assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(Extent))

    assertEquals(2, fallback.acquiredFrames)
    assertEquals(1, preferred.closures)
    // MapLibre stays bound to the bridge's renderer thread, so the fallback renders on it.
    assertSame(thread, fallbackThread)
    assertEquals(1, thread.run { 1 })
    host.close()
    assertTrue(fallback.closed)
  }

  @Test
  fun a_context_that_does_not_exist_yet_waits_instead_of_falling_back() {
    val fake = FakeMapHost().apply { notReadyAcquires = 1 }
    val host = fallbackHost(TestBridge(thread, fake = fake))

    assertEquals(MapFrameAcquisition.NotReady, host.acquireFrame(Extent))
    assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(Extent))
    assertEquals(1, fake.acquiredFrames)
    assertEquals(0, fallbacks)
  }

  @Test
  fun other_failures_reach_the_caller_and_keep_the_preferred_bridge() {
    val fake = FakeMapHost()
    fake.acquireOutcomes += FakeMapHost.AcquireOutcome.UnexpectedFailure
    fake.acquireOutcomes += FakeMapHost.AcquireOutcome.Failure
    val host = fallbackHost(TestBridge(thread, fake = fake))

    assertIsNot<BridgeUnavailableException>(
      assertFailsWith<IllegalStateException> { host.acquireFrame(Extent) },
    )
    assertFailsWith<RecoverableFrameException> { host.acquireFrame(Extent) }
    val frame = assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(Extent)).frame
    assertFailsWith<IllegalArgumentException> {
      host.withProducerAccess(frame) { throw IllegalArgumentException("Another failure") }
    }
    assertEquals(1, fake.acquiredFrames)
    assertEquals(0, fallbacks)
  }

  @Test
  fun a_bridge_that_has_brought_a_frame_to_compose_is_never_replaced() {
    val host = fallbackHost(TestBridge(thread, unavailableAfter = 1))

    host.completeProducerAccess(host.acquire())
    assertFailsWith<BridgeUnavailableException> { host.acquireFrame(Extent) }
    assertFailsWith<BridgeUnavailableException> { host.completeConsumerAccess() }
    assertEquals(0, fallbacks)
  }

  @Test
  fun a_bridge_that_completed_a_frame_without_bringing_it_to_compose_can_still_be_replaced() {
    val fallback = FakeMapHost()
    val preferred = TestBridge(thread, unavailableAfter = 1, presentsFrames = false)
    val host = fallbackHost(preferred) { fallback }

    // Compose had no context yet, so the bridge completed this frame without importing it.
    host.completeProducerAccess(host.acquire())
    host.acquire()

    assertTrue(host.fellBack)
    assertEquals(1, fallback.acquiredFrames)
  }

  @Test
  fun a_bridge_that_cannot_render_its_first_frame_hands_the_map_to_the_fallback() {
    val fallback = FakeMapHost()
    val host = fallbackHost(TestBridge(thread)) { fallback }
    val frame = host.acquire()

    // The surface rebuilds its render session after this failure, then renders on the fallback.
    assertFailsWith<RecoverableFrameException> {
      host.withProducerAccess(frame) { throw BridgeUnavailableException("No matching device") }
    }
    host.releaseFrame(frame)

    host.acquire()
    assertEquals(1, fallback.acquiredFrames)
  }

  @Test
  fun a_bridge_that_cannot_import_its_first_frame_hands_the_map_to_the_fallback() {
    val fallback = FakeMapHost()
    val host = fallbackHost(TestBridge(thread, importsFrames = false)) { fallback }
    val frame = host.acquire()

    host.withProducerAccess(frame) {}
    host.completeProducerAccess(frame)
    host.releaseFrame(frame)

    host.acquire()
    assertEquals(1, fallback.acquiredFrames)
  }

  @Test
  fun falling_back_warns_once_and_survives_a_bridge_that_cannot_close() {
    val warnings = warningsOf {
      val host =
        fallbackHost(TestBridge(thread, unavailableAfter = 0, closes = false)) { FakeMapHost() }
      repeat(3) { host.completeProducerAccess(host.acquire()) }
    }
    assertEquals(1, warnings.size, "Warnings: $warnings")
    assertTrue("a test window" in warnings.single(), warnings.single())
  }

  @Test
  fun a_fallback_that_cannot_start_does_not_claim_to_be_copying_frames() {
    val fallback = FakeMapHost()
    fallback.acquireOutcomes += FakeMapHost.AcquireOutcome.UnexpectedFailure
    val host = fallbackHost(TestBridge(thread, unavailableAfter = 0)) { fallback }

    val whileFailing = warningsOf {
      assertFailsWith<IllegalStateException> { host.acquireFrame(Extent) }
      // A frame that was acquired but not rendered has copied nothing either.
      host.releaseFrame(host.acquire())
    }
    val onceRunning = warningsOf { repeat(2) { host.completeProducerAccess(host.acquire()) } }

    assertEquals(emptyList(), whileFailing)
    assertEquals(1, onceRunning.size, "Warnings: $onceRunning")
  }

  @Test
  fun a_bridge_that_never_drew_has_no_consumer_reads_to_finish() {
    val host = fallbackHost(TestBridge(thread, unavailableAfter = 0))

    // A surface detaches before its first frame when its window closes early.
    host.completeConsumerAccess()
  }

  private fun MapHost.acquire(): MapFrame =
    assertIs<MapFrameAcquisition.Acquired>(acquireFrame(Extent)).frame

  private fun warningsOf(block: () -> Unit): List<String> {
    val warnings = mutableListOf<String>()
    val previous = MapLogging.logger
    MapLogging.logger = MapLogger { record ->
      if (record.level >= MapLogLevel.Warning) warnings += record.message
    }
    try {
      block()
    } finally {
      MapLogging.logger = previous
    }
    return warnings
  }

  /**
   * A bridge whose Compose side cannot be reached once it has acquired [unavailableAfter] frames,
   * or that cannot bring a rendered frame to Compose when [importsFrames] is false.
   */
  private class TestBridge(
    override val rendererThread: MapRendererThread,
    private val unavailableAfter: Int = Int.MAX_VALUE,
    private val importsFrames: Boolean = true,
    private val presentsFrames: Boolean = true,
    private val closes: Boolean = true,
    private val fake: FakeMapHost = FakeMapHost(),
  ) : ReplaceableMapHost, MapHost by fake {
    var closures = 0
      private set

    override var hasPresentableFrame = false
      private set

    private val unavailable: Boolean
      get() = fake.acquiredFrames >= unavailableAfter

    override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
      if (unavailable) throw unavailable()
      return fake.acquireFrame(extent)
    }

    override fun completeProducerAccess(frame: MapFrame) {
      if (!importsFrames) throw unavailable()
      fake.completeProducerAccess(frame)
      hasPresentableFrame = presentsFrames
    }

    override fun completeConsumerAccess() {
      if (unavailable) throw unavailable()
    }

    override fun closeKeepingRendererThread() {
      closures++
      check(closes) { "The context is gone" }
    }

    override fun close() {
      closeKeepingRendererThread()
      rendererThread.close()
    }

    private fun unavailable() = BridgeUnavailableException("Compose draws with another renderer")
  }

  private companion object {
    val Extent = MapExtent.fromPhysical(64, 64, 1.0)
  }
}
