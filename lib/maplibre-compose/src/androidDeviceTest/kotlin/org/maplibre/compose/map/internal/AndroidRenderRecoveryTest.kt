package org.maplibre.compose.map.internal

import android.graphics.PixelFormat
import android.media.ImageReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.map.MapExtent

class AndroidRenderRecoveryTest {
  @Test
  fun successful_frames_do_not_replenish_recovery_attempts() {
    assertRecoveryLimit(FrameResult.Rendered())
  }

  @Test
  fun skipped_frames_do_not_replenish_recovery_attempts() {
    assertRecoveryLimit(FrameResult.AwaitUpdate)
  }

  @Test
  fun consecutive_failures_stop_after_three_rebuilds() {
    withController { controller, renderer ->
      controller.onRenderThread {
        renderer.alwaysFail = true
        controller.requestFrame()
      }
      renderer.awaitFrameOrFailure()
      controller.onRenderThread {
        assertEquals(4, renderer.frames)
        assertEquals(4, renderer.attachments)
        assertEquals(1, renderer.failures.size)
      }
    }
  }

  @Test
  fun surface_recreation_does_not_replenish_recovery_attempts() {
    assertRecoveryLimit(FrameResult.Rendered(), recreateSurface = true)
  }

  @Test
  fun nonrecoverable_failure_is_terminal_without_rebuilding() {
    withController { controller, renderer ->
      val error = IllegalStateException("Unrecoverable test failure")
      controller.onRenderThread { renderer.nextError = error }
      draw(controller, renderer)
      controller.onRenderThread {
        assertEquals(1, renderer.attachments)
        assertEquals(1, renderer.failures.size)
        assertSame(error, renderer.failures.single().cause)
      }
    }
  }

  @Test
  fun failed_renderer_release_retains_the_surface_and_stops_recovery() {
    withController { controller, renderer ->
      val failure = IllegalStateException("Render session still borrows the surface")
      controller.onRenderThread {
        renderer.lossError = failure
        renderer.nextError = RecoverableFrameException("Test frame failure", null)
      }
      try {
        draw(controller, renderer)
        controller.onRenderThread {
          assertEquals(1, renderer.attachments, "Recovery must not offer a borrowed surface again")
          assertSame(failure, renderer.failures.single().cause)
          assertSame(failure, assertFailsWith<IllegalStateException> { controller.close() })
          assertSame(
            failure,
            assertFailsWith<IllegalStateException> { controller.surfaceDestroyed() },
          )
          assertFalse(controller.isClosed, "Failed release must keep the renderer thread available")
          val failedAttempts = renderer.losses
          renderer.lossError = null
          controller.surfaceDestroyed()
          assertEquals(
            failedAttempts + 1,
            renderer.losses,
            "The graphics must remain owned until release",
          )
        }
      } finally {
        if (!controller.isClosed) controller.onRenderThread { renderer.lossError = null }
      }
    }
  }

  @Test
  fun teardown_from_another_thread_skips_a_frame_queued_ahead_of_it() {
    withController { controller, renderer ->
      val frameQueued = CountDownLatch(1)
      val release = CountDownLatch(1)
      // Queue a frame, then hold the render thread so the frame waits ahead of the teardown.
      assertTrue(
        controller.enqueueRenderer {
          controller.requestFrame()
          frameQueued.countDown()
          release.await(10, TimeUnit.SECONDS)
        },
      )
      assertTrue(frameQueued.await(10, TimeUnit.SECONDS))
      val teardown = Thread { controller.surfaceDestroyed() }.apply { start() }
      // The teardown thread waits for the render thread only after it queued the teardown, and the
      // controller offers no other signal between the two.
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (teardown.state != Thread.State.WAITING && teardown.isAlive) {
        check(System.nanoTime() < deadline) { "The teardown never waited for the render thread" }
        Thread.yield()
      }
      release.countDown()
      teardown.join(10_000)
      assertFalse(teardown.isAlive, "Surface teardown did not finish")
      controller.onRenderThread {
        assertEquals(0, renderer.frames)
        assertEquals(0, renderer.losses)
        assertEquals(1, renderer.targetLosses, "A lost surface must keep the renderer's session")
        assertEquals(0, renderer.failures.size)
      }
    }
  }

  private fun assertRecoveryLimit(
    result: FrameResult,
    recreateSurface: Boolean = false,
  ) {
    withController { controller, renderer ->
      controller.onRenderThread { renderer.result = result }
      repeat(4) { attempt ->
        controller.onRenderThread {
          renderer.nextError = RecoverableFrameException("Test frame failure", null)
        }
        draw(controller, renderer)
        controller.onRenderThread {
          assertEquals(if (attempt == 3) 1 else 0, renderer.failures.size)
          // A new surface keeps the session, so only recovery attaches the renderer again.
          assertEquals(1 + minOf(attempt + 1, 3), renderer.attachments)
        }
        if (recreateSurface && attempt < 3) {
          controller.onRenderThread { controller.surfaceDestroyed() }
          renderer.attachSurface(controller)
          renderer.awaitFrameOrFailure()
        }
      }
      val frames = controller.onRenderThread { renderer.frames }
      val attachments = controller.onRenderThread { renderer.attachments }
      val resizes = controller.onRenderThread { renderer.resizes }
      controller.onRenderThread { controller.surfaceDestroyed() }
      renderer.attachSurface(controller)
      controller.surfaceChanged(16, 16, 1.0)
      controller.setActive(false)
      controller.setActive(true)
      controller.onRenderThread { controller.requestFrame() }
      controller.onRenderThread {
        assertEquals(frames, renderer.frames)
        assertEquals(attachments, renderer.attachments)
        assertEquals(resizes, renderer.resizes)
        assertEquals(1, renderer.failures.size)
        assertEquals(1, renderer.closes)
      }
    }
  }

  private fun draw(controller: AndroidSurfaceController, renderer: ScriptedRenderer) {
    controller.onRenderThread { controller.requestFrame() }
    renderer.awaitFrameOrFailure()
  }

  private fun <T> AndroidSurfaceController.onRenderThread(action: () -> T): T {
    val task = FutureTask(action)
    assertTrue(enqueueRenderer { task.run() }, "The render thread rejected the test action")
    return task.get(10, TimeUnit.SECONDS)
  }

  private fun withController(action: (AndroidSurfaceController, ScriptedRenderer) -> Unit) {
    ImageReader.newInstance(32, 32, PixelFormat.RGBA_8888, 2).use { reader ->
      val renderer = ScriptedRenderer(reader)
      val controller =
        AndroidSurfaceController(
          renderer,
          renderer.backend,
          onFailure = {
            renderer.failures.add(it)
            renderer.completed.add(Unit)
          },
        )
      try {
        renderer.attachSurface(controller)
        renderer.awaitFrameOrFailure()
        controller.onRenderThread {
          assertEquals(0, renderer.failures.size, "Surface initialization failed")
          renderer.frames = 0
        }
        action(controller, renderer)
      } finally {
        controller.close()
      }
    }
  }

  private class ScriptedRenderer(private val reader: ImageReader) : MapRenderer {
    override val backend = MapRenderBackend.OpenGl
    var nextError: Throwable? = null
    var lossError: Throwable? = null
    var losses = 0
    var targetLosses = 0
    var alwaysFail = false
    var result: FrameResult = FrameResult.Rendered()
    private var completedDemand = false
    var frames = 0
    var attachments = 0
    var resizes = 0
    var closes = 0
    val failures = mutableListOf<Throwable>()
    val completed = LinkedBlockingQueue<Unit>()

    fun awaitFrameOrFailure() {
      assertNotNull(completed.poll(10, TimeUnit.SECONDS), "No completed frame or terminal failure")
    }

    fun attachSurface(controller: AndroidSurfaceController) {
      controller.surfaceCreated(reader.surface, 32, 32, 1.0)
    }

    override fun onSurfaceAvailable(session: MapHostSession) {
      attachments++
      completedDemand = false
    }

    override fun onSurfaceLost(session: MapHostSession) {
      losses++
      lossError?.let { throw it }
    }

    override fun onTargetLost(session: MapHostSession) {
      targetLosses++
      // The next surface gets a frame of its own.
      completedDemand = false
    }

    override fun onSurfaceChanged(extent: MapExtent) {
      resizes++
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult {
      if (completedDemand && nextError == null && !alwaysFail) return FrameResult.AwaitUpdate
      frames++
      val error = nextError
      nextError = null
      if (error != null) throw error
      if (alwaysFail) throw RecoverableFrameException("Test frame failure", null)
      completedDemand = true
      completed.add(Unit)
      return result
    }

    override fun close() {
      closes++
    }
  }
}
