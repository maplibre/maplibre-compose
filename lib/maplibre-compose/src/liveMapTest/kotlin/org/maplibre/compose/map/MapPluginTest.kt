package org.maplibre.compose.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.map.internal.EmptyMapSessionCallbacks
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.withTestMapRuntime
import org.maplibre.nativeffi.RegistryBuilderHandle

class MapPluginTest {

  @Test
  fun configured_plugins_run_during_runtime_initialization(): MapTestResult = runMapTest {
    val calls = mutableListOf<String>()
    val first = MapPlugin { calls += "first" }
    val second = MapPlugin { calls += "second" }
    withTestMapRuntime(plugins = listOf(first, second)) { runtime ->
      val snapshotter = runtime.createSnapshotter(backgroundStyle("#0000ff"))
      try {
        val bitmap = snapshotter.capture(DpSize(64.dp, 64.dp))
        assertEquals(64, bitmap.width)
        assertEquals(64, bitmap.height)
      } finally {
        withContext(NonCancellable) {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }
      assertEquals(listOf("first", "second"), calls)
    }
  }

  @Test
  fun reusable_plugin_shares_one_registry_across_runtimes_while_lambdas_do_not(): MapTestResult =
    runMapTest {
      var reusableInstalls = 0
      val reusable =
        object : MapPlugin {
          override val isReusable: Boolean
            get() = true

          @DelicateMaplibreComposeApi
          override suspend fun install(builder: RegistryBuilderHandle) {
            reusableInstalls++
          }
        }
      repeat(2) {
        withTestMapRuntime(plugins = listOf(reusable)) { runtime ->
          val snapshotter = runtime.createSnapshotter(backgroundStyle("#0000ff"))
          try {
            snapshotter.capture(DpSize(32.dp, 32.dp))
          } finally {
            withContext(NonCancellable) {
              snapshotter.close()
              snapshotter.awaitClosed()
            }
          }
        }
      }
      assertEquals(1, reusableInstalls)

      var lambdaInstalls = 0
      val nonReusable = MapPlugin { lambdaInstalls++ }
      repeat(2) {
        withTestMapRuntime(plugins = listOf(nonReusable)) { runtime ->
          val snapshotter = runtime.createSnapshotter(backgroundStyle("#0000ff"))
          try {
            snapshotter.capture(DpSize(32.dp, 32.dp))
          } finally {
            withContext(NonCancellable) {
              snapshotter.close()
              snapshotter.awaitClosed()
            }
          }
        }
      }
      assertEquals(2, lambdaInstalls)
    }

  @Test
  fun failing_plugin_preserves_install_exception_for_callers(): MapTestResult = runMapTest {
    val failing = MapPlugin { throw IllegalStateException("plugin boom") }
    withTestMapRuntime(plugins = listOf(failing)) { runtime ->
      val snapshotter = runtime.createSnapshotter(backgroundStyle("#0000ff"))
      try {
        val error =
          assertFailsWith<MapSnapshotException> {
            snapshotter.capture(DpSize(32.dp, 32.dp))
          }
        val cause =
          generateSequence(error.cause) { it.cause }
            .firstOrNull { it is IllegalStateException && it.message == "plugin boom" }
        assertTrue(
          cause != null,
          "Expected IllegalStateException(\"plugin boom\") in cause chain of $error",
        )
      } finally {
        withContext(NonCancellable) {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      }

      // Calls made after startup failure has closed the runtime also preserve the cause.
      runtime.awaitClosed()
      val postFailureSnapshotter =
        assertFailsWith<IllegalStateException> {
          runtime.createSnapshotter(backgroundStyle("#0000ff"))
        }
      assertTrue(
        generateSequence(postFailureSnapshotter.cause) { it.cause }
          .any { it is IllegalStateException && it.message == "plugin boom" },
        "Expected plugin failure cause on post-failure createSnapshotter, got $postFailureSnapshotter",
      )
      val postFailureMap =
        assertFailsWith<IllegalStateException> {
          runtime.createMapState(backgroundStyle("#0000ff"))
        }
      assertTrue(
        generateSequence(postFailureMap.cause) { it.cause }
          .any { it is IllegalStateException && it.message == "plugin boom" },
        "Expected plugin failure cause on post-failure createMapState, got $postFailureMap",
      )
    }
  }

  @Test
  fun closing_runtime_cancels_suspended_plugin_install(): MapTestResult = runMapTest {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    val hanging = MapPlugin {
      started.complete(Unit)
      try {
        awaitCancellation()
      } catch (error: CancellationException) {
        cancelled.complete(Unit)
        throw error
      }
    }
    withTestMapRuntime(plugins = listOf(hanging)) { runtime ->
      withTimeout(10.seconds) {
        started.await()
        runtime.close()
        runtime.awaitClosed()
        cancelled.await()
      }
    }
  }

  @Test
  fun closing_runtime_with_attaching_map_cancels_suspended_plugin_install(): MapTestResult =
    runMapTest {
      val started = CompletableDeferred<Unit>()
      val cancelled = CompletableDeferred<Unit>()
      val hanging = MapPlugin {
        started.complete(Unit)
        try {
          awaitCancellation()
        } catch (error: CancellationException) {
          cancelled.complete(Unit)
          throw error
        }
      }
      withTestMapRuntime(plugins = listOf(hanging)) { runtime ->
        withTimeout(10.seconds) {
          started.await()
          val mapState =
            withContext(runtime.mainDispatcher) {
              runtime.createMapState(backgroundStyle("#0000ff"))
            }
          val session =
            withContext(runtime.mainDispatcher) {
              mapState.lifecycle.session {
                MapSession(
                  lifecycleAuthority = mapState.lifecycle,
                  callbacks = EmptyMapSessionCallbacks,
                  renderBackend = MapRenderBackend.entries.first(),
                  layoutDirection = LayoutDirection.Ltr,
                  owner = runtime.engineRuntime,
                )
              }
            }
          val attachResult =
            async(runtime.mainDispatcher) { runCatching { session.attachPresentation() } }
          withContext(runtime.mainDispatcher) {
            yield()
            yield()
          }
          runtime.close()
          runtime.awaitClosed()
          cancelled.await()
          assertTrue(attachResult.await().exceptionOrNull() is CancellationException)
        }
      }
    }

  @Test
  fun closing_attaching_map_does_not_wait_for_suspended_plugin_install(): MapTestResult =
    runMapTest {
      val started = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val hanging = MapPlugin {
        started.complete(Unit)
        release.await()
      }
      withTestMapRuntime(plugins = listOf(hanging)) { runtime ->
        try {
          withTimeout(10.seconds) {
            started.await()
            val mapState =
              withContext(runtime.mainDispatcher) {
                runtime.createMapState(backgroundStyle("#0000ff"))
              }
            val session =
              withContext(runtime.mainDispatcher) {
                mapState.lifecycle.session {
                  MapSession(
                    lifecycleAuthority = mapState.lifecycle,
                    callbacks = EmptyMapSessionCallbacks,
                    renderBackend = MapRenderBackend.entries.first(),
                    layoutDirection = LayoutDirection.Ltr,
                    owner = runtime.engineRuntime,
                  )
                }
              }
            val attachResult =
              async(runtime.mainDispatcher) { runCatching { session.attachPresentation() } }
            withContext(runtime.mainDispatcher) {
              yield()
              yield()
              mapState.close()
            }
            mapState.awaitClosed()
            assertTrue(attachResult.await().exceptionOrNull() is CancellationException)
          }
        } finally {
          release.complete(Unit)
        }
      }
    }

  @Test
  fun runtime_options_preserve_plugins_in_order() {
    val first = MapPlugin {}
    val second = MapPlugin {}
    val options = MapRuntimeOptions {
      plugins += first
      plugins += second
    }
    assertEquals(listOf(first, second), options.plugins)
    assertTrue(MapRuntimeOptions {}.plugins.isEmpty())
  }
}
