package org.maplibre.compose.source

import kotlin.concurrent.Volatile
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.source.internal.toFilterJson
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleMutationException
import org.maplibre.compose.style.internal.reportRejectedStyleWrite
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry

internal sealed class SourceHandleImpl
protected constructor(
  final override val id: String,
  final override val attributionHtml: String,
  internal val style: StyleBinding,
  private val styleState: MapStyleState,
) : SourceHandle {
  private val resourceIdentity = style.contents.sourceToken(id)
  // Set once a removal through this handle was submitted; using the handle after that is misuse. A
  // source whose removal the engine refuses gets a new handle.
  @Volatile private var removed = false

  override val asMutable: MutableSourceHandle?
    get() = if (begin() && styleState.isSourceWritable(id)) mutableView() else null

  private fun mutableView(): MutableSourceHandle =
    when (this) {
      is GeoJsonSourceHandleImpl -> MutableGeoJsonSourceHandleImpl(this)
      is ImageSourceHandleImpl -> MutableImageSourceHandleImpl(this)
      else -> MutableSourceHandleImpl(this)
    }

  internal suspend fun remove() {
    val identity = resourceIdentity
    if (!begin() || identity == null) {
      MapLog.w { "Source '$id' ignored its removal: the handle has expired" }
      return
    }
    styleState.requireSourceWritable(id)
    styleState.owner.resourceCommands.removeSource(id, style, identity) { removed = true }
  }

  private fun isResourceCurrent(): Boolean =
    resourceIdentity != null && style.contents.sourceToken(id) === resourceIdentity

  private fun isLive(): Boolean = styleState.isStyleLive(style) && isResourceCurrent()

  private fun requireAvailable() {
    styleState.owner.requireOpen()
    check(!removed) { "Source '$id' was removed through this handle" }
  }

  /**
   * Starts an operation and returns whether this handle is live.
   *
   * @throws IllegalStateException when the map is closed, or when [remove] on this handle has
   *   removed the source.
   */
  private fun begin(): Boolean {
    requireAvailable()
    return isLive()
  }

  /** Runs [action] while this handle is live; an expired handle logs and does nothing. */
  protected inline fun write(target: String, action: () -> Unit) {
    if (!begin()) {
      MapLog.w { "Source '$id' ignored $target: the handle has expired" }
      return
    }
    try {
      action()
    } catch (error: StyleMutationException) {
      reportRejectedStyleWrite("Source '$id'", null, error)
    }
  }

  /** Returns null when this handle has expired, including during [action]. */
  internal suspend fun <T> read(action: suspend () -> T?): T? {
    requireAvailable()
    // A close during the read is a style change, not a use after close.
    return styleState.readHandle(style, ::isResourceCurrent, action)
  }

  protected fun writeFeatureState(sourceLayerId: String?, featureId: String, state: JsonObject) {
    write("a feature-state write") {
      style.prepareFeatureStateUpdate(id, sourceLayerId, featureId, state)()
    }
  }

  protected suspend fun readFeatureState(sourceLayerId: String?, featureId: String): JsonObject? =
    read {
      style.featureState(id, sourceLayerId, featureId)
    }

  protected fun clearFeatureState(
    sourceLayerId: String?,
    featureId: String,
    stateKey: String?,
  ) {
    write("a feature-state removal") {
      style.removeFeatureState(id, sourceLayerId, featureId, stateKey)
    }
  }

  protected fun clearFeatureStates(sourceLayerId: String?) {
    write("a feature-state reset") { style.resetFeatureStates(id, sourceLayerId) }
  }

  internal fun definitionOperation(action: () -> Unit) {
    write("a definition write") {
      styleState.requireSourceWritable(id)
      action()
    }
  }
}

internal class GeoJsonSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), GeoJsonSourceHandle {
  override val asMutable: MutableGeoJsonSourceHandle?
    get() = super.asMutable as? MutableGeoJsonSourceHandle

  internal fun setData(data: GeoJsonData) {
    definitionOperation { style.submitGeoJsonData(id, data) }
  }

  override fun isCluster(feature: Feature<*, JsonObject?>): Boolean =
    ClusterIdProperty in feature.properties.orEmpty()

  override suspend fun getClusterExpansionZoom(feature: Feature<*, JsonObject?>): Double? = read {
    style.clusterExpansionZoom(id, feature)
  }

  override suspend fun getClusterChildren(
    feature: Feature<*, JsonObject?>,
  ): FeatureCollection<Geometry, JsonObject?>? = read { style.clusterChildren(id, feature) }

  override suspend fun getClusterLeaves(
    feature: Feature<*, JsonObject?>,
    limit: Int,
    offset: Int,
  ): FeatureCollection<Geometry, JsonObject?>? {
    require(limit >= 0) { "limit must not be negative, was $limit" }
    require(offset >= 0) { "offset must not be negative, was $offset" }
    return read {
      // A limit of 0 asks for no leaves, so the engine has nothing to answer.
      if (limit == 0) FeatureCollection(emptyList())
      else style.clusterLeaves(id, feature, limit, offset)
    }
  }

  override fun setFeatureState(featureId: String, state: JsonObject) {
    writeFeatureState(sourceLayerId = null, featureId, state)
  }

  override suspend fun getFeatureState(featureId: String): JsonObject? =
    readFeatureState(sourceLayerId = null, featureId)

  override fun removeFeatureState(featureId: String, stateKey: String?) {
    clearFeatureState(sourceLayerId = null, featureId, stateKey)
  }

  override fun resetFeatureStates() {
    clearFeatureStates(sourceLayerId = null)
  }
}

internal open class VectorTileSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), VectorTileSourceHandle {
  override suspend fun querySourceFeatures(
    sourceLayerIds: Set<String>,
    predicate: Expression<BooleanValue>,
  ): List<Feature<Geometry, JsonObject?>> = read {
    style.querySourceFeatures(id, sourceLayerIds, predicate.toFilterJson())
  }
    .orEmpty()

  override fun setFeatureState(sourceLayerId: String, featureId: String, state: JsonObject) {
    writeFeatureState(sourceLayerId, featureId, state)
  }

  override suspend fun getFeatureState(sourceLayerId: String, featureId: String): JsonObject? =
    readFeatureState(sourceLayerId, featureId)

  override fun removeFeatureState(
    sourceLayerId: String,
    featureId: String,
    stateKey: String?,
  ) {
    clearFeatureState(sourceLayerId, featureId, stateKey)
  }

  override fun resetFeatureStates(sourceLayerId: String) {
    clearFeatureStates(sourceLayerId)
  }
}

internal class CustomVectorTileSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) :
  VectorTileSourceHandleImpl(id, attributionHtml, style, styleState), CustomVectorTileSourceHandle {
  override fun invalidateBounds(bounds: BoundingBox) {
    write("a bounds invalidation") { style.invalidateCustomSourceRegion(id, bounds) }
  }

  override fun invalidateTile(tile: TileCoordinate) {
    write("a tile invalidation") { style.invalidateCustomSourceTile(id, tile) }
  }
}

internal class CustomGeometrySourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), CustomGeometrySourceHandle {
  override fun invalidateBounds(bounds: BoundingBox) {
    write("a bounds invalidation") { style.invalidateCustomSourceRegion(id, bounds) }
  }

  override fun invalidateTile(tile: TileCoordinate) {
    write("a tile invalidation") { style.invalidateCustomSourceTile(id, tile) }
  }
}

internal class ImageSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), ImageSourceHandle {
  override val asMutable: MutableImageSourceHandle?
    get() = super.asMutable as? MutableImageSourceHandle

  internal fun setBounds(bounds: PositionQuad) {
    definitionOperation {
      style.updateImageSource(
        id,
        coordinates =
          listOf(bounds.topLeft, bounds.topRight, bounds.bottomRight, bounds.bottomLeft),
      )
    }
  }

  internal fun setImage(image: PreparedImage) {
    definitionOperation { style.updateImageSource(id, image = image) }
  }

  internal fun setUri(uri: String) {
    definitionOperation { style.updateImageSource(id, url = uri) }
  }
}

internal class RasterTileSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), RasterTileSourceHandle

internal class RasterDemTileSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState), RasterDemTileSourceHandle

/**
 * A handle for a source whose style-spec type has no public handle interface in this version, such
 * as a video source. It also keeps [SourceHandle] and [MutableSourceHandle] open: callers' `when`
 * needs an `else` branch.
 */
internal class UnmodeledSourceHandleImpl(
  id: String,
  attributionHtml: String,
  style: StyleBinding,
  styleState: MapStyleState,
) : SourceHandleImpl(id, attributionHtml, style, styleState)

/** Builds a handle from the metadata of a published source. */
internal fun StyleBinding.sourceHandle(
  id: String,
  kind: String,
  attributionHtml: String,
  styleState: MapStyleState,
): SourceHandle =
  when (kind) {
    "geojson" -> GeoJsonSourceHandleImpl(id, attributionHtml, this, styleState)
    "custom-vector" -> CustomVectorTileSourceHandleImpl(id, attributionHtml, this, styleState)
    "custom-geometry" -> CustomGeometrySourceHandleImpl(id, attributionHtml, this, styleState)
    "image" -> ImageSourceHandleImpl(id, attributionHtml, this, styleState)
    "raster" -> RasterTileSourceHandleImpl(id, attributionHtml, this, styleState)
    "raster-dem" -> RasterDemTileSourceHandleImpl(id, attributionHtml, this, styleState)
    "vector" -> VectorTileSourceHandleImpl(id, attributionHtml, this, styleState)
    else -> UnmodeledSourceHandleImpl(id, attributionHtml, this, styleState)
  }

private class MutableGeoJsonSourceHandleImpl(val source: GeoJsonSourceHandleImpl) :
  MutableGeoJsonSourceHandle, GeoJsonSourceHandle by source {
  override fun setData(data: GeoJsonData) = source.setData(data)

  override suspend fun remove() = source.remove()
}

private class MutableImageSourceHandleImpl(val source: ImageSourceHandleImpl) :
  MutableImageSourceHandle, ImageSourceHandle by source {
  override fun setBounds(bounds: PositionQuad) = source.setBounds(bounds)

  override fun setImage(image: PreparedImage) = source.setImage(image)

  override fun setUri(uri: String) = source.setUri(uri)

  override suspend fun remove() = source.remove()
}

private class MutableSourceHandleImpl(val source: SourceHandleImpl) :
  MutableSourceHandle, SourceHandle by source {
  override suspend fun remove() = source.remove()
}

internal val SourceHandle.implementation: SourceHandleImpl
  get() =
    when (this) {
      is SourceHandleImpl -> this
      is MutableGeoJsonSourceHandleImpl -> source
      is MutableImageSourceHandleImpl -> source
      is MutableSourceHandleImpl -> source
    }
