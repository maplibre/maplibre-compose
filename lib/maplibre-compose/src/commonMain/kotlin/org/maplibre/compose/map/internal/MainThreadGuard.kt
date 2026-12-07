@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable

/** Identifies the calling thread. Two calls return equal values only from the same thread. */
internal expect fun currentThreadIdentity(): Any

/**
 * Turns main-thread confinement off. Only the Compose test harnesses and IDE previews use it: they
 * compose on a thread that the platform main dispatcher does not run, so no single thread owns the
 * map. It is not reachable through the public API, which rejects [Dispatchers.Unconfined].
 */
internal object UnconfinedMain : CoroutineDispatcher() {
  override fun isDispatchNeeded(context: CoroutineContext): Boolean = false

  override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
}

/**
 * Confines map state to the thread [dispatcher] runs on.
 *
 * A platform main dispatcher answers for itself: its immediate form needs no dispatch exactly on
 * the main thread, even after the platform replaces that thread, as AWT does with an idle event
 * dispatch thread. Any other dispatcher pins the thread it runs on. The pin comes from the
 * dispatcher itself: at construction or first access when the caller is already on it, otherwise
 * from a dispatched block, so a caller on some other thread can never become the main thread by
 * being first.
 */
internal class MainThreadGuard(private val dispatcher: CoroutineDispatcher) {
  private val unconfined = dispatcher === UnconfinedMain
  private val immediate: CoroutineDispatcher? =
    (dispatcher as? MainCoroutineDispatcher)?.let {
      try {
        it.immediate
      } catch (_: UnsupportedOperationException) {
        null
      }
    }
  private val pins = !unconfined && immediate == null
  private val thread = AtomicReference<Any?>(null)

  init {
    require(dispatcher !== Dispatchers.Unconfined) {
      "Map state needs a main dispatcher that runs on one thread. Dispatchers.Unconfined runs on " +
        "the calling thread instead. Pass the platform's main dispatcher or another " +
        "single-threaded dispatcher."
    }
    when {
      !pins -> Unit
      dispatcher.isDispatchNeeded(EmptyCoroutineContext) ->
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { pin() })
      else -> pin()
    }
  }

  /**
   * Records the calling thread as the main thread. The dispatcher must have verified the caller.
   */
  fun pin() {
    if (!pins) return
    val current = currentThreadIdentity()
    val _ = thread.compareAndSet(null, current)
    check(thread.load() == current) { "The main dispatcher ran on two different threads" }
  }

  /** Fails unless the caller is on the main thread. */
  fun requireMain() {
    if (unconfined) return
    if (immediate != null) {
      check(!immediate.isDispatchNeeded(EmptyCoroutineContext)) { OffMainMessage }
      return
    }
    // Main-thread access can precede the callback queued during background runtime creation.
    if (thread.load() == null && !dispatcher.isDispatchNeeded(EmptyCoroutineContext)) pin()
    val known =
      checkNotNull(thread.load()) {
        "Map state was used before its main dispatcher ran. Let the dispatcher run first."
      }
    check(known == currentThreadIdentity()) { OffMainMessage }
  }
}

private const val OffMainMessage =
  "Map state must be used from the main thread. This call came from another thread."
