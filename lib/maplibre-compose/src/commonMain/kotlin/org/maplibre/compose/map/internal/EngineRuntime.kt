@file:OptIn(
  org.maplibre.compose.ExperimentalMaplibreComposeApi::class,
  kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.internal.throwCleanupFailures
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.network.internal.EngineResourceProvider
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.network.internal.installRequestInterceptor
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.ResourceProvider
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventHandler
import org.maplibre.nativeffi.RuntimeEventSourceType
import org.maplibre.nativeffi.RuntimeHandle

/**
 * One native runtime whose events and map callbacks run on main, together with its resource
 * provider. Provider-owned request handles remain valid until the provider releases them, even if a
 * slow read outlasts the runtime.
 */
internal class EngineRuntime(
  options: EngineRuntimeOptions,
  private val resourceConfig: MapResourceConfig =
    MapResourceConfig(options.requestInterceptor, options.resourceProvider),
) {
  /** Resolved once on construction so working-directory changes cannot drift the cache path. */
  val options: EngineRuntimeOptions =
    options.copy(cacheFile = normalizeCacheFile(options.cacheFile))

  /** A map's event handler, running synchronously on main. */
  interface MapChild {
    fun onEvent(event: RuntimeEvent)
  }

  val mainDispatcher = options.mainDispatcher ?: Dispatchers.Main
  private val scope =
    CoroutineScope(SupervisorJob() + mainDispatcher + CoroutineName("maplibre-compose-runtime"))

  // Not cancelled at close: awaitClosed waits for it before releasing the runtime.
  private val acceptedWork = SupervisorJob()

  /**
   * Runs work that native has accepted, such as offline pack bookkeeping, which must finish before
   * the runtime is released. [awaitClosed] waits for it.
   */
  val acceptedWorkScope: CoroutineScope = CoroutineScope(acceptedWork + mainDispatcher)
  private val lock = reentrantLock()
  private val maps = mutableMapOf<ULong, MapChild>()
  @Volatile private var singleMap: SingleMap? = null
  private var closed = false
  private var openingCancelled = false
  private val opened = CompletableDeferred<Opened>()
  private var opening: Job? = null

  var onFailure: (Throwable) -> Unit = {}

  /** Receives runtime events that no map raised, on main. */
  var onRuntimeEvent: (RuntimeEvent) -> Unit = {}

  /** Posts native callbacks and graphics notifications without running them inline. */
  fun postToMain(action: () -> Unit) {
    mainDispatcher.dispatch(EmptyCoroutineContext, Runnable { if (!closed) action() })
  }

  /**
   * Posts [action] to main even after close. It may only complete Kotlin state, such as a waiter
   * that must not be left suspended.
   */
  fun completeOnMain(action: () -> Unit) {
    mainDispatcher.dispatch(EmptyCoroutineContext, Runnable(action))
  }

  /**
   * [completion]'s outcome, completed on main after the events native raised before it and before
   * later ones. Its completion handlers run on main at that point. [completion] itself completes on
   * a native thread, so main can see it before those events.
   */
  fun <T> inEventOrder(completion: Completion<T>): Deferred<T> {
    val ordered = CompletableDeferred<T>()
    val result = completion.asDeferred()
    // The binding completes [completion] inside native's completion callback, which runs after the
    // event callbacks that posted the command's events, so this post follows theirs.
    result.invokeOnCompletion { error ->
      completeOnMain {
        if (error != null) ordered.completeExceptionally(error)
        else ordered.complete(result.getCompleted())
      }
    }
    return ordered
  }

  /** Starts suspending work from an event handler. */
  fun launchOnMain(action: suspend () -> Unit) = scope.launch { action() }

  @Volatile
  var failure: Throwable? = null
    private set

  /** Opens the native runtime off the calling thread and delivers its events on main. */
  fun start() {
    val job =
      scope.launch(EngineBackgroundDispatcher) {
        val native =
          try {
            open()
          } catch (error: Throwable) {
            if (error is CancellationException && lock.withLock { closed || openingCancelled }) {
              return@launch
            }
            withContext(NonCancellable + mainDispatcher) {
              opened.completeExceptionally(error)
              fail(error)
            }
            return@launch
          }
        withContext(NonCancellable + mainDispatcher) {
          if (!opened.complete(native)) {
            // Closed while opening: nothing else will release it.
            val _ = runCatching { native.close() }
          }
        }
      }
    val cancelNow = lock.withLock {
      opening = job
      closed || openingCancelled
    }
    if (cancelNow) {
      job.cancel(CancellationException("The map runtime closed before it opened"))
    }
  }

  /**
   * Creates the native runtime and everything that hangs off it, or throws having released whatever
   * it got as far as.
   */
  private suspend fun open(): Opened {
    val runtime =
      createEngineRuntimeHandle(
        options.cacheFile,
        options.userAgent,
        options.plugins,
        options.experimentalStyle,
      )
    val provider =
      try {
        runtime
          .setEventHandler(
            RuntimeEventHandler { batch ->
              postToMain {
                for (i in batch.indices) dispatch(batch[i])
              }
            },
          )
          .await()
        options.resourceProviderFactory(resourceConfig)
      } catch (error: Throwable) {
        withContext(NonCancellable) {
          runCatching { runtime.release().await() }.exceptionOrNull()?.let(error::addSuppressed)
        }
        throw error
      }
    val native = Opened(runtime, provider)
    return try {
      // Installed with the runtime rather than with the map. Runtime work runs in submission
      // order, so nothing can request a resource before the provider that serves it exists.
      runtime.discarding.setResourceProvider(ResourceProvider(callback = provider::handle))
      runtime.installRequestInterceptor(resourceConfig)
      MapLog.i { "Created the MapLibre runtime" }
      native
    } catch (error: Throwable) {
      runCatching { native.close() }.exceptionOrNull()?.let(error::addSuppressed)
      throw error
    }
  }

  /** The native runtime, once it has opened. */
  suspend fun awaitRuntime(): RuntimeHandle = opened.await().runtime

  /** Routes events from [map] to [child] until [unregister]. */
  fun register(map: MapHandle, child: MapChild): Boolean = lock.withLock {
    if (closed) return@withLock false
    maps[map.id] = child
    updateSingleMap()
    true
  }

  fun unregister(map: MapHandle) {
    val source = map.id
    lock.withLock {
      maps.remove(source)
      updateSingleMap()
    }
  }

  private fun updateSingleMap() {
    singleMap =
      if (maps.size == 1) {
        val entry = maps.entries.single()
        SingleMap(entry.key, entry.value)
      } else {
        null
      }
  }

  private fun lookupMap(source: ULong): MapChild? {
    val single = singleMap
    if (single != null) return if (single.source == source) single.child else null
    return lock.withLock { maps[source] }
  }

  private fun dispatch(event: RuntimeEvent) {
    try {
      if (event.sourceType == RuntimeEventSourceType.MAP) {
        lookupMap(event.source)?.onEvent(event)
      } else {
        onRuntimeEvent(event)
      }
    } catch (error: Throwable) {
      if (error is CancellationException) throw error
      MapLog.e(error) { "Failed to handle MapLibre event ${event.type}" }
    }
  }

  private class SingleMap(val source: ULong, val child: MapChild)

  private fun fail(error: Throwable) {
    failure = error
    MapLog.e(error) { "The MapLibre runtime failed" }
    val _ = runCatching { onFailure(error) }
  }

  /**
   * Cancels startup if the runtime has not opened yet, without shutting down event delivery for
   * children that are still closing.
   */
  fun cancelOpening() {
    val openingJob = lock.withLock {
      openingCancelled = true
      opening
    }
    val reason = CancellationException("The map runtime closed before it opened")
    opened.cancel(reason)
    openingJob?.cancel(reason)
  }

  /** Refuses new maps. Returns at once; see [awaitClosed]. */
  fun close() {
    lock.withLock { closed = true }
    cancelOpening()
  }

  /** Releases the runtime after its maps. Throws what cleanup reported. */
  suspend fun awaitClosed() =
    withContext(NonCancellable + mainDispatcher) {
      opening?.join()
      val native =
        try {
          opened.await()
        } catch (_: Throwable) {
          null
        }
      acceptedWork.complete()
      acceptedWork.join()
      scope.cancel()
      val failures = mutableListOf<Throwable>()
      if (native != null) runCatching { native.close() }.exceptionOrNull()?.let(failures::add)
      failures.throwCleanupFailures()
    }

  /** The opened native runtime with the resource provider that it uses. */
  private class Opened(
    val runtime: RuntimeHandle,
    private val provider: EngineResourceProvider,
  ) {
    /**
     * Stops the provider accepting reads, then releases the runtime and waits for its native
     * teardown. Request handles held by slower reads safely outlive the runtime and observe
     * cancellation.
     */
    suspend fun close() =
      withContext(NonCancellable) {
        provider.close()
        runtime.release().await()
      }
  }
}
