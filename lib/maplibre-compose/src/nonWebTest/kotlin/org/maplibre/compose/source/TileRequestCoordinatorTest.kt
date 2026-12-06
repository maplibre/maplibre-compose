@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.source

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.maplibre.compose.map.internal.TestLatch
import org.maplibre.compose.source.internal.TileRequestCoordinator
import org.maplibre.compose.testing.RecordingList
import org.maplibre.nativeffi.CanonicalTileId

class TileRequestCoordinatorTest {

  @Test
  fun different_tiles_load_concurrently() = runCoordinatorTest {
    val started = RecordingList<TileCoordinate>()
    val bothStarted = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val coordinator = coordinator {
      started += it
      if (started.size == 2) bothStarted.complete(Unit)
      release.await()
    }

    coordinator.fetch(CanonicalTileId(z = 1u, x = 0u, y = 0u), Request())
    coordinator.fetch(CanonicalTileId(z = 1u, x = 1u, y = 0u), Request())

    withTimeout(5.seconds) { bothStarted.await() }
    assertEquals(setOf(TileCoordinate(1, 0, 0), TileCoordinate(1, 1, 0)), started.toSet())
    release.complete(Unit)
    coordinator.close()
  }

  @Test
  fun blocking_loads_leave_default_dispatcher_work_running() = runCoordinatorTest {
    // More than a pool sized to the CPU count, such as Dispatchers.Default, runs at once.
    val loads = 32
    val started = AtomicInt(0)
    val allStarted = CompletableDeferred<Unit>()
    val release = TestLatch(1)
    val coordinator = coordinator {
      if (started.incrementAndFetch() == loads) allStarted.complete(Unit)
      // Blocks its thread, as a provider's blocking read would.
      release.await(10_000)
    }
    try {
      repeat(loads) {
        coordinator.fetch(CanonicalTileId(z = 6u, x = it.toUInt(), y = 0u), Request())
      }
      withTimeout(5.seconds) { allStarted.await() }
      val defaultWork = CompletableDeferred<Unit>()
      CoroutineScope(Dispatchers.Default).launch { defaultWork.complete(Unit) }
      withTimeout(5.seconds) { defaultWork.await() }
    } finally {
      release.countDown()
      coordinator.close()
    }
  }

  @Test
  fun a_duplicate_request_cancels_and_abandons_the_older_one() = runCoordinatorTest {
    val invocations = RecordingList<TileCoordinate>()
    val firstStarted = CompletableDeferred<Unit>()
    val firstCancelled = CompletableDeferred<Unit>()
    val coordinator = coordinator { tile ->
      invocations += tile
      if (invocations.size == 1) {
        firstStarted.complete(Unit)
        try {
          awaitCancellation()
        } finally {
          firstCancelled.complete(Unit)
        }
      }
    }
    val tile = CanonicalTileId(z = 0u, x = 0u, y = 0u)
    val first = Request()
    val second = Request()

    coordinator.fetch(tile, first)
    withTimeout(5.seconds) { firstStarted.await() }
    coordinator.fetch(tile, second)

    withTimeout(5.seconds) {
      firstCancelled.await()
      second.answered.await()
    }
    assertEquals(2, invocations.size)
    assertTrue(first.abandoned.isCompleted, "the replaced request is abandoned")
    assertTrue(!first.answered.isCompleted, "the replaced request is not answered")
    coordinator.close()
  }

  @Test
  fun a_cancelled_tile_abandons_its_request() = runCoordinatorTest {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    val coordinator = coordinator {
      started.complete(Unit)
      try {
        awaitCancellation()
      } finally {
        cancelled.complete(Unit)
      }
    }
    val tile = CanonicalTileId(z = 0u, x = 0u, y = 0u)
    val request = Request()

    coordinator.fetch(tile, request)
    withTimeout(5.seconds) { started.await() }
    coordinator.cancel(tile)

    withTimeout(5.seconds) {
      cancelled.await()
      request.abandoned.await()
    }
    assertTrue(!request.answered.isCompleted)
    coordinator.close()
  }

  @Test
  fun close_abandons_every_request_and_every_later_fetch() = runCoordinatorTest {
    val starts = RecordingList<TileCoordinate>()
    val firstStarted = CompletableDeferred<Unit>()
    val firstCancelled = CompletableDeferred<Unit>()
    val coordinator = coordinator { tile ->
      starts += tile
      firstStarted.complete(Unit)
      try {
        awaitCancellation()
      } finally {
        firstCancelled.complete(Unit)
      }
    }
    val first = Request()
    val later = Request()
    var closeActions = 0
    coordinator.onClose { closeActions++ }
    coordinator.fetch(CanonicalTileId(z = 0u, x = 0u, y = 0u), first)
    withTimeout(5.seconds) { firstStarted.await() }

    coordinator.close()
    withTimeout(5.seconds) { firstCancelled.await() }
    coordinator.fetch(CanonicalTileId(z = 0u, x = 0u, y = 0u), later)

    assertEquals(1, starts.size, "a closed coordinator must not load")
    assertTrue(first.abandoned.isCompleted && later.abandoned.isCompleted)
    assertTrue(!first.answered.isCompleted && !later.answered.isCompleted)
    assertEquals(1, closeActions)
  }

  @Test
  fun provider_failure_answers_its_tile_and_leaves_other_requests() = runCoordinatorTest {
    val coordinator = coordinator { tile -> if (tile.x == 0L) error("fixture failure") }
    val failing = Request()
    val succeeding = Request()

    coordinator.fetch(CanonicalTileId(z = 1u, x = 0u, y = 0u), failing)
    coordinator.fetch(CanonicalTileId(z = 1u, x = 1u, y = 0u), succeeding)

    withTimeout(5.seconds) {
      assertEquals("fixture failure", failing.answered.await().exceptionOrNull()?.message)
      assertTrue(succeeding.answered.await().isSuccess)
    }
    coordinator.close()
  }

  @Test
  fun a_provider_timeout_answers_the_tile() = runCoordinatorTest {
    val coordinator = coordinator { withTimeout(1.milliseconds) { awaitCancellation() } }
    val request = Request()

    coordinator.fetch(CanonicalTileId(z = 0u, x = 0u, y = 0u), request)

    withTimeout(5.seconds) { assertTrue(request.answered.await().isFailure) }
    coordinator.close()
  }

  private class Request {
    val answered = CompletableDeferred<Result<Unit>>()
    val abandoned = CompletableDeferred<Unit>()
  }

  private fun coordinator(
    load: suspend (TileCoordinate) -> Unit,
  ): TileRequestCoordinator<Request, Unit> =
    TileRequestCoordinator(
      name = "coordinator-test",
      load = load,
      answer = { request, _, result -> check(request.answered.complete(result)) },
      abandon = { check(it.abandoned.complete(Unit)) },
    )

  private fun runCoordinatorTest(action: suspend () -> Unit) = runTest {
    withContext(Dispatchers.Default) { action() }
  }
}
