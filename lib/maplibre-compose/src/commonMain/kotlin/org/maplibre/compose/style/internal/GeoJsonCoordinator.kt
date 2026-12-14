package org.maplibre.compose.style.internal

import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.spatialk.geojson.toJson

/**
 * Orders the data submissions of one GeoJSON source installation.
 *
 * All public methods run on [mainDispatcher]. Features serialize to JSON on [workerDispatcher],
 * conflating pending updates so only the latest Features serialize and superseded results are
 * dropped. JSON text and URLs go to [install] immediately on main. Serialized Features go to
 * [install] from the worker, so a busy main thread doesn't delay them; [install] runs under a lock
 * that [submit], [hold], [resume], and [close] also take, so installs keep submission order, and no
 * worker install starts after [hold] or [close] returns. [reportFailure] runs on main.
 */
internal class GeoJsonCoordinator(
  private val install: (GeoJsonData) -> Deferred<Unit>,
  private val reportFailure: (Throwable, isCurrent: Boolean) -> Unit,
  mainDispatcher: CoroutineDispatcher,
  private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val serialize: (GeoJsonData.Features) -> String = { it.geoJson.toJson() },
) : AutoCloseable {
  private class Request {
    val completion = CompletableDeferred<Result<Unit>>()
    @Volatile var superseded = false
  }

  // Never cancelled at close: native answers every command, and a removed source still reports a
  // rejected update as stale. Only [serializer] is cancelled at close.
  private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
  private val lock = reentrantLock()

  // Guarded by [lock].
  private var latest: Request? = null
  private var pendingFeatures: Pair<Request, GeoJsonData.Features>? = null
  private var draining = false
  private var closed = false
  private var holds = 0
  private var heldInstall: Pair<Request, GeoJsonData.JsonString>? = null

  // Main only.
  private var serializer: Job? = null

  val isClosed: Boolean
    get() = lock.withLock { closed }

  /** Called on main, in submission order. */
  fun submit(data: GeoJsonData) {
    val request = Request()
    var previous: Request? = null
    var startDrain = false
    try {
      lock.withLock {
        check(!closed) { "GeoJSON source installation is closed" }
        previous = latest?.also { it.superseded = true }
        latest = request
        heldInstall = null
        if (data is GeoJsonData.Features) {
          pendingFeatures = request to data
          startDrain = !draining
          draining = true
        } else {
          pendingFeatures = null
          installNow(request, data)
        }
      }
    } finally {
      previous?.completion?.complete(Result.success(Unit))
    }
    if (startDrain) serializer = scope.launch(workerDispatcher) { drainPendingFeatures() }
  }

  /** Worker. Serializes and installs pending Features until none are left. */
  private fun drainPendingFeatures() {
    try {
      while (true) {
        val (request, data) =
          lock.withLock {
            val next = pendingFeatures.takeUnless { closed }
            pendingFeatures = null
            if (next == null) draining = false
            next
          } ?: return
        if (request.superseded) continue
        val json =
          try {
            serialize(data)
          } catch (error: Throwable) {
            if (error is CancellationException) throw error
            rethrowIfFatal(error)
            scope.launch {
              if (!request.superseded) reportFailure(error, isCurrent(request))
              request.completion.complete(Result.failure(error))
            }
            continue
          }
        lock.withLock {
          if (!closed && latest === request) installOrHold(request, GeoJsonData.JsonString(json))
        }
      }
    } catch (error: Throwable) {
      val request = lock.withLock {
        val wasClosed = closed
        closed = true
        draining = false
        pendingFeatures = null
        latest.takeUnless { wasClosed }
      }
      request?.completion?.complete(Result.failure(error))
      throw error
    }
  }

  /**
   * Main only. Keeps serialized Features from the engine until a matching [resume], while the
   * engine removes the source or replaces it with another source that has the same ID. A worker
   * would otherwise install them between commands that main submits in one turn. Data submitted on
   * main still installs at once, in order with main's commands.
   */
  fun hold() {
    lock.withLock { holds++ }
  }

  /** Main only. Ends one [hold], and installs held Features once no hold remains. */
  fun resume() {
    lock.withLock {
      check(holds > 0) { "resume() without hold()" }
      if (--holds > 0) return
      val (request, data) = heldInstall ?: return
      heldInstall = null
      if (!closed && latest === request) installNow(request, data)
    }
  }

  /** Under [lock]. */
  private fun installOrHold(request: Request, data: GeoJsonData.JsonString) {
    if (holds > 0) heldInstall = request to data else installNow(request, data)
  }

  /** Under [lock]. Completes [request] with the outcome of installing [data]. */
  private fun installNow(request: Request, data: GeoJsonData) {
    val outcome =
      try {
        install(data)
      } catch (error: Throwable) {
        request.completion.complete(Result.failure(error))
        throw error
      }
    scope.launch {
      val result =
        try {
          outcome.await()
          Result.success(Unit)
        } catch (error: Throwable) {
          if (error is CancellationException) throw error
          if (!request.superseded) reportFailure(error, isCurrent(request))
          Result.failure(error)
        }
      request.completion.complete(result)
    }
  }

  private fun isCurrent(request: Request): Boolean = lock.withLock {
    !closed && latest === request
  }

  /** Snapshot capture waits for the latest submission and receives its failure. */
  suspend fun awaitLatest() {
    while (true) {
      val request = lock.withLock { latest } ?: return
      val result = request.completion.await()
      if (lock.withLock { latest === request }) {
        result.getOrThrow()
        return
      }
    }
  }

  override fun close() {
    val request = lock.withLock {
      closed = true
      pendingFeatures = null
      heldInstall = null
      latest.also { latest = null }
    }
    serializer?.cancel()
    request?.completion?.complete(Result.success(Unit))
  }
}
