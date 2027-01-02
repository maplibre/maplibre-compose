package org.maplibre.compose.style.internal

import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.EngineRuntime
import org.maplibre.compose.map.internal.clusterIdOrNull
import org.maplibre.compose.map.internal.isCommandCancelled
import org.maplibre.compose.map.internal.toGeoJsonFeatures
import org.maplibre.compose.map.internal.toLatLng
import org.maplibre.compose.map.internal.toLatLngBounds
import org.maplibre.compose.source.CustomGeometrySourceOptions
import org.maplibre.compose.source.CustomVectorTileSourceOptions
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonOptions
import org.maplibre.compose.source.GeometryTileProvider
import org.maplibre.compose.source.Source
import org.maplibre.compose.source.TileCoordinate
import org.maplibre.compose.source.VectorTileProvider
import org.maplibre.compose.source.imageSourceJson
import org.maplibre.compose.source.internal.TileRequestCoordinator
import org.maplibre.compose.source.internal.TileSourceType
import org.maplibre.compose.source.internal.attributionHtmlOrEmpty
import org.maplibre.compose.source.internal.featureStateSelector
import org.maplibre.compose.source.internal.putGeoJsonOptions
import org.maplibre.compose.source.internal.reconstructedSource
import org.maplibre.compose.source.internal.styleSpecTypeOrNull
import org.maplibre.compose.source.internal.toCanonicalTileId
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.StyleHandleException
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.nativeffi.ClusterFeatureSelection
import org.maplibre.nativeffi.ClusterLeafPage
import org.maplibre.nativeffi.CommandCompletion
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.ImageContent
import org.maplibre.nativeffi.ImageSourceOptions
import org.maplibre.nativeffi.ImageStretch as FfiImageStretch
import org.maplibre.nativeffi.JsonDocument
import org.maplibre.nativeffi.MapDiscarding
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.PluginTileBytes
import org.maplibre.nativeffi.PluginTileError
import org.maplibre.nativeffi.PluginTileJson
import org.maplibre.nativeffi.PluginTileResponse
import org.maplibre.nativeffi.SourceFeatureQueryOptions
import org.maplibre.nativeffi.SourceTileSelection
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.StyleImageOptions
import org.maplibre.nativeffi.StyleSourceOptions
import org.maplibre.nativeffi.TileRequestHandle
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.toJson

/** What a loaded style held when it finished loading, read once for its binding. */
internal class LoadedStyleContents(
  val layers: List<LayerSummary>,
  val sources: Map<String, JsonObject>,
  val transition: TransitionOptions,
  val light: JsonObject? = null,
  val sky: JsonObject? = null,
  val projection: JsonObject? = null,
  val terrain: JsonObject? = null,
) {
  companion object {
    /** Reads [map]'s loaded style. Queries run after every command submitted before this call. */
    suspend fun read(map: MapHandle): LoadedStyleContents {
      val layers = map.listStyleLayers()
      val sources = map.listStyleSources()
      val transition = map.getStyleRootProperty("transition")
      val light = map.getStyleRootProperty("light")
      val sky = map.getStyleRootProperty("sky")
      val projection = map.getStyleRootProperty("projection")
      val terrain = map.getStyleRootProperty("terrain")
      return LoadedStyleContents(
        layers =
          layers.await().map {
            LayerSummary(
              it.id,
              it.type,
              it.sourceId.takeIf(String::isNotEmpty),
              it.sourceLayer.takeIf(String::isNotEmpty),
            )
          },
        sources = parseSourcesJson(sources.await()),
        transition = parseTransitionOptions(transition.await()?.toJsonElement() as? JsonObject),
        light = light.await()?.toJsonElement() as? JsonObject,
        sky = sky.await()?.toJsonElement() as? JsonObject,
        projection = projection.await()?.toJsonElement() as? JsonObject,
        terrain = terrain.await()?.toJsonElement() as? JsonObject,
      )
    }
  }
}

/**
 * Provides engine operations for one loaded style in a MapLibre Native map, and its opaque
 * generation [identity].
 *
 * Style unload invalidates the binding. An operation on an invalid binding produces a stale-style
 * error.
 *
 * Commands and ordered queries are submitted on main, and the engine runs them in submission order.
 * A structural write returns a [StyleCommand] whose outcome completes on main after the events the
 * write raised; any other write that the engine rejects keeps the previous value and is logged.
 * Suspending reads observe every write submitted before them. GeoJSON and custom tile preparation
 * stay on workers, and GeoJSON data serialized from features is submitted from its worker.
 */
internal class StyleBinding(
  private val map: MapHandle,
  private val owner: EngineRuntime,
  contents: LoadedStyleContents,
  val identity: StyleIdentity = StyleIdentity.create(),
  private val sessionOpen: () -> Boolean = { false },
  private val isRenderReady: () -> Boolean = { false },
  private val sourceDataFailed: (StyleIdentity, String, Throwable) -> Unit = { _, _, _ -> },
  private val getScale: () -> Float = { 1f },
  /** Receives the exception of a failed custom source provider call. */
  private val customTileFailed: (Throwable) -> Unit = {},
) {
  private var loaded = true

  /** Test seam: the map this style is loaded in. */
  internal val mapForTest: MapHandle
    get() = map

  private val geoJsonCoordinators = mutableMapOf<String, GeoJsonCoordinator>()

  /** The tile coordinators serving this loaded style's custom sources, by source id. */
  private val tileCoordinators = mutableMapOf<String, TileRequestCoordinator<*, *>>()

  /** Bitmap image sources whose initial add has not completed yet, buffering later writes. */
  private val pendingImageSources = mutableMapOf<String, PendingImageSource>()

  private class ImageProbe {
    var superseded = false
  }

  /** Live handle tokens for queried style images; cleared on any write to that ID. */
  private val imageTokens = mutableMapOf<String, Any>()
  /** In-flight [lookupImageToken] queries so concurrent writes mark them stale without leaking. */
  private val imageProbes = mutableMapOf<String, MutableList<ImageProbe>>()

  /** The map's current display density scale factor. */
  val scale: Float
    get() = getScale()

  val isLoaded: Boolean
    get() = loaded && sessionOpen()

  /**
   * @throws IllegalStateException when the style has unloaded. Handles check first and never let it
   *   reach the caller.
   */
  fun requireCurrent() {
    check(isLoaded) { "Style operation belongs to a stale loaded-style identity" }
  }

  /** @throws IllegalStateException when the style has unloaded or is not [expectedIdentity]. */
  fun requireCurrent(expectedIdentity: StyleIdentity) {
    check(identity === expectedIdentity && isLoaded) {
      "Style operation belongs to a stale loaded-style identity"
    }
  }

  /**
   * The platform's current animator duration scale. Every transition the library writes to this
   * style is multiplied by it at the time of the write. A composition reads it as snapshot state,
   * so a change republishes the composed layers under the new scale.
   */
  val animatorDurationScale: Float
    get() = systemAnimatorDurationScale()

  /** Base-style layers in stack order. */
  val baseLayers: List<LayerSummary> = contents.layers

  /** Immutable base resources captured before the binding is published or composition runs. */
  val baseSources: Map<String, Source> =
    contents.sources.mapValues { (id, json) -> reconstructedSource(id, json) }

  /** Root objects captured from the base style before composition runs. */
  val baseLight: JsonObject? = contents.light
  val baseSky: JsonObject? = contents.sky
  val baseProjection: JsonObject? = contents.projection
  val baseTerrain: JsonObject? = contents.terrain
  val baseTransition: TransitionOptions = contents.transition

  /** The sources and layers that main has submitted to this style. */
  val contents: StyleContents = StyleContents(baseSources, baseLayers)

  /**
   * Submits a structural write inline on main. Its outcome completes on main after the events the
   * write raised.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun command(start: (MapHandle) -> Completion<CommandCompletion>): StyleCommand {
    if (!isLoaded) {
      return rejectedStyleCommand(StyleMutationException("The style is no longer loaded", null))
    }
    val submitted =
      try {
        start(map)
      } catch (error: MaplibreException) {
        return rejectedStyleCommand(StyleMutationException(error.message, error))
      }
    val ordered = owner.inEventOrder(submitted)
    val outcome = CompletableDeferred<Unit>()
    ordered.invokeOnCompletion { error ->
      when {
        error is CancellationException -> outcome.cancel(error)
        error != null -> outcome.completeExceptionally(StyleMutationException(error.message, error))
        else -> outcome.complete(Unit)
      }
    }
    return outcome
  }

  /**
   * Submits a write whose caller doesn't wait for it. [target] and [value] describe the write for
   * the report of an engine that rejects it, which runs on main if the style is still loaded.
   */
  private inline fun write(
    target: String,
    value: JsonElement? = null,
    start: (MapHandle) -> Completion<CommandCompletion>,
  ) {
    if (!isLoaded) return
    val submitted =
      try {
        start(map)
      } catch (error: MaplibreException) {
        reportRejectedStyleWrite(target, value, StyleMutationException(error.message, error))
        return
      }
    reportRejection(submitted, target, value)
  }

  /** Submits a write that the engine can refuse only at once, so nothing tracks its outcome. */
  private inline fun post(target: String, start: (MapDiscarding) -> Unit) {
    if (!isLoaded) return
    try {
      start(map.discarding)
    } catch (error: MaplibreException) {
      reportRejectedStyleWrite(target, null, StyleMutationException(error.message, error))
    }
  }

  private fun reportRejection(
    submitted: Completion<CommandCompletion>,
    target: String,
    value: JsonElement?,
  ) {
    submitted.asDeferred().invokeOnCompletion { error ->
      if (error == null || error.isCommandCancelled) return@invokeOnCompletion
      owner.completeOnMain {
        if (isLoaded) {
          reportRejectedStyleWrite(target, value, StyleMutationException(error.message, error))
        }
      }
    }
  }

  /** One ordered query, submitted from main. */
  private suspend fun <T> query(start: (MapHandle) -> Completion<T>): T {
    requireCurrent()
    return start(map).await()
  }

  /** Holds render updates while a synchronous revision submits its writes. */
  fun <T> commandGroup(action: () -> T): T {
    requireCurrent()
    map.discarding.beginCommandGroup()
    try {
      return action()
    } finally {
      map.discarding.endCommandGroup()
    }
  }

  /**
   * Adds an image, or replaces the image with its ID in place. A replacement never shows a frame
   * without the image, which a remove followed by an add does on an engine that renders between the
   * two.
   */
  fun setImage(definition: StyleImageDefinition, scale: Float = this.scale): StyleCommand {
    val (id, image, sdf, stretch) = definition
    val stretchPx = stretch?.resolve(image.width, image.height, scale)
    val options =
      StyleImageOptions(
        sdf = sdf,
        pixelRatio = scale,
        stretchX =
          stretchPx
            ?.stretchX
            ?.takeIf { it.isNotEmpty() }
            ?.map { (start, end) ->
              FfiImageStretch(start, end)
            },
        stretchY =
          stretchPx
            ?.stretchY
            ?.takeIf { it.isNotEmpty() }
            ?.map { (start, end) ->
              FfiImageStretch(start, end)
            },
        content = stretchPx?.content?.let { ImageContent(it.left, it.top, it.right, it.bottom) },
      )
    // The engine replaces an existing image in place, so no existence read is needed.
    return writeImageCommand(id) { it.setStyleImage(id, image.pixels.ffi, options) }
  }

  fun removeImage(id: String): StyleCommand = writeImageCommand(id) { it.removeStyleImage(id) }

  private fun writeImageCommand(
    id: String,
    start: (MapHandle) -> Completion<CommandCompletion>,
  ): StyleCommand {
    imageTokens.remove(id)
    imageProbes[id]?.forEach { it.superseded = true }
    return command(start)
  }

  fun isCurrentImage(id: String, token: Any): Boolean = imageTokens[id] === token

  /**
   * Queries whether [id] exists and returns a live token, or an expired one if raced by a write.
   */
  suspend fun lookupImageToken(id: String): Any? {
    val probe = ImageProbe()
    imageProbes.getOrPut(id) { mutableListOf() }.add(probe)
    val exists =
      try {
        imageExists(id)
      } finally {
        imageProbes[id]?.let { probes ->
          probes.remove(probe)
          if (probes.isEmpty()) imageProbes.remove(id)
        }
      }
    if (!exists || !isLoaded) return null
    return if (probe.superseded) Any() else imageTokens.getOrPut(id) { Any() }
  }

  /** @return whether the style holds an image with [id]. */
  suspend fun imageExists(id: String): Boolean = query { it.getStyleImage(id) } != null

  /** Reads source type and attribution directly without reconstructing a [Source]. */
  suspend fun sourceMetadata(id: String): StyleContents.SourceEntry? =
    (query { it.getStyleSourceJson(id) }?.toJsonElement() as? JsonObject)?.toSourceEntry()

  /** Captures source type and attribution for every source in one ordered query. */
  suspend fun sourceMetadata(): Map<String, StyleContents.SourceEntry> =
    parseSourcesJson(query { it.listStyleSources() }).mapValues { (_, json) ->
      json.toSourceEntry()
    }

  private fun JsonObject.toSourceEntry(): StyleContents.SourceEntry =
    StyleContents.SourceEntry(styleSpecTypeOrNull(), attributionHtmlOrEmpty())

  suspend fun getSource(id: String): Source? =
    (query { it.getStyleSourceJson(id) }?.toJsonElement() as? JsonObject)?.let {
      reconstructedSource(id, it)
    }

  /** Captures source metadata with one ordered query. */
  suspend fun sources(): Map<String, Source> =
    parseSourcesJson(query { it.listStyleSources() }).mapValues { (id, json) ->
      reconstructedSource(id, json)
    }

  /** The full engine order: insertions and moves are relative to it. */
  suspend fun layerSummaries(): List<LayerSummary> = query {
    it.listStyleLayers()
  }
    .map {
      LayerSummary(
        it.id,
        it.type,
        it.sourceId.takeIf(String::isNotEmpty),
        it.sourceLayer.takeIf(String::isNotEmpty),
      )
    }

  /** Invalidates this loaded style before its base style starts changing. */
  fun invalidate() {
    if (!loaded) return
    loaded = false
    geoJsonCoordinators.values.toList().forEach { it.close() }
    geoJsonCoordinators.clear()
    tileCoordinators.values.toList().forEach { it.close() }
    tileCoordinators.clear()
    pendingImageSources.values.forEach {
      it.invalidated = true
      it.finished = true
    }
    pendingImageSources.clear()
    imageTokens.clear()
    imageProbes.clear()
  }

  fun setSourceVolatile(sourceId: String, value: Boolean) {
    write("Source '$sourceId'") {
      it.setStyleSourceOptions(sourceId, StyleSourceOptions(isVolatile = value))
    }
  }

  /** Whether the source skips persistent storage writes, or null when it does not exist. */
  suspend fun sourceVolatile(sourceId: String): Boolean? =
    (query { it.getStyleSourceJson(sourceId) }?.toJsonElement() as? JsonObject)?.let {
      (it["volatile"] as? JsonPrimitive)?.booleanOrNull ?: false
    }

  /** Adds a source from its style-spec definition. */
  fun addSource(sourceId: String, source: JsonObject): StyleCommand = command { map ->
    map.addStyleSourceJson(sourceId, source.toString())
  }

  /** Installs an immutable source definition in this loaded style. */
  fun addSource(definition: SourceDefinition): StyleCommand {
    requireCurrent()
    return when (definition) {
      is SourceDefinition.Json -> addSource(definition.id, definition.value)
      is SourceDefinition.GeoJson ->
        addGeoJsonSource(definition.id, definition.data, definition.options)
      is SourceDefinition.Image ->
        definition.image?.let { addImageSourceImage(definition.id, definition.coordinates, it) }
          ?: addSource(
            definition.id,
            imageSourceJson(definition.url.orEmpty(), definition.coordinates),
          )
      is SourceDefinition.CustomGeometry ->
        addCustomGeometrySource(definition.id, definition.options, definition.provider)
      is SourceDefinition.CustomVector ->
        addCustomVectorSource(definition.id, definition.options, definition.provider)
    }
  }

  /**
   * Removes a source and its feature state. The source's data providers stop once the engine has
   * removed it; an engine that refuses the removal, such as for a source a layer still uses, keeps
   * them.
   */
  fun removeSource(sourceId: String): StyleCommand {
    val pendingImage = pendingImageSources[sourceId]
    val geoJson = geoJsonCoordinators[sourceId]
    val tiles = tileCoordinators[sourceId]
    // Data that lands while the engine removes the source would fail against the missing source.
    geoJson?.hold()
    val removed = command { it.removeStyleSource(sourceId) }
    if (pendingImage != null && pendingImage.pendingRemoval == null) {
      pendingImage.pendingRemoval = removed
    }
    removed.invokeOnCompletion { error ->
      if (error != null) {
        geoJson?.resume()
        return@invokeOnCompletion
      }
      if (geoJsonCoordinators[sourceId] === geoJson) geoJsonCoordinators.remove(sourceId)
      geoJson?.close()
      if (tileCoordinators[sourceId] === tiles) tileCoordinators.remove(sourceId)
      tiles?.close()
    }
    return removed
  }

  /**
   * Adds a custom geometry source that obtains feature tiles from [provider]. Removal or style
   * unload stops the source and releases its resources.
   */
  fun addCustomGeometrySource(
    sourceId: String,
    options: CustomGeometrySourceOptions,
    provider: GeometryTileProvider,
  ): StyleCommand {
    val coordinator =
      tileCoordinator(
        name = "maplibre-custom-geometry-$sourceId",
        load = { tile -> provider.loadTile(tile) },
        respond = { PluginTileResponse.Geojson(PluginTileJson(it.toJson())) },
        // A tile's position reveals the area the user is viewing, so the messages omit it.
        failed = { _, error ->
          MapLog.e(error) { "Loading a tile of source '$sourceId' failed" }
        },
      )
    val json =
      TileSourceType.sourceJson(coordinator) {
        put("minzoom", options.minZoom)
        put("maxzoom", options.maxZoom)
        put("buffer", options.buffer)
        put("tolerance", options.tolerance)
        put("clip", options.clip)
        put("wrap", options.wrap)
      }
    return installCoordinator(sourceId, coordinator) { map ->
      map.addStyleSourceJson(sourceId, json)
    }
  }

  /**
   * Adds a custom vector source that obtains MVT tiles from [provider]. Removal or style unload
   * stops the source and releases its resources.
   */
  fun addCustomVectorSource(
    sourceId: String,
    options: CustomVectorTileSourceOptions,
    provider: VectorTileProvider,
  ): StyleCommand {
    val coordinator =
      tileCoordinator(
        name = "maplibre-custom-vector-$sourceId",
        load = { tile -> provider.loadTile(tile) },
        respond = { PluginTileResponse.Mvt(PluginTileBytes(it)) },
        failed = { _, error ->
          // MapLibre logs the tile error as an error with the message alone; this record carries
          // the exception.
          MapLog.w(error) { "Custom vector tile source '$sourceId' failed to load a tile" }
        },
      )
    val json =
      TileSourceType.sourceJson(coordinator) {
        put("minzoom", options.minZoom)
        put("maxzoom", options.maxZoom)
      }
    return installCoordinator(sourceId, coordinator) { map ->
      map.addStyleSourceJson(sourceId, json)
    }
  }

  /** Requests new tiles of a custom source wherever they intersect [bounds]. */
  fun invalidateCustomSourceRegion(sourceId: String, bounds: BoundingBox) {
    write("Source '$sourceId'") {
      it.invalidateSourceTiles(sourceId, SourceTileSelection.Region(bounds.toLatLngBounds()))
    }
  }

  /** Requests a new copy of one tile of a custom source. */
  fun invalidateCustomSourceTile(sourceId: String, tile: TileCoordinate) {
    write("Source '$sourceId'") {
      it.invalidateSourceTiles(sourceId, SourceTileSelection.Tile(tile.toCanonicalTileId()))
    }
  }

  /**
   * A coordinator that answers each tile request with [respond] of its load, on the worker that
   * loaded it. A failed load is logged by [failed] and reported to [customTileFailed] on main
   * before the tile fails, so a snapshot that waits on the tile sees the provider's failure.
   */
  private fun <T> tileCoordinator(
    name: String,
    load: suspend (TileCoordinate) -> T,
    respond: (T) -> PluginTileResponse,
    failed: (TileCoordinate, Throwable) -> Unit,
  ): TileRequestCoordinator<TileRequestHandle, T> =
    TileRequestCoordinator(
      name = name,
      load = load,
      answer = { request, tile, result ->
        result.fold(
          onSuccess = { request.deliver(respond(it)) },
          onFailure = { error ->
            failed(tile, error)
            owner.postToMain {
              customTileFailed(error)
              request.deliver(
                PluginTileResponse.Error(PluginTileError(error.message ?: "Tile loading failed")),
              )
            }
          },
        )
      },
      abandon = { it.dispose() },
    )

  /**
   * Stores [coordinator] before [add] runs, so a fetch fired during the add is answered. The
   * coordinator closes on remove, on unload, when the add fails, and at once on an unloaded style.
   */
  private fun installCoordinator(
    sourceId: String,
    coordinator: TileRequestCoordinator<*, *>,
    add: (MapHandle) -> Completion<CommandCompletion>,
  ): StyleCommand {
    if (!isLoaded) coordinator.close()
    val added = command(add)
    if (isLoaded) tileCoordinators.replaceWhile(sourceId, coordinator, added) { it.isClosed }
    return added
  }

  /**
   * Serves [sourceId] with [coordinator] once [added] is submitted. The previous coordinator keeps
   * its source's data until the engine has answered: an accepted add closes it, and a rejected one,
   * which leaves the previous source in place, gives it back the ID.
   */
  private fun <C : AutoCloseable> MutableMap<String, C>.replaceWhile(
    sourceId: String,
    coordinator: C,
    added: StyleCommand,
    onRestored: (C) -> Unit = {},
    isClosed: (C) -> Boolean,
  ) {
    val previous = put(sourceId, coordinator)
    added.invokeOnCompletion { error ->
      if (error == null) {
        previous?.close()
        return@invokeOnCompletion
      }
      if (get(sourceId) === coordinator) {
        if (previous != null && !isClosed(previous)) {
          put(sourceId, previous)
          onRestored(previous)
        } else {
          remove(sourceId)
        }
      }
      coordinator.close()
    }
  }

  /**
   * Adds an image source from prepared pixels, which source JSON cannot carry.
   *
   * @param coordinates the four corners in MapLibre's order: top left, top right, bottom right,
   *   bottom left.
   */
  fun addImageSourceImage(
    sourceId: String,
    coordinates: List<Position>,
    image: PreparedImage,
  ): StyleCommand {
    val added = command {
      it.addStyleSourceJson(sourceId, imageSourceJson(url = null, coordinates).toString())
    }
    val outcome = CompletableDeferred<Unit>()
    val pending = PendingImageSource()
    val previous = pendingImageSources.put(sourceId, pending)
    added.invokeOnCompletion { error ->
      if (error != null) {
        pending.finished = true
        if (pendingImageSources[sourceId] === pending) {
          if (previous != null && !previous.finished) {
            pendingImageSources[sourceId] = previous
          } else {
            pendingImageSources.remove(sourceId)
          }
        }
        when (error) {
          is CancellationException -> outcome.cancel(error)
          else -> outcome.completeExceptionally(error)
        }
        return@invokeOnCompletion
      }
      fun finishUpload() {
        pending.finished = true
        if (pendingImageSources[sourceId] === pending) pendingImageSources.remove(sourceId)
        if (pending.invalidated || !isLoaded) {
          pending.pendingUpdates.clear()
          outcome.complete(Unit)
          return
        }
        val uploaded = command {
          it.updateImageSource(sourceId, ImageSourceOptions(image = image.pixels.ffi))
        }
        pending.pendingUpdates.forEach { options ->
          write("Source '$sourceId'") { it.updateImageSource(sourceId, options) }
        }
        pending.pendingUpdates.clear()
        uploaded.invokeOnCompletion { uploadError ->
          when (uploadError) {
            null -> outcome.complete(Unit)
            is CancellationException -> outcome.cancel(uploadError)
            else -> outcome.completeExceptionally(uploadError)
          }
        }
      }
      val pendingRemoval = pending.pendingRemoval
      if (pendingRemoval == null) {
        finishUpload()
      } else {
        pendingRemoval.invokeOnCompletion { removeError ->
          if (removeError == null) {
            pending.finished = true
            if (pendingImageSources[sourceId] === pending) pendingImageSources.remove(sourceId)
            pending.pendingUpdates.clear()
            outcome.complete(Unit)
          } else {
            // The engine refused the removal, so the source stayed installed and still needs its
            // initial pixels and any queued writes.
            finishUpload()
          }
        }
      }
    }
    return outcome
  }

  fun updateImageSource(
    sourceId: String,
    url: String? = null,
    coordinates: List<Position>? = null,
    image: PreparedImage? = null,
  ) {
    val corners = coordinates?.map { it.toLatLng() }
    val options = ImageSourceOptions(url = url, coordinates = corners, image = image?.pixels?.ffi)
    val pending = pendingImageSources[sourceId]
    if (pending != null && pending.pendingRemoval == null) {
      pending.pendingUpdates += options
      return
    }
    write("Source '$sourceId'") { it.updateImageSource(sourceId, options) }
  }

  private class PendingImageSource {
    val pendingUpdates = mutableListOf<ImageSourceOptions>()
    var pendingRemoval: StyleCommand? = null
    var invalidated = false
    var finished = false
  }

  fun addGeoJsonSource(
    sourceId: String,
    data: GeoJsonData,
    options: GeoJsonOptions,
  ): StyleCommand {
    val added = command { map ->
      val json = buildJsonObject {
        put("type", "geojson")
        put("minzoom", options.minZoom)
        if (options.synchronousTiling) put("synchronousUpdate", true)
        putGeoJsonOptions(options)
      }
      map.addStyleSourceJson(sourceId, json.toString())
    }
    val coordinator = geoJsonCoordinator(sourceId)
    // The replaced source's data must not reach the engine after the replacement's.
    geoJsonCoordinators[sourceId]?.hold()
    geoJsonCoordinators.replaceWhile(
      sourceId,
      coordinator,
      added,
      onRestored = GeoJsonCoordinator::resume,
    ) {
      it.isClosed
    }
    // Register initial data before notifying source observers, which can submit newer data.
    coordinator.submit(data)
    return added
  }

  /**
   * Submits immutable [data] to the current installation of [sourceId].
   *
   * The binding owns preparation and ordering. A newer submission supersedes older pending data,
   * and the engine prepares the data with the options the source was added with. Preparation runs
   * off the caller's thread and doesn't make callers wait.
   */
  fun submitGeoJsonData(sourceId: String, data: GeoJsonData) {
    requireCurrent()
    // A source that the loaded style declares gets its coordinator with its first update.
    geoJsonCoordinators.getOrPut(sourceId) { geoJsonCoordinator(sourceId) }.submit(data)
  }

  /** Each source installation gets a new coordinator. */
  private fun geoJsonCoordinator(sourceId: String): GeoJsonCoordinator {
    val coordinator =
      GeoJsonCoordinator(
        install = { data -> setGeoJson(sourceId, data) },
        reportFailure = { error, isCurrent ->
          MapLog.w(error) { "Could not update GeoJSON source '$sourceId'" }
          if (isCurrent && isLoaded) sourceDataFailed(identity, sourceId, error)
        },
        mainDispatcher = owner.mainDispatcher,
      )
    requireCurrent()
    return coordinator
  }

  /**
   * Gives [sourceId] inline JSON or a URL. The outcome completes once the source holds the data.
   * Newer data, a URL, or the source's removal cancels data that native still prepares, which is no
   * failure.
   *
   * Runs on main, or on a worker under the source's [GeoJsonCoordinator] lock. [invalidate] closes
   * every coordinator, taking that lock, before the map can be released, so [map] stays valid here.
   */
  private fun setGeoJson(sourceId: String, data: GeoJsonData): Deferred<Unit> {
    val outcome = CompletableDeferred<Unit>()
    if (!isLoaded) return outcome.apply { complete(Unit) }
    val submitted =
      try {
        when (data) {
          is GeoJsonData.Uri -> map.setGeoJsonSourceData(sourceId, JsonDocument.Url(data.uri))
          is GeoJsonData.JsonString ->
            map.setGeoJsonSourceData(sourceId, JsonDocument.Text(data.json))
          is GeoJsonData.Features -> error("Features are serialized first")
        }
      } catch (error: MaplibreException) {
        return outcome.apply { completeExceptionally(StyleMutationException(error.message, error)) }
      }
    submitted.asDeferred().invokeOnCompletion { error ->
      when {
        error == null || error.isCommandCancelled -> outcome.complete(Unit)
        else -> outcome.completeExceptionally(StyleMutationException(error.message, error))
      }
    }
    return outcome
  }

  /** Native still-image requests must include data submitted by the desired revision. */
  internal suspend fun awaitGeoJsonUpdates() {
    geoJsonCoordinators.values.toList().forEach { it.awaitLatest() }
    requireCurrent()
  }

  /**
   * Returns the cluster expansion zoom for [feature].
   *
   * @return null if the feature has no cluster ID, the source is unavailable or does not cluster
   *   its data, or the engine reports that the cluster no longer exists.
   * @throws StyleHandleException wrapping any other engine failure.
   */
  suspend fun clusterExpansionZoom(
    sourceId: String,
    feature: Feature<*, JsonObject?>,
  ): Double? =
    queryCluster(sourceId, feature, "expansion zoom") { map, clusterId ->
        map.getClusterExpansionZoom(sourceId, clusterId)
      }
      ?.toDouble()

  suspend fun clusterChildren(
    sourceId: String,
    feature: Feature<*, JsonObject?>,
  ): FeatureCollection<Geometry, JsonObject?>? =
    queryClusterFeatures(sourceId, feature, "children") { map, clusterId ->
      map.getClusterFeatures(sourceId, clusterId, ClusterFeatureSelection.Children)
    }

  suspend fun clusterLeaves(
    sourceId: String,
    feature: Feature<*, JsonObject?>,
    limit: Int,
    offset: Int,
  ): FeatureCollection<Geometry, JsonObject?>? =
    queryClusterFeatures(sourceId, feature, "leaves") { map, clusterId ->
      map.getClusterFeatures(
        sourceId,
        clusterId,
        ClusterFeatureSelection.Leaves(
          ClusterLeafPage(limit = limit.toUInt(), offset = offset.toUInt()),
        ),
      )
    }

  /** The map for a feature query, or null when no target has drawn a frame yet. */
  private fun readyMap(): MapHandle? {
    requireCurrent()
    if (!isRenderReady()) {
      MapLog.d { "Ignoring a render query: no target is ready yet" }
      return null
    }
    return map
  }

  /**
   * Runs one cluster query against the map. Returns null when the feature carries no cluster id,
   * when no target is attached yet, when the source has no such cluster, or when the source doesn't
   * cluster.
   *
   * @throws StyleHandleException wrapping any other engine failure.
   */
  private suspend fun <T> queryCluster(
    sourceId: String,
    feature: Feature<*, JsonObject?>,
    what: String,
    query: (MapHandle, UInt) -> Completion<T>,
  ): T? {
    val clusterId = feature.clusterIdOrNull() ?: return null
    val ready = readyMap() ?: return null
    return try {
      query(ready, clusterId).await()
    } catch (error: MaplibreException) {
      when (error.status) {
        // No such source or cluster in the latest render, or a source that doesn't cluster.
        Status.NOT_FOUND,
        Status.INVALID_ARGUMENT -> {
          MapLog.w { "Cluster $what query in source '$sourceId': ${error.diagnostic}" }
          null
        }
        // A target that detached during the query has nothing to answer with.
        Status.INVALID_STATE,
        Status.TARGET_LOST -> null
        else ->
          throw StyleHandleException(
            "Cluster $what query failed in source '$sourceId': ${error.message}",
            error,
          )
      }
    }
  }

  private suspend fun queryClusterFeatures(
    sourceId: String,
    feature: Feature<*, JsonObject?>,
    what: String,
    query: (MapHandle, UInt) -> Completion<String>,
  ): FeatureCollection<Geometry, JsonObject?>? {
    val result = queryCluster(sourceId, feature, what, query) ?: return null
    return withContext(Dispatchers.Default) {
      FeatureCollection.fromJsonOrNull<Geometry, JsonObject?>(result)
    }
      ?: run {
        MapLog.w { "Cluster $what query in source '$sourceId' returned no feature collection" }
        null
      }
  }

  /**
   * Captures [state] on the caller; the returned command merges it into one feature's state. A null
   * value drops that key. Run it on main after checking the source installation identity.
   * Preparation does not call the engine.
   */
  fun prepareFeatureStateUpdate(
    sourceId: String,
    sourceLayerId: String?,
    featureId: String,
    state: JsonObject,
  ): () -> Unit {
    val json = state.toString()
    val selector = featureStateSelector(sourceId, sourceLayerId, featureId)
    return { post("Feature state in source '$sourceId'") { it.setFeatureState(selector, json) } }
  }

  suspend fun featureState(
    sourceId: String,
    sourceLayerId: String?,
    featureId: String,
  ): JsonObject =
    Json.parseToJsonElement(
        query { it.getFeatureState(featureStateSelector(sourceId, sourceLayerId, featureId)) },
      )
      .jsonObject

  fun removeFeatureState(
    sourceId: String,
    sourceLayerId: String?,
    featureId: String,
    stateKey: String?,
  ) {
    post("Feature state in source '$sourceId'") {
      it.removeFeatureState(featureStateSelector(sourceId, sourceLayerId, featureId, stateKey))
    }
  }

  fun resetFeatureStates(sourceId: String, sourceLayerId: String?) {
    post("Feature state in source '$sourceId'") {
      it.removeFeatureState(featureStateSelector(sourceId, sourceLayerId))
    }
  }

  /**
   * Queries the features a source has loaded, whether or not they are drawn.
   *
   * @param filter a style-spec filter expression, or null to match every feature.
   * @return empty when the style has unloaded, nothing has rendered yet, or no render session is
   *   attached.
   */
  suspend fun querySourceFeatures(
    sourceId: String,
    sourceLayerIds: Set<String>,
    filter: JsonElement?,
  ): List<Feature<Geometry, JsonObject?>> {
    if (sourceLayerIds.isEmpty()) return emptyList()
    val options =
      SourceFeatureQueryOptions(
        sourceLayerIds = sourceLayerIds.toList(),
        filter = filter?.toString(),
      )
    val ready = readyMap() ?: return emptyList()
    val result =
      try {
        ready.querySourceFeatures(sourceId, options).await()
      } catch (error: MaplibreException) {
        // A target that detached or lost its surface during the query has nothing to answer with.
        if (error.status == Status.INVALID_STATE || error.status == Status.TARGET_LOST) {
          return emptyList()
        }
        throw error
      }
    return withContext(Dispatchers.Default) { result.toGeoJsonFeatures() }
  }

  /** Adds a complete layer object directly below [beforeLayerId], or on top when that is empty. */
  fun addLayer(layer: JsonObject, beforeLayerId: String): StyleCommand = command {
    it.addStyleLayerJson(layer.toString(), beforeLayerId)
  }

  fun removeLayer(layerId: String): StyleCommand = command {
    it.removeStyleLayer(layerId)
  }

  /** Moves a layer directly below [beforeLayerId], or to the top when that ID is empty. */
  fun moveLayer(layerId: String, beforeLayerId: String): StyleCommand = command {
    it.moveStyleLayer(layerId, beforeLayerId)
  }

  /**
   * Sets one layout, paint, or root property, such as `filter` or `minzoom`, on a layer that is
   * already in the style. A value the engine rejects keeps the previous value and is logged.
   */
  fun setLayerProperty(layerId: String, name: String, value: JsonElement) {
    write("Layer '$layerId' property '$name'", value) {
      it.setStyleLayerProperty(layerId, name, value.toString())
    }
  }

  /**
   * Applies a batch of layer property writes in order. A write the engine rejects is logged and
   * skipped: it does not fail the remaining writes.
   */
  fun setLayerProperties(writes: List<LayerPropertyWrite>) {
    writes.forEach { setLayerProperty(it.layerId, it.name, it.value) }
  }

  /** @return null if the layer has no value for [name]. */
  suspend fun layerProperty(layerId: String, name: String): JsonElement? =
    when (name) {
      "id",
      "type" -> (query { it.getStyleLayerJson(layerId) }?.toJsonElement() as? JsonObject)?.get(name)
      else -> query { it.getStyleLayerProperty(layerId, name) }?.toJsonElement()
    }

  /** An unset native duration applies paint changes instantly, so it reads as zero. */
  suspend fun transition(): TransitionOptions? =
    parseTransitionOptions(
      query { it.getStyleRootProperty("transition") }?.toJsonElement() as? JsonObject,
    )

  /** Replaces the loaded style's global transition. */
  fun setTransition(options: TransitionOptions) {
    val json = options.toTransitionJson().toString()
    write("The style transition") { it.setStyleRootProperty("transition", json) }
  }

  suspend fun globalState(): JsonObject? =
    Json.parseToJsonElement(query { it.getGlobalState() }).jsonObject

  /** Writes global state. JSON null restores the root default, or null if absent. */
  fun setGlobalStateProperty(name: String, value: JsonElement) {
    val json = value.toString()
    write("Global state '$name'", value) { it.setGlobalStateProperty(name, json) }
  }

  suspend fun lightProperty(name: String): JsonElement? = rootObjectProperty("light", name)

  /**
   * Replaces the style light. A property absent from [light] returns to its spec default; a null
   * [light] restores the default light. An engine refusal leaves the previous light in place.
   */
  fun setLight(light: JsonObject?) {
    val json = (light ?: JsonNull).toString()
    write("The light", light) { it.setStyleRootProperty("light", json) }
  }

  suspend fun skyProperty(name: String): JsonElement? = rootObjectProperty("sky", name)

  /**
   * Replaces the style sky. A property absent from [sky] returns to its spec default; a null [sky]
   * removes the sky. An engine refusal leaves the previous sky in place.
   */
  fun setSky(sky: JsonObject?) {
    val json = (sky ?: JsonNull).toString()
    write("The sky", sky) { it.setStyleRootProperty("sky", json) }
  }

  suspend fun projectionProperty(name: String): JsonElement? =
    rootObjectProperty("projection", name)

  /**
   * Replaces the style projection. A property absent from [projection] returns to its spec default;
   * a null [projection] restores the default projection. An engine refusal leaves the previous
   * projection in place.
   */
  fun setProjection(projection: JsonObject?) {
    val json = (projection ?: JsonNull).toString()
    write("The projection", projection) { it.setStyleRootProperty("projection", json) }
  }

  suspend fun terrainProperty(name: String): JsonElement? = rootObjectProperty("terrain", name)

  /**
   * Replaces the style terrain, or removes it when [terrain] is null. An engine refusal leaves the
   * previous terrain in place.
   */
  fun setTerrain(terrain: JsonObject?) {
    val json = (terrain ?: JsonNull).toString()
    write("The terrain", terrain) { it.setStyleRootProperty("terrain", json) }
  }

  /** The engine reads a root object with only the properties it sets. */
  private suspend fun rootObjectProperty(root: String, name: String): JsonElement? =
    (query { it.getStyleRootProperty(root) }?.toJsonElement() as? JsonObject)?.get(name)
}

private fun parseSourcesJson(json: String): Map<String, JsonObject> =
  Json.parseToJsonElement(json)
    .jsonObject
    .mapNotNull { (id, value) ->
      (value as? JsonObject)?.let { id to it }
    }
    .toMap()

private fun parseTransitionOptions(obj: JsonObject?): TransitionOptions =
  TransitionOptions(
    duration = obj?.transitionMillis("duration") ?: Duration.ZERO,
    delay = obj?.transitionMillis("delay") ?: Duration.ZERO,
  )
