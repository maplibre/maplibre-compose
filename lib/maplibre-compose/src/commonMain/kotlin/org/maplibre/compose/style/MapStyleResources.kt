package org.maplibre.compose.style

import androidx.compose.runtime.Stable
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyNullableBoolean
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.expression.value.ProjectionValue
import org.maplibre.compose.layer.LayerHandle
import org.maplibre.compose.source.CustomGeometrySource
import org.maplibre.compose.source.CustomGeometrySourceHandle
import org.maplibre.compose.source.CustomVectorTileSource
import org.maplibre.compose.source.CustomVectorTileSourceHandle
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.GeoJsonSourceHandle
import org.maplibre.compose.source.ImageSource
import org.maplibre.compose.source.ImageSourceHandle
import org.maplibre.compose.source.MutableCustomGeometrySourceHandle
import org.maplibre.compose.source.MutableCustomVectorTileSourceHandle
import org.maplibre.compose.source.MutableGeoJsonSourceHandle
import org.maplibre.compose.source.MutableImageSourceHandle
import org.maplibre.compose.source.MutableRasterDemTileSourceHandle
import org.maplibre.compose.source.MutableRasterTileSourceHandle
import org.maplibre.compose.source.MutableSourceHandle
import org.maplibre.compose.source.MutableVectorTileSourceHandle
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.source.RasterDemTileSourceHandle
import org.maplibre.compose.source.RasterTileSource
import org.maplibre.compose.source.RasterTileSourceHandle
import org.maplibre.compose.source.Source
import org.maplibre.compose.source.SourceHandle
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.compose.source.VectorTileSourceHandle

/** Provides lookup, iteration, and structural commands for the current loaded sources. */
@Stable
public class StyleSources internal constructor(private val style: MapStyleState) :
  Iterable<SourceHandle> {
  /**
   * Returns the current generation's handle for [id], or null when unavailable or absent. A source
   * whose style-spec type has no handle interface in this version, such as a video source, has a
   * handle that implements only [SourceHandle].
   */
  public operator fun get(id: String): SourceHandle? = style.sourceHandle(id)

  /**
   * Returns the current handle with [source]'s ID, or null while absent or no style is ready. A
   * remembered source is installed only while a declared layer references it. Look up a new handle
   * after a base-style reload or source replacement.
   */
  public operator fun get(source: Source): SourceHandle? = get(source.id)

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: GeoJsonSource): GeoJsonSourceHandle? =
    get(source.id) as? GeoJsonSourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: ImageSource): ImageSourceHandle? =
    get(source.id) as? ImageSourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: VectorTileSource): VectorTileSourceHandle? =
    get(source.id) as? VectorTileSourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: RasterTileSource): RasterTileSourceHandle? =
    get(source.id) as? RasterTileSourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: RasterDemTileSource): RasterDemTileSourceHandle? =
    get(source.id) as? RasterDemTileSourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: CustomGeometrySource): CustomGeometrySourceHandle? =
    get(source.id) as? CustomGeometrySourceHandle

  /** Returns the current handle with [source]'s ID and type, or null while unavailable. */
  public operator fun get(source: CustomVectorTileSource): CustomVectorTileSourceHandle? =
    get(source.id) as? CustomVectorTileSourceHandle

  /**
   * Adds [source] to the loaded style and returns its handle once the engine has added it. The
   * engine orders the addition after earlier commands. This call does not wait for a frame.
   *
   * @return the handle, or null if no style is ready or the loaded style changes before the source
   *   is added. Nothing is added to the new style, and a warning is logged.
   * @throws StyleHandleException if the engine rejects the source.
   * @throws IllegalStateException if the loaded style already has a source with [source]'s ID, the
   *   style content declares it, or the map is closed.
   */
  public suspend fun add(source: Source): MutableSourceHandle? =
    style.owner.resourceCommands.add(source)

  /** [add] for a GeoJSON source. */
  public suspend fun add(source: GeoJsonSource): MutableGeoJsonSourceHandle? =
    add(source as Source) as MutableGeoJsonSourceHandle?

  /** [add] for an image source. */
  public suspend fun add(source: ImageSource): MutableImageSourceHandle? =
    add(source as Source) as MutableImageSourceHandle?

  /** [add] for a vector tile source. */
  public suspend fun add(source: VectorTileSource): MutableVectorTileSourceHandle? =
    add(source as Source) as MutableVectorTileSourceHandle?

  /** [add] for a raster tile source. */
  public suspend fun add(source: RasterTileSource): MutableRasterTileSourceHandle? =
    add(source as Source) as MutableRasterTileSourceHandle?

  /** [add] for a raster DEM tile source. */
  public suspend fun add(source: RasterDemTileSource): MutableRasterDemTileSourceHandle? =
    add(source as Source) as MutableRasterDemTileSourceHandle?

  /** [add] for a custom geometry source. */
  public suspend fun add(source: CustomGeometrySource): MutableCustomGeometrySourceHandle? =
    add(source as Source) as MutableCustomGeometrySourceHandle?

  /** [add] for a custom vector tile source. */
  public suspend fun add(source: CustomVectorTileSource): MutableCustomVectorTileSourceHandle? =
    add(source as Source) as MutableCustomVectorTileSourceHandle?

  /** Iterates over the current loaded sources in engine style order. */
  override fun iterator(): Iterator<SourceHandle> = style.sourceHandles().values.iterator()

  override fun toString(): String = "StyleSources(count=${style.sourceHandles().size})"
}

/** Provides lookup and iteration for the current loaded layers. */
@Stable
public class StyleLayers internal constructor(private val style: MapStyleState) :
  Iterable<LayerHandle> {
  /** Returns the current generation's handle for [id], or null when unavailable or absent. */
  public operator fun get(id: String): LayerHandle? = style.layerHandle(id)

  /** Iterates over the current loaded layers from bottom to top. */
  override fun iterator(): Iterator<LayerHandle> = style.layerHandles().values.iterator()

  override fun toString(): String = "StyleLayers(count=${style.layerHandles().size})"
}

/**
 * Provides structural commands for style images in the current loaded-style generation.
 *
 * Writes do nothing and log a warning if no style is ready. They throw [IllegalStateException] if
 * composition declares the image ID or the map state is closed.
 */
@Stable
public class StyleImages internal constructor(private val style: MapStyleState) {
  /**
   * Enqueues [image], replacing [id] in place. Preparation owns the pixels before submission. A
   * successful replacement expires old handles; a rejected write keeps the previous image and its
   * handles, and is logged. Images declared by style content cannot be overwritten. Writes are
   * submitted inline and the engine applies them in submission order.
   */
  public fun set(id: String, image: ResolvedStyleImage) {
    setAll(mapOf(id to image))
  }

  /** Submits an ordered batch. Each image succeeds or fails independently. */
  public fun setAll(images: Map<String, ResolvedStyleImage>) {
    style.owner.resourceCommands.set(images)
  }

  /** Submits removal of [id] in the current loaded style. Engine rejections are logged. */
  public fun remove(id: String) {
    style.owner.resourceCommands.removeImage(id)
  }

  /** Queries the engine after earlier resource commands; null means absent or unavailable. */
  public suspend operator fun get(id: String): StyleImageHandle? =
    style.owner.resourceCommands.image(id)

  override fun toString(): String = "StyleImages(style=$style)"
}

/**
 * Provides the global transition of the current loaded-style generation.
 *
 * A base-style reload replaces the transition with the one that the new style declares unless
 * [StyleOptions.transition] or [StyleOptions.placementTransitions] overrides it. A still snapshot
 * ignores the duration and delay.
 *
 * On Android, the system animator duration scale multiplies the transition that [set] writes. A
 * transition that the style JSON declares keeps its timing.
 */
@Stable
public class StyleTransition internal constructor(private val style: MapStyleState) {
  /**
   * Returns the loaded style's transition, or null while no style is ready.
   *
   * The reported timing is the engine's: a transition that [set] wrote is under the animator
   * duration scale of the time it was written.
   */
  public suspend fun get(): TransitionOptions? = style.transitionOptions()

  /**
   * Replaces the loaded style's transition. Does nothing and logs a warning while no style is
   * ready.
   *
   * @throws IllegalStateException if [StyleOptions.transition] declares the transition or the map
   *   state is closed.
   */
  public fun set(options: TransitionOptions) {
    style.setTransitionOptions(options)
  }

  /**
   * Returns whether symbol placement changes cross-fade, or null while no style is ready.
   *
   * The cross-fade is engine behavior outside the style spec.
   */
  @IntentionallyNullableBoolean(
    reason = ExemptionReason.API_DESIGN,
    description =
      "Null indicates that no style is ready yet, matching the other StyleTransition queries.",
  )
  public suspend fun placementTransitions(): Boolean? = style.placementTransitions()

  /**
   * Sets whether symbol placement changes cross-fade. A cleared cross-fade applies placement
   * changes to the next rendered frame, which suits features that move at pointer frequency.
   *
   * Does nothing and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.placementTransitions] declares this setting or
   *   the map state is closed.
   */
  public fun setPlacementTransitions(enabled: Boolean) {
    style.setPlacementTransitions(enabled)
  }

  override fun toString(): String = "StyleTransition(style=$style)"
}

/**
 * Provides the light of the current loaded-style generation.
 *
 * A base-style reload replaces the light with the one that the new style declares unless
 * [StyleOptions.light] overrides it.
 *
 * [set] does not wait for the engine to apply the light. A light the engine rejects is logged, and
 * the style keeps its previous light. Writes throw [IllegalStateException] if [StyleOptions.light]
 * is set.
 */
@Stable
public class StyleLight internal constructor(private val style: MapStyleState) {
  /**
   * Returns the value of the style spec's light property [name], such as `anchor` or `color`, or
   * null when the style sets no value or no style is ready.
   */
  public suspend fun getProperty(name: String): JsonElement? = style.lightProperty(name)

  /**
   * Replaces the loaded style's light with [light]. Does nothing and logs a warning while no style
   * is ready.
   *
   * @throws IllegalStateException if [StyleOptions.light] is set or the map state is closed.
   */
  public fun set(light: Light) {
    style.setLight(light)
  }

  /**
   * Replaces the loaded style's light starting from [from] and applying [block]. Does nothing and
   * logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.light] is set or the map state is closed.
   */
  public fun set(
    from: Light = Light.Standard,
    block: Light.Builder.() -> Unit,
  ) {
    style.setLight(Light(from, block))
  }

  override fun toString(): String = "StyleLight(style=$style)"
}

/**
 * Provides the sky of the current loaded-style generation.
 *
 * A base-style reload replaces the sky with the one that the new style declares unless
 * [StyleOptions.sky] overrides it.
 *
 * [set] and [clear] do not wait for the engine to apply the sky. A sky the engine rejects is
 * logged, and the style keeps its previous sky. Writes throw [IllegalStateException] if
 * [StyleOptions.sky] is set.
 */
@Stable
public class StyleSky internal constructor(private val style: MapStyleState) {
  /**
   * Returns the value of the style spec's sky property [name], such as `sky-color`, or null when
   * the style sets no value or no style is ready.
   */
  public suspend fun getProperty(name: String): JsonElement? = style.skyProperty(name)

  /**
   * Replaces the loaded style's sky with [sky], or removes it when [sky] is [Sky.None]. Does
   * nothing and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.sky] is set or the map state is closed.
   */
  public fun set(sky: Sky) {
    style.setSky(sky)
  }

  /**
   * Replaces the loaded style's sky starting from [from] and applying [block]. Does nothing and
   * logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.sky] is set or the map state is closed.
   */
  public fun set(
    from: Sky = Sky.Standard,
    block: Sky.Builder.() -> Unit,
  ) {
    style.setSky(Sky(from, block))
  }

  /**
   * Removes the loaded style's sky. Does nothing and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.sky] is set or the map state is closed.
   */
  public fun clear() {
    style.setSky(Sky.None)
  }

  override fun toString(): String = "StyleSky(style=$style)"
}

/**
 * Provides the projection of the current loaded-style generation.
 *
 * A base-style reload replaces the projection with the one that the new style declares unless
 * [StyleOptions.projection] overrides it.
 *
 * [set] does not wait for the engine to apply the projection. A projection the engine rejects is
 * logged, and the style keeps its previous projection. Writes throw [IllegalStateException] if
 * [StyleOptions.projection] is set.
 */
@Stable
public class StyleProjection internal constructor(private val style: MapStyleState) {
  /**
   * Returns the value of the style spec's projection property [name], which is `type`, or null when
   * the style sets no value or no style is ready.
   */
  public suspend fun getProperty(name: String): JsonElement? = style.projectionProperty(name)

  /**
   * Replaces the loaded style's projection with [projection]. Does nothing and logs a warning while
   * no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.projection] is set or the map state is closed.
   */
  public fun set(projection: Projection) {
    style.setProjection(projection)
  }

  /**
   * Replaces the loaded style's projection with [type]. Does nothing and logs a warning while no
   * style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.projection] is set or the map state is closed.
   */
  public fun set(type: Expression<ProjectionValue>) {
    style.setProjection(Projection(type))
  }

  /**
   * Replaces the loaded style's projection with [type]. Does nothing and logs a warning while no
   * style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.projection] is set or the map state is closed.
   */
  public fun set(type: ProjectionType) {
    style.setProjection(Projection(type))
  }

  override fun toString(): String = "StyleProjection(style=$style)"
}

/**
 * Provides the 3D terrain of the current loaded-style generation.
 *
 * A base-style reload replaces the terrain with the one that the new style declares unless
 * [StyleOptions.terrain] overrides it.
 *
 * [set] and [clear] do not wait for the engine to apply the terrain. A terrain the engine rejects
 * is logged, and the style keeps its previous terrain. Writes throw [IllegalStateException] if
 * [StyleOptions.terrain] is set.
 */
@Stable
public class StyleTerrain internal constructor(private val style: MapStyleState) {
  /**
   * Returns the value of the style spec's terrain property [name], such as `source` or
   * `exaggeration`, or null when the style sets no value or no style is ready.
   */
  public suspend fun getProperty(name: String): JsonElement? = style.terrainProperty(name)

  /**
   * Replaces the loaded style's 3D terrain with [terrain], or removes it when [terrain] is
   * [Terrain.None]. The referenced DEM source must already exist in the loaded style. Does nothing
   * and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.terrain] is set or the map state is closed.
   */
  public fun set(terrain: Terrain) {
    style.setTerrain(terrain)
  }

  /**
   * Enables 3D terrain using the raster DEM source [sourceId] and the settings in [block]. Does
   * nothing and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.terrain] is set or the map state is closed.
   */
  public fun set(
    sourceId: String,
    block: Terrain.Builder.() -> Unit = {},
  ) {
    style.setTerrain(Terrain(sourceId, block))
  }

  /**
   * Removes the loaded style's 3D terrain. Does nothing and logs a warning while no style is ready.
   *
   * @throws IllegalStateException if [StyleOptions.terrain] is set or the map state is closed.
   */
  public fun clear() {
    style.clearTerrain()
  }

  override fun toString(): String = "StyleTerrain(style=$style)"
}
