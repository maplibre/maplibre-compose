package org.maplibre.compose.map

import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.RecordingStyleBinding

class MainThreadGuardTest {
  @Test
  fun a_background_created_runtime_can_present_before_its_main_dispatcher_queue_runs() = runTest {
    // Nothing drains this main's queue, so the guard's queued pin has not run yet.
    val main = TestMainDispatcher()
    val runtime = withContext(Dispatchers.Default) { mapRuntimeForTest(mainDispatcher = main) }
    val state = runtime.createMapState(BaseStyle.Demo)
    val owner = MapPresentationOwnerToken()

    try {
      // Composition can reach this check in the current main-thread turn, ahead of queued work.
      assertFalse(state.lifecycle.isPresentedByOtherOwner(owner))
      state.reservePresentation(owner)
      state.setCameraPosition(CameraPosition(zoom = 2.0))
      assertEquals(2.0, state.cameraPosition.zoom)
    } finally {
      state.close()
      runtime.close()
    }
  }

  @Test
  fun a_background_first_access_cannot_claim_the_main_thread() = runTest {
    val main = testMainDispatcher()
    val (guard, failure) =
      withContext(Dispatchers.Default) {
        val guard = MainThreadGuard(main)
        guard to runCatching { guard.requireMain() }.exceptionOrNull()
      }

    assertIs<IllegalStateException>(failure)
    guard.requireMain()

    val laterFailure =
      withContext(Dispatchers.Default) { runCatching { guard.requireMain() }.exceptionOrNull() }
    assertIs<IllegalStateException>(laterFailure)
  }

  @Test
  fun map_state_rejects_a_mutation_from_another_thread() = runTest {
    val runtime = mapRuntimeForTest(mainDispatcher = TestMainDispatcher())
    val state = runtime.createMapState(BaseStyle.Demo)
    state.setCameraPosition(CameraPosition(zoom = 2.0))

    val failure =
      withContext(Dispatchers.Default) {
        runCatching { state.setCameraPosition(CameraPosition(zoom = 3.0)) }.exceptionOrNull()
      }

    val error = assertIs<IllegalStateException>(failure)
    assertTrue(error.message.orEmpty().contains("main thread"))
    state.close()
    runtime.close()
  }

  @Test
  fun a_style_handle_operation_from_another_thread_is_rejected_before_it_runs() = runTest {
    val runtime = mapRuntimeForTest(mainDispatcher = TestMainDispatcher())
    val state = runtime.createMapState(BaseStyle.Demo)
    val adapter = PresentationTestAdapter()
    state.publishPresentation(state.reservePresentation(), adapter)
    val binding = RecordingStyleBinding()
    assertTrue(state.styleAuthority.updateLoadedStyle(adapter, binding))

    var ran = false
    val failure =
      withContext(Dispatchers.Default) {
        runCatching {
          state.styleAuthority.requireOpen()
          ran = true
        }
          .exceptionOrNull()
      }

    val error = assertIs<IllegalStateException>(failure)
    assertTrue(error.message.orEmpty().contains("main thread"))
    assertFalse(ran)
    state.close()
    runtime.close()
  }

  @Test
  fun a_platform_main_dispatcher_still_counts_as_main_after_its_thread_is_replaced() {
    val main = ReplaceableMainDispatcher()
    val guard = MainThreadGuard(main)

    // AWT replaces an idle event dispatch thread; the next main-thread turn runs on a new one.
    main.runOnNewMainThread { guard.requireMain() }
    main.runOnNewMainThread { guard.requireMain() }

    assertIs<IllegalStateException>(runCatching { guard.requireMain() }.exceptionOrNull())
  }
}

/** A main dispatcher whose thread, like AWT's event dispatch thread, can be replaced. */
private class ReplaceableMainDispatcher : MainCoroutineDispatcher() {
  @Volatile private var mainThread: Thread? = null

  override val immediate: MainCoroutineDispatcher
    get() = this

  override fun isDispatchNeeded(context: CoroutineContext): Boolean =
    Thread.currentThread() !== mainThread

  override fun dispatch(context: CoroutineContext, block: Runnable) = runOnNewMainThread {
    block.run()
  }

  fun runOnNewMainThread(block: () -> Unit) {
    var failure: Throwable? = null
    val thread = Thread {
      mainThread = Thread.currentThread()
      failure = runCatching(block).exceptionOrNull()
    }
    thread.start()
    thread.join()
    failure?.let { throw it }
  }
}
