package org.maplibre.compose.offline

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.maplibre.compose.map.internal.EngineRuntime
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.TestMapMain
import org.maplibre.compose.offline.internal.toDownloadProgress
import org.maplibre.compose.offline.internal.toFfiRegionDefinition
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.OfflineRegionStatus
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventOfflineRegionStatus
import org.maplibre.nativeffi.RuntimeEventPayload
import org.maplibre.nativeffi.RuntimeEventType
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position

/** Exercises the application cache's offline storage without a UI. */
class EngineOfflineStorageTest {

  private val cacheFile = FfiTestPlatform.createCacheFile()

  private val options =
    EngineRuntimeOptions(
      cacheFile = cacheFile,
      maximumCacheSizeBytes = null,
      mainDispatcher = TestMapMain.dispatcher,
    )

  @AfterTest
  fun cleanUp() {
    FfiTestPlatform.deleteCacheFile(cacheFile)
  }

  @Test
  fun a_status_query_does_not_overwrite_progress_published_while_it_waited() = runMapTest {
    val owner = EngineRuntime(options)
    val storage = EngineOfflineStorage(owner) {}
    owner.start()
    try {
      storage.awaitReady()
      val pack =
        storage.create(
          OfflinePackDefinition.TilePyramid(
            styleUrl = "https://example.com/style.json",
            bounds = BoundingBox(Position(0.0, 0.0), Position(0.25, 0.25)),
            pixelRatio = 1f,
            minZoom = 0.0,
            maxZoom = 1.0,
          ),
          ByteArray(0),
        )
      val held = CompletableDeferred<OfflineRegionStatus>()
      val query =
        async(start = CoroutineStart.UNDISPATCHED) {
          storage.refreshStatus(pack) { held.await() }
        }
      assertFalse(query.isCompleted)
      val before = owner.awaitRuntime().getOfflineRegionStatus(pack.regionId).await()
      val newer = before.copy(completedResourceCount = 7uL)
      owner.onRuntimeEvent(
        RuntimeEvent(
          type = RuntimeEventType.OFFLINE_REGION_STATUS_CHANGED,
          sourceType = org.maplibre.nativeffi.RuntimeEventSourceType.RUNTIME,
          source = 0uL,
          generation = 0uL,
          message = "",
          payload =
            RuntimeEventPayload.OfflineRegionStatus(
              RuntimeEventOfflineRegionStatus(pack.regionId, newer),
            ),
        ),
      )
      assertEquals(newer.toDownloadProgress(), pack.downloadProgress.value)

      held.complete(before.copy(completedResourceCount = 2uL))
      query.await()

      assertEquals(newer.toDownloadProgress(), pack.downloadProgress.value)
    } finally {
      storage.close()
      owner.close()
      owner.awaitClosed()
    }
  }

  @Test
  fun a_create_whose_caller_stops_waiting_still_publishes_its_pack() = runMapTest {
    val owner = EngineRuntime(options)
    val storage = EngineOfflineStorage(owner) {}
    owner.start()
    try {
      storage.awaitReady()
      // Undispatched, so native accepts the create before the caller is cancelled.
      val caller =
        launch(start = CoroutineStart.UNDISPATCHED) {
          storage.create(
            OfflinePackDefinition.TilePyramid(
              styleUrl = "https://example.com/style.json",
              bounds = BoundingBox(Position(0.0, 0.0), Position(0.25, 0.25)),
              pixelRatio = 1f,
              minZoom = 0.0,
              maxZoom = 1.0,
            ),
            ByteArray(0),
          )
        }
      caller.cancel()
      withTimeout(10.seconds) {
        storage.state.first { (it as? OfflineStorageState.Ready)?.packs?.size == 1 }
      }
    } finally {
      storage.close()
      owner.close()
      owner.awaitClosed()
    }
  }

  @Test
  fun pack_definitions_exclude_ideograph_glyph_ranges() {
    val pyramid =
      OfflinePackDefinition.TilePyramid(
        styleUrl = "https://example.com/style.json",
        bounds = BoundingBox(Position(0.0, 0.0), Position(0.25, 0.25)),
        pixelRatio = 1f,
      )
    val shape =
      OfflinePackDefinition.Shape(
        styleUrl = "https://example.com/style.json",
        shape =
          Polygon(
            listOf(
              listOf(
                Position(0.0, 0.0),
                Position(0.25, 0.0),
                Position(0.25, 0.25),
                Position(0.0, 0.0),
              ),
            ),
          ),
        pixelRatio = 1f,
      )

    assertFalse(pyramid.toFfiRegionDefinition().includeIdeographs)
    assertFalse(shape.toFfiRegionDefinition().includeIdeographs)
  }

  @Test
  fun an_initial_cache_budget_failure_is_published_and_rejects_operations() = runMapTest {
    val owner = EngineRuntime(options.copy(maximumCacheSizeBytes = -1))
    val storage = EngineOfflineStorage(owner) {}
    owner.start()
    try {
      assertFailsWith<OfflineStorageException> { storage.clearAmbientCache() }
      assertIs<OfflineStorageState.Failed>(storage.state.value)
    } finally {
      storage.close()
      owner.close()
      owner.awaitClosed()
    }
  }
}
