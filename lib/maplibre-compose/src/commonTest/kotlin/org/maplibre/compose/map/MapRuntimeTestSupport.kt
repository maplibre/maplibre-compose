package org.maplibre.compose.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.camera.ViewportProjection
import org.maplibre.compose.camera.VisibleBounds
import org.maplibre.compose.camera.VisibleRegion
import org.maplibre.spatialk.geojson.Position

/**
 * A main dispatcher pinned to the `runTest` thread. Work posted from another thread drains on the
 * test scheduler, so a test that awaits it need not drain by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.testMainDispatcher(): TestMainDispatcher =
  TestMainDispatcher(loop = StandardTestDispatcher(testScheduler))

/**
 * A runtime whose main thread is the calling thread. Work posted from another thread waits for a
 * drain; [testMainDispatcher] drains it on the test scheduler.
 */
internal fun mapRuntimeForTest(
  physicalScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
  mainDispatcher: CoroutineDispatcher = TestMainDispatcher(),
  closeResources: suspend () -> Unit = {},
): MapRuntime =
  MapRuntime(
    engineRuntime = null,
    closeResources = closeResources,
    physicalScope = physicalScope,
    mainDispatcher = mainDispatcher,
  )

/** A viewport sized and positioned as [request] describes, around a small fixed region. */
internal fun viewportFor(request: MapSnapshotRequest): Viewport =
  Viewport(
    cameraPosition = request.cameraPosition,
    size = request.size,
    visibleBounds = VisibleBounds(Position(-1.0, -1.0), Position(1.0, 1.0)),
    visibleRegion =
      VisibleRegion(
        farLeft = Position(-1.0, 1.0),
        farRight = Position(1.0, 1.0),
        nearLeft = Position(-1.0, -1.0),
        nearRight = Position(1.0, -1.0),
      ),
    metersPerDpAtCenter = 1.0,
  )

/** A viewport of [size] that projects each position with [project]. */
internal fun projectingViewport(size: DpSize, project: (Position) -> DpOffset?): Viewport =
  viewportFor(MapSnapshotRequest(size))
    .withProjection(
      object : ViewportProjection {
        override fun screenLocationFromPosition(position: Position): DpOffset? = project(position)

        override fun positionFromScreenLocation(offset: DpOffset): Position? = null

        override fun metersPerDpAtLatitude(latitude: Double): Double? = null
      },
    )
