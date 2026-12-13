package org.maplibre.compose.style.internal

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.spatialk.geojson.toJson

/**
 * Orders the data submissions of one GeoJSON source installation.
 *
 * All public methods run on [mainDispatcher]. Features serialize to JSON on [workerDispatcher],
 * conflating pending updates so only the latest Features serialize and superseded results are
 * dropped. JSON text and URLs go to [install] immediately.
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
  private var latest: Request? = null
  private var pendingFeatures: Pair<Request, GeoJsonData.Features>? = null
  private var serializer: Job? = null
  @Volatile private var closed = false

  val isClosed: Boolean
    get() = closed

  /** Called on main, in submission order. */
  fun submit(data: GeoJsonData) {
    check(!closed) { "GeoJSON source installation is closed" }
    val request = Request()
    val previous = latest
    previous?.superseded = true
    latest = request
    try {
      if (data is GeoJsonData.Features) {
        pendingFeatures = request to data
        if (serializer?.isActive != true) {
          val job = scope.launch(start = CoroutineStart.LAZY) { drainPendingFeatures() }
          serializer = job
          job.start()
        }
      } else {
        pendingFeatures = null
        installNow(request, data)
      }
    } finally {
      previous?.completion?.complete(Result.success(Unit))
    }
  }

  private suspend fun drainPendingFeatures() {
    try {
      while (!closed) {
        val (request, data) = pendingFeatures ?: break
        pendingFeatures = null
        val serialized =
          withContext(workerDispatcher) {
            if (closed || request.superseded) return@withContext null
            try {
              Result.success(serialize(data))
            } catch (error: Throwable) {
              if (error !is CancellationException) rethrowIfFatal(error)
              Result.failure(error)
            }
          } ?: continue
        val error = serialized.exceptionOrNull()
        if (error is CancellationException) throw error
        if (error != null) {
          if (!request.superseded) reportFailure(error, !closed && latest === request)
          request.completion.complete(Result.failure(error))
          continue
        }
        if (!closed && latest === request) {
          installNow(request, GeoJsonData.JsonString(serialized.getOrThrow()))
        }
      }
    } catch (error: Throwable) {
      if (!closed) {
        closed = true
        pendingFeatures = null
        latest?.completion?.complete(Result.failure(error))
      }
      throw error
    }
  }

  /** Main only. Completes [request] with the outcome of installing [data]. */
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
          if (!request.superseded) reportFailure(error, !closed && latest === request)
          Result.failure(error)
        }
      request.completion.complete(result)
    }
  }

  /** Snapshot capture waits for the latest submission and receives its failure. */
  suspend fun awaitLatest() {
    while (true) {
      val request = latest ?: return
      val result = request.completion.await()
      if (latest === request) {
        result.getOrThrow()
        return
      }
    }
  }

  override fun close() {
    closed = true
    pendingFeatures = null
    serializer?.cancel()
    latest?.completion?.complete(Result.success(Unit))
    latest = null
  }
}
