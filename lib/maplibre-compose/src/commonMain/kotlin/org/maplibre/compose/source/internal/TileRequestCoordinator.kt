package org.maplibre.compose.source.internal

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.map.internal.EngineBackgroundDispatcher
import org.maplibre.compose.source.TileCoordinate
import org.maplibre.nativeffi.CanonicalTileId

/**
 * Runs cancellable tile loads for one custom source of one loaded style, until [close].
 *
 * Each [fetch] carries the engine's request [R] for one tile, which the coordinator owns from then
 * on: it passes the request to [answer] with the load's result, or to [abandon] when the engine
 * cancels the tile, a newer fetch of the tile replaces it, or the coordinator closes.
 */
internal class TileRequestCoordinator<R, T>(
  name: String,
  private val load: suspend (TileCoordinate) -> T,
  /** Called on a worker with the request and its load's result, once per answered request. */
  private val answer: (R, TileCoordinate, Result<T>) -> Unit,
  /** Called with a request that will get no answer. */
  private val abandon: (R) -> Unit,
) : AutoCloseable {
  private class Pending<R>(val token: Long, val request: R, val job: Job)

  /** On the IO dispatcher, because tile providers may block. */
  private val scope =
    CoroutineScope(SupervisorJob() + EngineBackgroundDispatcher + CoroutineName(name))
  private val lock = reentrantLock()
  private var closed = false
  private var nextToken = 0L
  private val pending = mutableMapOf<CanonicalTileId, Pending<R>>()

  fun fetch(tileId: CanonicalTileId, request: R) {
    val coordinate = tileId.toTileCoordinate()
    var previous: Pending<R>? = null
    val job = lock.withLock {
      if (closed) null
      else {
        val token = ++nextToken
        val launched =
          scope.launch(start = CoroutineStart.LAZY) {
            val result: Result<T> =
              try {
                Result.success(load(coordinate))
              } catch (error: CancellationException) {
                // A cancelled job means this coordinator ended the request. The provider's own
                // cancellation, such as a timeout, leaves the job active and fails the tile.
                if (!isActive) throw error
                Result.failure(error)
              } catch (error: Throwable) {
                rethrowIfFatal(error)
                Result.failure(error)
              }
            if (take(tileId, token)) answer(request, coordinate, result)
          }
        previous = pending.put(tileId, Pending(token, request, launched))
        launched
      }
    }
    if (job == null) return abandon(request)
    previous?.let(::end)
    job.start()
  }

  fun cancel(tileId: CanonicalTileId) {
    lock.withLock { pending.remove(tileId) }?.let(::end)
  }

  val isClosed: Boolean
    get() = lock.withLock { closed }

  private val closeActions = mutableListOf<() -> Unit>()

  /** Runs [action] when the coordinator closes, or now if it has. */
  fun onClose(action: () -> Unit) {
    val runNow = lock.withLock { closed.also { if (!it) closeActions += action } }
    if (runNow) action()
  }

  /** Cancels every load, abandons its request, and abandons the requests of later fetches. */
  override fun close() {
    val (ended, actions) =
      lock.withLock {
        if (closed) return
        closed = true
        (pending.values.toList() to closeActions.toList()).also {
          pending.clear()
          closeActions.clear()
        }
      }
    scope.cancel()
    actions.forEach { it() }
    ended.forEach { abandon(it.request) }
  }

  private fun end(ended: Pending<R>) {
    ended.job.cancel()
    abandon(ended.request)
  }

  /** Takes the request for [tileId] if it is still the one [token] names. */
  private fun take(tileId: CanonicalTileId, token: Long): Boolean = lock.withLock {
    if (pending[tileId]?.token != token) {
      false
    } else {
      pending.remove(tileId)
      true
    }
  }
}

internal fun CanonicalTileId.toTileCoordinate(): TileCoordinate =
  TileCoordinate(zoomLevel = z.toInt(), x = x.toLong(), y = y.toLong())

internal fun TileCoordinate.toCanonicalTileId(): CanonicalTileId =
  CanonicalTileId(z = zoomLevel.toUInt(), x = x.toUInt(), y = y.toUInt())
