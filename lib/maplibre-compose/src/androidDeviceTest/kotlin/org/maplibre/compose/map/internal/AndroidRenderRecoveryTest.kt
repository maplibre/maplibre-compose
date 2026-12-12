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

class AndroidRenderRecoveryTest {
  @Test
  fun successful_surface_updates_do_not_replenish_recovery_attempts() {
    assertRecoveryLimit()
  }

  @Test
  fun consecutive_failures_stop_after_three_rebuilds() {
    withController { controller, renderer ->
      controller.onRenderThread {
        renderer.alwaysFail = true
        controller.requestFrame()
      }
      renderer.awaitUpdateOrFailure()
      controller.onRenderThread {
        assertEquals(4, renderer.updates)
        assertEquals(4, renderer.attachments)
        assertEquals(1, renderer.failures.size)
      }
    }
  }

  @Test
  fun surface_recreation_does_not_replenish_recovery_attempts() {
    assertRecoveryLimit(recreateSurface = true)
  }

  @Test
  fun nonrecoverable_failure_is_terminal_without_rebuilding() {
    withController { controller, renderer ->
      val error = IllegalStateException("Unrecoverable test failure")
      failDrain(controller, renderer, error)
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
      }
      try {
        failDrain(controller, renderer)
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
  fun teardown_from_another_thread_skips_an_update_queued_ahead_of_it() {
    withController { controller, renderer ->
      val updateQueued = CountDownLatch(1)
      val release = CountDownLatch(1)
      // Hold the render thread so the surface update waits ahead of the teardown.
      assertTrue(
        controller.enqueueRenderer {
          controller.requestFrame()
          updateQueued.countDown()
          release.await(10, TimeUnit.SECONDS)
        },
      )
      assertTrue(updateQueued.await(10, TimeUnit.SECONDS))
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
        assertEquals(0, renderer.updates)
        assertEquals(0, renderer.losses)
        assertEquals(1, renderer.targetLosses, "A lost surface must keep the renderer's session")
        assertEquals(0, renderer.failures.size)
      }
    }
  }

  private fun assertRecoveryLimit(recreateSurface: Boolean = false) {
    withController { controller, renderer ->
      repeat(4) { attempt ->
        failDrain(controller, renderer)
        controller.onRenderThread {
          assertEquals(if (attempt == 3) 1 else 0, renderer.failures.size)
          // A new surface keeps the session, so only recovery attaches the renderer again.
          assertEquals(1 + minOf(attempt + 1, 3), renderer.attachments)
        }
        if (recreateSurface && attempt < 3) {
          controller.onRenderThread { controller.surfaceDestroyed() }
          renderer.attachSurface(controller)
          renderer.awaitUpdateOrFailure()
        }
      }
      val updates = controller.onRenderThread { renderer.updates }
      val attachments = controller.onRenderThread { renderer.attachments }
      controller.onRenderThread { controller.surfaceDestroyed() }
      renderer.attachSurface(controller)
      controller.surfaceChanged(16, 16, 1.0)
      controller.setActive(false)
      controller.setActive(true)
      controller.onRenderThread { controller.requestFrame() }
      controller.onRenderThread {
        assertEquals(updates, renderer.updates)
        assertEquals(attachments, renderer.attachments)
        assertEquals(1, renderer.failures.size)
        assertEquals(1, renderer.closes)
      }
    }
  }

  private fun failDrain(
    controller: AndroidSurfaceController,
    renderer: ScriptedRenderer,
    error: Throwable = RecoverableFrameException("Test drain failure", null),
  ) {
    val wake = controller.frameWake { throw error }
    checkNotNull(wake.callback).invoke()
    renderer.awaitUpdateOrFailure()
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
        renderer.awaitUpdateOrFailure()
        controller.onRenderThread {
          assertEquals(0, renderer.failures.size, "Surface initialization failed")
          renderer.updates = 0
        }
        action(controller, renderer)
      } finally {
        controller.close()
      }
    }
  }

  private class ScriptedRenderer(private val reader: ImageReader) : MapRenderer {
    override val backend = MapRenderBackend.OpenGl
    var lossError: Throwable? = null
    var losses = 0
    var targetLosses = 0
    var alwaysFail = false
    var updates = 0
    var attachments = 0
    var closes = 0
    val failures = mutableListOf<Throwable>()
    val completed = LinkedBlockingQueue<Unit>()

    fun awaitUpdateOrFailure() {
      assertNotNull(completed.poll(10, TimeUnit.SECONDS), "No surface update or terminal failure")
    }

    fun attachSurface(controller: AndroidSurfaceController) {
      controller.surfaceCreated(reader.surface, 32, 32, 1.0)
    }

    override fun onSurfaceAvailable(session: MapHostSession) {
      attachments++
    }

    override fun onSurfaceLost(session: MapHostSession) {
      losses++
      lossError?.let { throw it }
    }

    override fun onTargetLost(session: MapHostSession) {
      targetLosses++
    }

    override fun updateSurface(host: MapHostSession, target: MapRenderTarget) {
      updates++
      if (alwaysFail) throw RecoverableFrameException("Test surface failure", null)
      completed.add(Unit)
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult = error("A direct surface must not request a Kotlin frame")

    override fun close() {
      closes++
    }
  }
}
