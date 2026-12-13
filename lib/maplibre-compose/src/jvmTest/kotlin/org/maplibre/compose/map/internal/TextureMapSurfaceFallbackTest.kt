package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tests controller-owned switching from a GPU bridge host to a readback fallback host. */
@OptIn(ExperimentalTestApi::class)
class TextureMapSurfaceFallbackTest {

  private enum class FailureStage {
    Acquire,
    Render,
    CompleteProducer,
    Draw,
  }

  @Test
  fun non_recoverable_failure_at_every_stage_switches_immediately_in_teardown_order() =
    runFfiComposeUiTest {
      for (stage in FailureStage.entries) {
        val events = mutableListOf<String>()
        val primary = FakeMapHost()
        val fallback = FakeMapHost()
        val primaryWrapper =
          object : MapHost by primary {
            override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
              if (stage == FailureStage.Acquire) throw IllegalStateException("Acquire failure")
              return primary.acquireFrame(extent)
            }

            override fun completeProducerAccess(frame: MapFrame) {
              if (stage == FailureStage.CompleteProducer) {
                throw IllegalStateException("Import failure")
              }
              primary.completeProducerAccess(frame)
            }

            override fun draw(
              scope: DrawScope,
              target: MapRenderTarget,
              slot: Int,
              destination: MapDestination,
            ): Boolean {
              if (stage == FailureStage.Draw) throw IllegalStateException("Draw failure")
              return primary.draw(scope, target, slot, destination)
            }

            override fun close() {
              events += "primary.close"
              primary.close()
            }
          }
        val renderer =
          ScriptedRenderer(
            events = events,
            nonRecoverableRenderFailures = if (stage == FailureStage.Render) 1 else 0,
          )
        var fallbackCreated = 0
        val result =
          MapHostResult.Created(primaryWrapper) {
            fallbackCreated++
            events += "fallback.create"
            fallback
          }

        setContent { TextureMapSurface(renderer, result, Modifier.size(64.dp)) }
        waitUntil(timeoutMillis = TimeoutMillis) { fallback.drawnTargets.isNotEmpty() }
        waitForIdle()

        assertEquals(1, fallbackCreated, "$stage")
        assertEquals(0, renderer.closes, "$stage")
        assertTrue(primary.closed, "$stage")
        assertTrue(primary.leakedFrames.isEmpty(), "$stage")
        // onSurfaceLost on the old host must finish before closing the old host or creating the
        // fallback host.
        assertEquals(
          listOf(
            "onSurfaceAvailable",
            "onSurfaceLost",
            "primary.close",
            "fallback.create",
            "onSurfaceAvailable",
          ),
          events,
          "$stage",
        )
      }
    }

  @Test
  fun exhausted_recoverable_failures_switch_to_fallback_with_fresh_budget() = runFfiComposeUiTest {
    val primary = FakeMapHost()
    var primaryAcquires = 0
    val primaryWrapper =
      object : MapHost by primary {
        override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
          primaryAcquires++
          throw MapHostException("Persistent bridge error")
        }
      }
    val fallback = FakeMapHost()
    val renderer = ScriptedRenderer(recoverableRenderFailures = MaxRecoveryAttempts)
    val result = MapHostResult.Created(primaryWrapper) { fallback }

    setContent { TextureMapSurface(renderer, result, Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) { fallback.drawnTargets.isNotEmpty() }
    waitForIdle()

    assertEquals(MaxRecoveryAttempts + 1, primaryAcquires)
    assertEquals(0, renderer.closes)
    assertTrue(primary.closed)
    assertTrue(fallback.drawnTargets.isNotEmpty())
  }

  @Test
  fun retired_session_cannot_interfere_after_fallback() {
    val primary = FakeMapHost()
    val queuedPrimary = ArrayDeque<() -> Unit>()
    val primaryWrapper =
      object : MapHost by primary {
        override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
          throw IllegalStateException("No shared memory")

        override fun enqueueRenderer(action: () -> Unit): Boolean {
          queuedPrimary.addLast(action)
          return true
        }
      }
    val fallback = FakeMapHost()
    val renderer = ScriptedRenderer()
    val controller =
      TextureSurfaceController(
        renderer,
        MapHostResult.Created(primaryWrapper) { fallback },
      )
    var frameRequests = 0
    controller.attach { frameRequests++ }
    assertEquals(1, queuedPrimary.size)

    // Trigger fallback while the primary's initial offer is still queued.
    controller.prepare(MapExtent.fromPhysical(64, 64, 1.0))
    assertTrue(primary.closed)
    val requestsAfterSwitch = frameRequests
    val availableAfterSwitch = renderer.availableCount

    // Running the retired primary's queued offer must be a no-op.
    queuedPrimary.removeFirst().invoke()
    assertEquals(availableAfterSwitch, renderer.availableCount)
    assertEquals(requestsAfterSwitch, frameRequests)
    assertEquals(0, renderer.closes)

    controller.close()
    assertTrue(fallback.closed)
  }

  @Test
  fun failing_fallback_closes_renderer_once_and_does_not_reoffer_on_reattach() {
    val primary = FakeMapHost()
    val primaryWrapper =
      object : MapHost by primary {
        override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
          throw IllegalStateException("No shared memory")
      }
    val fallback = FakeMapHost()
    val fallbackWrapper =
      object : MapHost by fallback {
        override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
          throw IllegalStateException("No Vulkan ICD")
      }
    val renderer = ScriptedRenderer()
    var fallbackCalls = 0
    val controller =
      TextureSurfaceController(
        renderer,
        MapHostResult.Created(primaryWrapper) {
          fallbackCalls++
          fallbackWrapper
        },
      )
    val extent = MapExtent.fromPhysical(64, 64, 1.0)
    controller.attach {}
    assertFalse(controller.prepare(extent))
    assertEquals(1, fallbackCalls)
    assertFalse(controller.prepare(extent))
    assertEquals(1, fallbackCalls)
    assertEquals(1, renderer.closes)

    // Re-attaching after terminal failure must not re-offer the closed primary host.
    val availableBefore = renderer.availableCount
    controller.detach()
    controller.attach {}
    assertEquals(availableBefore, renderer.availableCount)

    controller.close()
    assertTrue(fallback.closed)
  }

  @Test
  fun resize_failure_closes_renderer_without_falling_back() {
    val primary = FakeMapHost()
    val renderer = ScriptedRenderer(failOnSurfaceChanged = true)
    var fallbackCalls = 0
    val controller =
      TextureSurfaceController(
        renderer,
        MapHostResult.Created(primary) {
          fallbackCalls++
          FakeMapHost()
        },
      )
    controller.attach {}
    assertFalse(controller.prepare(MapExtent.fromPhysical(64, 64, 1.0)))
    assertEquals(0, fallbackCalls)
    assertEquals(1, renderer.closes)
    controller.close()
  }

  @Test
  fun not_ready_never_triggers_fallback() = runFfiComposeUiTest {
    val primary = FakeMapHost().apply { notReadyAcquires = 5 }
    var fallbackCalls = 0
    val renderer = ScriptedRenderer()
    val result =
      MapHostResult.Created(primary) {
        fallbackCalls++
        FakeMapHost()
      }

    setContent { TextureMapSurface(renderer, result, Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) { primary.drawnTargets.isNotEmpty() }
    waitForIdle()

    assertEquals(0, fallbackCalls)
    assertFalse(primary.closed)
    assertEquals(0, renderer.closes)
  }

  private class ScriptedRenderer(
    private val events: MutableList<String> = mutableListOf(),
    private var nonRecoverableRenderFailures: Int = 0,
    private var recoverableRenderFailures: Int = 0,
    private val failOnSurfaceChanged: Boolean = false,
  ) : MapRenderer {
    override val backend: MapRenderBackend = MapRenderBackend.Vulkan

    var availableCount = 0
      private set

    var closes = 0
      private set

    override fun onSurfaceChanged(extent: MapExtent) {
      if (failOnSurfaceChanged) throw IllegalStateException("Resize failure")
    }

    override fun onSurfaceAvailable(session: MapHostSession) {
      availableCount++
      events += "onSurfaceAvailable"
    }

    override fun onSurfaceLost(session: MapHostSession) {
      events += "onSurfaceLost"
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult {
      if (nonRecoverableRenderFailures > 0) {
        nonRecoverableRenderFailures--
        throw IllegalStateException("No matching Vulkan device")
      }
      if (recoverableRenderFailures > 0) {
        recoverableRenderFailures--
        throw RecoverableFrameException("Transient device loss", null)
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
