package org.maplibre.compose.sources

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.maplibre.compose.mlnffi.MlnFfiLock
import org.maplibre.compose.mlnffi.withLock
import org.maplibre.nativeffi.PluginGeometrySourceOptions
import org.maplibre.nativeffi.PluginSourceHandler
import org.maplibre.nativeffi.PluginSourceTypeOptions
import org.maplibre.nativeffi.PluginSourceTypeOptionsKindOptions
import org.maplibre.nativeffi.PluginTileResponse
import org.maplibre.nativeffi.RegistryBuilderHandle
import org.maplibre.nativeffi.RegistryHandle
import org.maplibre.nativeffi.TileRequestHandle

/**
 * The plugin source type that serves every custom geometry and vector tile source, in every
 * runtime.
 *
 * MapLibre registers source types before it creates a runtime, and keeps each registered type for
 * the life of the process, so the library registers this one type once. Each custom source carries
 * a key in its style JSON, which routes the engine's tile requests to the source's coordinator.
 */
internal object MlnFfiTileSourceType {
  /** The style JSON `"type"` of a custom source. */
  const val Name: String = "org.maplibre.compose.tiles"

  /** The style JSON member that holds a custom source's key. */
  private const val KeyMember = "org.maplibre.compose.key"

  private val lock = MlnFfiLock()
  private var nextKey = 0L
  private val coordinators =
    mutableMapOf<Long, MlnFfiTileRequestCoordinator<TileRequestHandle, *>>()

  /** The registry every runtime is created with: the built-ins and this source type. */
  val registry: RegistryHandle by lazy {
    RegistryBuilderHandle.create().use { builder ->
      builder.registerBuiltins()
      builder.registerSourceType(
        PluginSourceTypeOptions(
          name = Name,
          kindOptions = PluginSourceTypeOptionsKindOptions.Geometry(PluginGeometrySourceOptions()),
        ),
        PluginSourceHandler(
          fetchTile = { info, request ->
            val coordinator = coordinator(info.optionsJson)
            if (coordinator == null) {
              // The source's coordinator closed while the engine asked; the source is going away.
              request.deliver(PluginTileResponse.Missing)
            } else {
              coordinator.fetch(info.tileId, request)
            }
          },
          cancelTile = { info -> coordinator(info.optionsJson)?.cancel(info.tileId) },
        ),
      )
      builder.build()
    }
  }

  /**
   * The style JSON of a custom source that [coordinator] serves, built by [members]. The source
   * stops getting requests when the coordinator closes.
   */
  fun sourceJson(
    coordinator: MlnFfiTileRequestCoordinator<TileRequestHandle, *>,
    members: JsonObjectBuilder.() -> Unit,
  ): String {
    val key = lock.withLock { (++nextKey).also { coordinators[it] = coordinator } }
    coordinator.onClose { lock.withLock { coordinators.remove(key) } }
    return buildJsonObject {
      put("type", Name)
      put(KeyMember, key)
      members()
    }
      .toString()
  }

  private fun coordinator(
    optionsJson: String,
  ): MlnFfiTileRequestCoordinator<TileRequestHandle, *>? {
    val key =
      (Json.parseToJsonElement(optionsJson) as? JsonObject)
        ?.get(KeyMember)
        ?.jsonPrimitive
        ?.longOrNull ?: return null
    return lock.withLock { coordinators[key] }
  }
}
