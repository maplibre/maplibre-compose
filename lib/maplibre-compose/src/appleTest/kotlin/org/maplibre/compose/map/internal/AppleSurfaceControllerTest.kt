package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.maplibre.nativeffi.FramePacingOptions
import platform.QuartzCore.CAMetalLayer

class AppleSurfaceControllerTest {
  @Test
  fun destruction_before_layout_does_not_prevent_a_later_surface() = runAppleSurfaceTest {
    val renderer = RecordingRenderer()
    AppleSurfaceController(renderer, onFailure = { throw it }).use { controller ->
      val oldLayer = CAMetalLayer()
      val layer = CAMetalLayer()
      controller.surfaceDestroyed(oldLayer).await().getOrThrow()
      controller.surfaceLayoutChanged(layer, MapExtent.fromLogical(32, 32, 1.0))
      controller.awaitActions()
      controller.surfaceDestroyed(oldLayer).await().getOrThrow()
      assertEquals(listOf("available", "updated"), renderer.events)
      controller.surfaceDestroyed(layer).await().getOrThrow()

      controller.close()
      controller.awaitClosed()
      assertEquals(listOf("available", "updated", "released", "lost"), renderer.events)
    }
  }

  @Test
  fun terminal_failure_reports_to_the_owner_without_closing_its_map() = runAppleSurfaceTest {
    val expected = IllegalStateException("deliberate surface failure")
    var failure: Throwable? = null
    val renderer =
      object : MapRenderer {
        override val backend = MapRenderBackend.Metal

        override fun onSurfaceAvailable(session: MapHostSession) {
          throw expected
        }

        override fun onSurfaceLost(session: MapHostSession) = Unit

        override fun render(
          host: MapHostSession,
          frame: MapFrame,
          captureProjection: Boolean,
        ) = FrameResult.AwaitUpdate

        override fun close() {
          error("The presentation owner must retain control of the map")
        }
      }
    AppleSurfaceController(renderer, onFailure = { failure = it }).use { controller ->
      controller.surfaceLayoutChanged(CAMetalLayer(), MapExtent.fromLogical(32, 32, 1.0))
      controller.awaitActions()
      controller.close()
      controller.awaitClosed()
      assertSame(expected, failure)
    }
  }

  @Test
  fun renderer_release_failure_is_reported_by_completion() = runAppleSurfaceTest {
    val expected = IllegalStateException("renderer release failed")
    val renderer =
      object : MapRenderer {
        override val backend = MapRenderBackend.Metal

        override fun render(
          host: MapHostSession,
          frame: MapFrame,
          captureProjection: Boolean,
        ) = FrameResult.AwaitUpdate

        // Losing the layer releases only the kept session's target.
        override fun onTargetLost(session: MapHostSession) {
          throw expected
        }

        override fun close() = Unit
      }
    val controller = AppleSurfaceController(renderer, onFailure = {})
    val layer = attachLayer(controller)
    val detached = controller.surfaceDestroyed(layer)
    assertSame(expected, detached.await().exceptionOrNull())
    controller.close()
    assertSame(expected, assertFailsWith<IllegalStateException> { controller.awaitClosed() })
  }

  @Test
  fun successful_updates_do_not_replenish_recovery_attempts() {
    assertRecoveryLimit(replaceLayer = false)
  }

  @Test
  fun surface_loss_does_not_replenish_recovery_attempts() {
    assertRecoveryLimit(replaceLayer = true)
  }

  @Test
  fun a_failed_controller_ignores_a_later_layer() = withScriptedController { controller, renderer ->
    controller.withRendererAccess {
      renderer.nextError = IllegalStateException("Unrecoverable test failure")
      controller.requestFrame()
    }
    renderer.awaitUpdateOrFailure()
    controller.surfaceLayoutChanged(CAMetalLayer(), Extent)
    controller.withRendererAccess {
      assertEquals(1, renderer.attachments)
      assertEquals(1, renderer.failures.size)
    }
  }

  @Test
  fun frame_wakes_drain_without_updating_the_surface() = runAppleSurfaceTest {
    val renderer = RecordingRenderer()
    val controller = AppleSurfaceController(renderer, onFailure = { throw it })
    try {
      attachLayer(controller)
      var drains = 0
      val wake = checkNotNull(controller.frameWake { drains++ }.callback)
      wake()
      assertEquals(0, drains, "A wake must never drain inline")
      controller.awaitActions()
      assertEquals(1, drains)
      assertEquals(listOf("available", "updated"), renderer.events)
    } finally {
      controller.close()
      controller.awaitClosed()
    }
  }

  @Test
  fun a_frame_rate_change_reaches_the_session_pacing() = runAppleSurfaceTest {
    val renderer = RecordingRenderer()
    val controller = AppleSurfaceController(renderer, onFailure = { throw it })
    try {
      attachLayer(controller)
      assertEquals(FramePacingOptions(), controller.pacing)
      controller.setMaximumFps(30)
      controller.awaitActions()
      assertEquals(listOf("available", "updated", "updated"), renderer.events)
      assertEquals(FramePacingOptions(maximumFramesPerSecond = 30u), controller.pacing)
    } finally {
      controller.close()
      controller.awaitClosed()
    }
  }

  @Test
  fun inactive_surfaces_keep_the_session_and_resume_on_the_same_layer() = runAppleSurfaceTest {
    val renderer = RecordingRenderer()
    val controller = AppleSurfaceController(renderer, onFailure = { throw it })
    try {
      val layer = attachLayer(controller)
      controller.setActive(false)
      controller.awaitActions()
      assertEquals(listOf("available", "updated", "released"), renderer.events)
      controller.setActive(true)
      controller.awaitActions()
      assertEquals(listOf("available", "updated", "released", "updated"), renderer.events)
      controller.surfaceDestroyed(layer).await().getOrThrow()
      assertEquals("released", renderer.events.last())
      controller.surfaceLayoutChanged(CAMetalLayer(), Extent)
      controller.awaitActions()
      assertEquals(
        listOf("available", "updated", "released", "updated", "released", "updated"),
        renderer.events,
      )
    } finally {
      controller.close()
      controller.awaitClosed()
    }
    assertEquals("lost", renderer.events.last(), "Closing did not release the kept session")
  }

  private fun assertRecoveryLimit(replaceLayer: Boolean) =
    withScriptedController { controller, renderer ->
      var layer = checkNotNull(renderer.layer)
      repeat(4) { attempt ->
        controller.withRendererAccess {
          renderer.nextError = RecoverableFrameException("Test frame failure", null)
          controller.requestFrame()
        }
        renderer.awaitUpdateOrFailure()
        controller.withRendererAccess {
          assertEquals(if (attempt == 3) 1 else 0, renderer.failures.size)
          // A new layer keeps the session, so only recovery attaches the renderer again.
          assertEquals(1 + minOf(attempt + 1, 3), renderer.attachments)
        }
        if (replaceLayer && attempt < 3) {
          controller.surfaceDestroyed(layer).await().getOrThrow()
          layer = CAMetalLayer()
          controller.surfaceLayoutChanged(layer, Extent)
          renderer.awaitUpdateOrFailure()
        }
      }
    }

  /** Runs [action] after the controller configured a layer. */
  private fun withScriptedController(
    action: suspend (AppleSurfaceController, ScriptedRenderer) -> Unit,
  ) = runAppleSurfaceTest {
    val renderer = ScriptedRenderer()
    val controller =
      AppleSurfaceController(
        renderer,
        onFailure = {
          renderer.failures += it
          renderer.completed.trySend(Unit)
        },
      )
    try {
      renderer.layer = attachLayer(controller)
      renderer.awaitUpdateOrFailure()
      controller.withRendererAccess {
        assertEquals(0, renderer.failures.size, "Surface initialization failed")
      }
      action(controller, renderer)
    } finally {
      controller.close()
      withTimeout(5_000L) { controller.awaitClosed() }
    }
  }

  private suspend fun attachLayer(controller: AppleSurfaceController): CAMetalLayer {
    val layer = CAMetalLayer()
    controller.surfaceLayoutChanged(layer, Extent)
    controller.awaitActions()
    return layer
  }

  private suspend fun AppleSurfaceController.awaitActions() {
    val done = CompletableDeferred<Unit>()
    assertTrue(enqueueRenderer { done.complete(Unit) })
    done.await()
  }

  /** Applies the surface update unless a test queued [nextError]; never touches the layer. */
  private class ScriptedRenderer : MapRenderer {
    override val backend = MapRenderBackend.Metal
    var layer: CAMetalLayer? = null
    var nextError: Throwable? = null
    var attachments = 0
    val failures = mutableListOf<Throwable>()
    val completed = Channel<Unit>(Channel.UNLIMITED)

    suspend fun awaitUpdateOrFailure() {
      withTimeout(5_000L) { completed.receive() }
    }

    override fun onSurfaceAvailable(session: MapHostSession) {
      attachments++
    }

    override fun updateSurface(host: MapHostSession, target: MapRenderTarget) {
      val error = nextError
      nextError = null
      if (error != null) throw error
      completed.trySend(Unit)
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult = error("A direct surface must not request a Kotlin frame")

    override fun close() = Unit
  }

  private class RecordingRenderer : MapRenderer {
    val events = mutableListOf<String>()
    override val backend = MapRenderBackend.Metal

    override fun onSurfaceAvailable(session: MapHostSession) {
      events += "available"
    }

    override fun updateSurface(host: MapHostSession, target: MapRenderTarget) {
      events += "updated"
    }

    override fun onTargetLost(session: MapHostSession) {
      events += "released"
    }

    override fun onSurfaceLost(session: MapHostSession) {
      events += "lost"
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ) = FrameResult.AwaitUpdate

    override fun close() = Unit
  }

  private companion object {
    val Extent = MapExtent.fromLogical(32, 32, 1.0)
  }
}

/**
 * Runs [action] with `Dispatchers.Main`, the controller's render thread, on the test scheduler.
 * Tests run on the process main thread, so the controller's render-thread checks hold.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun runAppleSurfaceTest(action: suspend () -> Unit) {
  Dispatchers.setMain(StandardTestDispatcher())
  try {
    runTest { action() }
  } finally {
    Dispatchers.resetMain()
  }
}
