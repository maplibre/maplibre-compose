package org.maplibre.compose.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.withTestMapRuntime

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
