@file:OptIn(
  kotlinx.coroutines.DelicateCoroutinesApi::class,
  kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package org.maplibre.compose.location

import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.createMapRuntime

actual typealias LocationMapTestResult = Unit

private val LocationTestMain = newSingleThreadContext("location-test-main")

internal actual fun runLocationMapTest(
  block: suspend CoroutineScope.() -> Unit,
): LocationMapTestResult =
  runTest(timeout = 2.minutes) { withContext(LocationTestMain) { block() } }

internal actual suspend fun withLocationTestRuntime(
  plugins: List<MapPlugin>,
  block: suspend (MapRuntime) -> Unit,
) {
  val cacheDir = Path(SystemTemporaryDirectory, "mlc-loc-test-${Random.nextInt(1, Int.MAX_VALUE)}")
  SystemFileSystem.createDirectories(cacheDir)
  val cacheFile = Path(cacheDir, "cache.db")
  val runtime = createMapRuntime {
    this.cacheFile = cacheFile
    this.mainDispatcher = LocationTestMain
    this.plugins = plugins
  }
  try {
    block(runtime)
  } finally {
    withContext(NonCancellable) {
      try {
        runtime.close()
        runtime.awaitClosed()
      } finally {
        deleteRecursively(cacheDir)
      }
    }
  }
}

private fun deleteRecursively(path: Path) {
  val metadata = SystemFileSystem.metadataOrNull(path) ?: return
  if (metadata.isDirectory) {
    SystemFileSystem.list(path).forEach(::deleteRecursively)
  }
  SystemFileSystem.delete(path, mustExist = false)
}
