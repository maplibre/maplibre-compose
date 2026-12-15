@file:OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)

package org.maplibre.compose.map

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.nativeffi.Camera
import org.maplibre.nativeffi.CameraProjection as FfiCameraProjection
import org.maplibre.nativeffi.CameraSettings
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.LogicalExtent
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapSnapshot
import org.maplibre.nativeffi.MapTileSettings
import org.maplibre.nativeffi.StyleLayerInfo

// Reads of a map's state for tests. An ordered query observes every command submitted before it;
// a snapshot field shows the state published by the latest command that ran.

/** The camera after every command submitted before this read. */
internal suspend fun MapHandle.camera(): Camera = getCamera().await().camera

/** The snapshot published once every command submitted before this read has run. */
internal suspend fun MapHandle.snapshotAfterCommands(): MapSnapshot {
  // An ordered query runs after every earlier command, each of which publishes a snapshot.
  getCamera().await()
  return getSnapshot()
}

/** The logical size after every command submitted before this read. */
internal suspend fun MapHandle.size(): LogicalExtent = snapshotAfterCommands().view.extent

/** The map's viewport insets after every command submitted before this read. */
internal suspend fun MapHandle.viewportPadding(): EdgeInsets =
  snapshotAfterCommands().view.viewport.padding

internal suspend fun MapHandle.tileOptions(): MapTileSettings = snapshotAfterCommands().tile

internal suspend fun MapHandle.cameraProjection(): FfiCameraProjection =
  snapshotAfterCommands().view.viewport.cameraProjection

internal suspend fun MapHandle.cameraSettings(): CameraSettings =
  snapshotAfterCommands().cameraSettings

internal val MapHandle.isFullyLoaded: Boolean
  get() = getSnapshot().fullyLoaded

internal suspend fun MapHandle.styleLayerIds(): List<String> =
  listStyleLayers().await().map { it.id }

internal suspend fun MapHandle.styleSourceIds(): List<String> =
  Json.parseToJsonElement(listStyleSources().await()).jsonObject.keys.toList()

/**
 * Runs [action] with this session's map, or returns null when the map does not exist. Tests only;
 * the reads in [org.maplibre.compose.map] wait for every command submitted before them.
 */
internal inline fun <T> MapSession.readMap(action: (MapHandle) -> T): T? = mapForTest?.let(action)

internal suspend fun MapSession.currentStyleLayerIds(): List<String> = readMap {
  it.styleLayerIds()
}
  .orEmpty()

/**
 * Waits until the map's style layer ids satisfy [condition]. Each check reads the answer to the
 * layer query the previous check sent, so the Compose test thread never blocks on the map.
 */
internal fun ComposeUiTest.waitUntilStyleLayers(
  session: MapSession,
  timeoutMillis: Long,
  condition: (List<String>) -> Boolean,
) {
  var query: Deferred<List<StyleLayerInfo>>? = null
  waitUntil(timeoutMillis = timeoutMillis) {
    val answered = query?.takeIf { it.isCompleted }
    if (answered != null) {
      if (condition(answered.getCompleted().map { it.id })) return@waitUntil true
      query = null
    }
    if (query == null) query = session.mapForTest?.listStyleLayers()?.asDeferred()
    false
  }
}
