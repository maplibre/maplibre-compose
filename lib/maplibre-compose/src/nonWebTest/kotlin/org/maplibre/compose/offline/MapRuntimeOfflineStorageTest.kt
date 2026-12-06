package org.maplibre.compose.offline

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.TestMainDispatcher
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.withTestMapRuntime
import org.maplibre.spatialk.geojson.BoundingBox

/** The offline storage contracts that depend on the runtime that owns the storage. */
class MapRuntimeOfflineStorageTest {
  @Test
  fun runtime_without_storage_fails() = runTest {
    val runtime =
      MapRuntime(
        engineRuntime = null,
        closeResources = {},
        mainDispatcher = TestMainDispatcher(),
      )

    assertFailsWith<IllegalStateException> { runtime.offlineStorage }
    runtime.close()
    runtime.awaitClosed()
  }

  @Test
  fun negative_ambient_cache_size_is_rejected() = runMapTest {
    withTestMapRuntime { runtime ->
      assertFailsWith<IllegalArgumentException> {
        runtime.offlineStorage.setMaximumAmbientCacheSize(-1)
      }
    }
  }

  @Test
  fun runtime_closure_rejects_every_offline_storage_operation() = runMapTest {
    withTestMapRuntime { runtime ->
      val storage = runtime.offlineStorage
      storage.awaitReady()
      val pack = storage.create(definition)

      // Not awaiting closure: the storage must reject work as soon as the runtime is closed.
      runtime.close()

      assertFailsWith<IllegalStateException> { storage.create(definition) }
      assertFailsWith<IllegalStateException> { storage.resume(pack) }
      assertFailsWith<IllegalStateException> { storage.pause(pack) }
      assertFailsWith<IllegalStateException> { storage.delete(pack) }
      assertFailsWith<IllegalStateException> { storage.invalidate(pack) }
      assertFailsWith<IllegalStateException> { storage.mergeDatabase(Path("source-offline.db")) }
      assertFailsWith<IllegalStateException> { storage.invalidateAmbientCache() }
      assertFailsWith<IllegalStateException> { storage.clearAmbientCache() }
      assertFailsWith<IllegalStateException> { storage.setMaximumAmbientCacheSize(1) }
      assertFailsWith<IllegalStateException> { pack.setMetadata(byteArrayOf(1)) }
    }
  }

  private companion object {
    val definition =
      OfflinePackDefinition.TilePyramid(
        styleUrl = "https://example.test/style.json",
        bounds = BoundingBox(west = -1.0, south = -1.0, east = 1.0, north = 1.0),
        pixelRatio = 1f,
        minZoom = 0.0,
        maxZoom = 1.0,
      )
  }
}
