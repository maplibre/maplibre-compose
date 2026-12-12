package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogger
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.map.internal.desktop.bridge.FallbackMapHost
import org.maplibre.compose.map.internal.desktop.bridge.MapRendererThread
import org.maplibre.compose.map.internal.desktop.bridge.ReplaceableMapHost

/** A map surface whose host changes to its fallback during the first frame. */
@OptIn(ExperimentalTestApi::class)
class DesktopMapSurfaceFallbackTest {

  @Test
  fun a_bridge_that_cannot_attach_hands_over_without_a_failed_frame() = runFfiComposeUiTest {
    val renderer = ScriptedRenderer(unavailableRenders = 1)

    val (fallback, warnings) = drawThroughTheFallback(renderer, Bridge(importsFrames = true))

    // The session leaves the bridge's target for the fallback's.
    assertEquals(1, renderer.surfaceLosses)
    assertEquals(0, renderer.closes)
    assertEquals(0, fallback.foreignDraws)
    assertEquals(1, warnings.size, "$warnings")
    assertTrue("copied through system memory" in warnings.single(), "$warnings")
  }

  @Test
  fun a_handover_spends_none_of_the_recovery_budget() = runFfiComposeUiTest {
    val renderer = ScriptedRenderer(unavailableRenders = 1, failingRenders = MaxRecoveryAttempts)

    val (_, warnings) = drawThroughTheFallback(renderer, Bridge(importsFrames = true))

    assertEquals(0, renderer.closes)
    assertEquals(
      (1..MaxRecoveryAttempts).map { "attempt $it of $MaxRecoveryAttempts" },
      warnings
        .filter { "rebuilding the render session" in it }
        .map { it.substringAfter('(').trimEnd(')') },
      "$warnings",
    )
  }

  @Test
  fun a_bridge_that_cannot_import_its_first_frame_draws_nothing_until_the_fallback_does() =
    runFfiComposeUiTest {
      val renderer = ScriptedRenderer()

      val (fallback, warnings) = drawThroughTheFallback(renderer, Bridge(importsFrames = false))

      // The bridge's frame reached the surface and drew nothing, and the session was kept.
      assertTrue(fallback.foreignDraws >= 1)
      assertEquals(0, renderer.surfaceLosses)
      assertEquals(0, renderer.closes)
      assertEquals(1, warnings.size, "$warnings")
      assertTrue("copied through system memory" in warnings.single(), "$warnings")
    }

  @Test
  fun a_host_with_no_fallback_retries_an_unavailable_bridge_as_any_failed_frame() =
    runFfiComposeUiTest {
      val renderer = ScriptedRenderer(unavailableRenders = 1)
      val host = FakeMapHost()

      val warnings = captureWarnings {
        setContent {
          DesktopMapSurface(renderer, MapHostResult.Created(host), Modifier.size(64.dp))
        }
        waitUntil(timeoutMillis = TimeoutMillis) {
          host.drawnTargets.isNotEmpty() || renderer.closes > 0
        }
      }

      assertEquals(0, renderer.closes)
      assertEquals(1, renderer.surfaceLosses)
      assertEquals(1, warnings.size, "$warnings")
      assertTrue("attempt 1 of $MaxRecoveryAttempts" in warnings.single(), "$warnings")
    }

  private inline fun captureWarnings(block: () -> Unit): List<String> {
    val warnings = mutableListOf<String>()
    val previous = MapLogging.logger
    MapLogging.logger = MapLogger { record ->
      if (record.level >= MapLogLevel.Warning) synchronized(warnings) { warnings += record.message }
    }
    try {
      block()
    } finally {
      MapLogging.logger = previous
    }
    return synchronized(warnings) { warnings.toList() }
  }

  /** Shows a surface on [bridge] until its fallback has drawn, and returns what was warned. */
  private fun ComposeUiTest.drawThroughTheFallback(
    renderer: ScriptedRenderer,
    bridge: Bridge,
  ): Pair<OwnFramesHost, List<String>> {
    val fallback = OwnFramesHost()
    val host = FallbackMapHost(bridge, "a test window") { fallback }
    val warnings =
      try {
        captureWarnings {
          setContent {
            DesktopMapSurface(renderer, MapHostResult.Created(host), Modifier.size(64.dp))
          }
          waitUntil(timeoutMillis = TimeoutMillis) { fallback.ownDraws > 0 || renderer.closes > 0 }
          waitForIdle()
        }
      } finally {
        bridge.rendererThread.close()
      }
    assertTrue(fallback.ownDraws > 0, "The fallback drew nothing. Warnings: $warnings")
    return fallback to warnings
  }

  /** A bridge that Compose can import no frame from when [importsFrames] is false. */
  private class Bridge(
    private val importsFrames: Boolean,
    private val fake: FakeMapHost = FakeMapHost(),
  ) : ReplaceableMapHost, MapHost by fake {
    override val rendererThread = MapRendererThread("maplibre-surface-fallback-test")
    override val hasPresentableFrame = false

    override fun completeProducerAccess(frame: MapFrame) {
      if (!importsFrames) throw BridgeUnavailableException("Compose cannot import the frame")
      error("This bridge was expected to fail before its first frame")
    }

    override fun closeKeepingRendererThread() {}
  }

  /** A host that, like a real one, draws only the frames it acquired. */
  private class OwnFramesHost(private val fake: FakeMapHost = FakeMapHost()) : MapHost by fake {
    private val own = mutableListOf<MapRenderTarget>()

    var ownDraws = 0
      private set

    var foreignDraws = 0
      private set

    override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
      fake.acquireFrame(extent).also {
        if (it is MapFrameAcquisition.Acquired) own += it.frame.target
      }

    override fun draw(
      scope: DrawScope,
      target: MapRenderTarget,
      slot: Int,
      destination: MapDestination,
    ): Boolean {
      if (own.none { it === target }) {
        foreignDraws++
        return false
      }
      ownDraws++
      return true
    }
  }

  /**
   * Finds its first [unavailableRenders] frames' bridge unavailable, as a session does that cannot
   * attach to the bridge's device, then fails [failingRenders] frames, then renders.
   */
  private class ScriptedRenderer(
    private var unavailableRenders: Int = 0,
    private var failingRenders: Int = 0,
  ) : MapRenderer {
    override val backend: MapRenderBackend = MapRenderBackend.Vulkan

    var surfaceLosses = 0
      private set

    var closes = 0
      private set

    override fun onSurfaceChanged(extent: MapExtent) {}

    override fun onSurfaceAvailable(session: MapHostSession) {}

    override fun onSurfaceLost(session: MapHostSession) {
      surfaceLosses++
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult {
      if (unavailableRenders > 0) {
        unavailableRenders--
        throw BridgeUnavailableException(
          "MapLibre has no graphics device that matches the window's",
        )
      }
      if (failingRenders > 0) {
        failingRenders--
        throw RecoverableFrameException("The renderer lost its device", null)
      }
      return FrameResult.Rendered()
    }

    override fun presentationAnchor(extent: MapExtent): MapPresentationAnchor =
      extent.centerPresentationAnchor()

    override fun close() {
      closes++
    }
  }

  private companion object {
    const val MaxRecoveryAttempts = 3
    const val TimeoutMillis = 10_000L
  }
}
