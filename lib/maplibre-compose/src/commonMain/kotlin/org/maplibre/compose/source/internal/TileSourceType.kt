package org.maplibre.compose.source.internal

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.map.MapPlugin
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
internal object TileSourceType {
  /** The style JSON `"type"` of a custom source. */
  const val Name: String = "org.maplibre.compose.tiles"

  /** The style JSON member that holds a custom source's key. */
  private const val KeyMember = "org.maplibre.compose.key"

  private val lock = reentrantLock()
  private var nextKey = 0L
  private val coordinators = mutableMapOf<Long, TileRequestCoordinator<TileRequestHandle, *>>()
  private val reusableRegistries = mutableMapOf<RegistryKey, CompletableDeferred<RegistryHandle>>()

  private data class RegistryKey(val plugins: List<MapPlugin>, val experimentalStyle: Boolean)

  /** The registry every runtime without extras shares: the built-ins and this source type. */
  val registry: RegistryHandle by lazy {
    RegistryBuilderHandle.create(includeBuiltins = true).use { builder ->
      registerSourceType(builder)
      builder.build()
    }
  }

  /**
   * Calls [use] with a registry containing the built-ins, this source type, and every plugin in
   * [plugins], which accepts experimental style members with [experimentalStyle]. Reuses [registry]
   * without either, and caches and reuses one registry for each set of arguments when every plugin
   * in [plugins] reports [MapPlugin.isReusable]. If any plugin in [plugins] is not reusable, builds
   * a fresh registry (which re-registers Compose's tile source and any reusable plugins, retaining
   * their process-lifetime native type descriptors) and releases the handle once [use] returns (the
   * created runtime holds its own reference).
   */
  @OptIn(DelicateMaplibreComposeApi::class)
  suspend fun <R> withRegistry(
    plugins: List<MapPlugin>,
    experimentalStyle: Boolean,
    use: (RegistryHandle) -> R,
  ): R {
    if (plugins.isEmpty() && !experimentalStyle) return use(registry)
    val key = RegistryKey(plugins.toList(), experimentalStyle)
    if (plugins.all { it.isReusable }) return use(getOrBuildReusableRegistry(key))
    val built = buildRegistry(key)
    return built.use(use)
  }

  @OptIn(DelicateMaplibreComposeApi::class)
  private suspend fun getOrBuildReusableRegistry(key: RegistryKey): RegistryHandle {
    while (true) {
      var owner = false
      val deferred = lock.withLock {
        reusableRegistries[key]
          ?: CompletableDeferred<RegistryHandle>().also {
            reusableRegistries[key] = it
            owner = true
          }
      }
      if (!owner) {
        return try {
          deferred.await()
        } catch (_: CancellationException) {
          currentCoroutineContext().ensureActive()
          continue
        }
      }
      val built =
        try {
          buildRegistry(key)
        } catch (error: Throwable) {
          lock.withLock {
            if (reusableRegistries[key] === deferred) reusableRegistries.remove(key)
          }
          deferred.completeExceptionally(error)
          throw error
        }
      deferred.complete(built)
      return built
    }
  }

  @OptIn(DelicateMaplibreComposeApi::class)
  private suspend fun buildRegistry(key: RegistryKey): RegistryHandle =
    RegistryBuilderHandle.create(includeBuiltins = true).use { builder ->
      if (key.experimentalStyle) builder.enableExperimentalStyle()
      registerSourceType(builder)
      for (plugin in key.plugins) {
        plugin.install(builder)
      }
      builder.build()
    }

  private fun registerSourceType(builder: RegistryBuilderHandle) {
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
  }

  /**
   * The style JSON of a custom source that [coordinator] serves, built by [members]. The source
   * stops getting requests when the coordinator closes.
   */
  fun sourceJson(
    coordinator: TileRequestCoordinator<TileRequestHandle, *>,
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
  ): TileRequestCoordinator<TileRequestHandle, *>? {
    val key = sourceKey(optionsJson) ?: return null
    return lock.withLock { coordinators[key] }
  }

  /**
   * The integer under [KeyMember] in a custom source's [optionsJson], or null when it has none.
   * Every tile request and cancellation reads it, so it scans the text instead of parsing a tree.
   */
  internal fun sourceKey(optionsJson: String): Long? {
    var from = 0
    while (true) {
      val start = optionsJson.indexOf(QuotedKeyMember, from)
      if (start < 0) return null
      from = start + QuotedKeyMember.length
      var i = optionsJson.skipJsonWhitespace(from)
      // The same text as a string value, not a member name.
      if (i >= optionsJson.length || optionsJson[i] != ':') continue
      i = optionsJson.skipJsonWhitespace(i + 1)
      val numberStart = i
      if (i < optionsJson.length && optionsJson[i] == '-') i++
      while (i < optionsJson.length && optionsJson[i] in '0'..'9') i++
      // A fraction or exponent is not an integer key.
      if (i < optionsJson.length && optionsJson[i] in ".eE") return null
      return optionsJson.substring(numberStart, i).toLongOrNull()
    }
  }

  private const val QuotedKeyMember = "\"$KeyMember\""

  private fun String.skipJsonWhitespace(from: Int): Int {
    var i = from
    while (i < length && this[i] in " \t\n\r") i++
    return i
  }
}
