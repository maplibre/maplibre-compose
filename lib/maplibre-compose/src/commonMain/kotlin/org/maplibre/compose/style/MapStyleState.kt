package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.layer.LayerHandle
import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.layer.layerHandle
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.StyleResourceCommands
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.source.SourceHandle
import org.maplibre.compose.source.sourceHandle
import org.maplibre.compose.source.sourceKind
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleMutationException
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.reportRejectedStyleWrite
import org.maplibre.compose.style.internal.scaledBy
import org.maplibre.compose.style.internal.summary
import org.maplibre.compose.style.internal.withScaledTransitions

/**
 * Reports the load state for the desired base style of one logical map.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface StyleLoadState {
  /** No map surface can currently load the desired style. */
  public data object Pending : StyleLoadState

  /** Indicates that the current map surface is loading the desired style. */
  public data object Loading : StyleLoadState

  /**
   * The base style and initial composed content are ready. Ordinary content updates preserve this
   * state; it does not indicate that tiles or animations have finished rendering.
   */
  public data object Ready : StyleLoadState

  /**
   * Loading the style failed, or applying its composed content threw. A source or layer that the
   * engine rejects does not fail the style: it is left out with a warning. A later revision may
   * recover.
   *
   * @property reason The failure message, or `null` when the failure has none. Each URL in it is
   *   shortened to its scheme and host, such as `https://tiles.example.com/…`.
   */
  public data class Failed internal constructor(public val reason: String?) : StyleLoadState
}

/**
 * Keeps [StyleLoadState] open: callers' `when` needs an `else` branch. The library never reports
 * it.
 */
internal data object UnspecifiedStyleLoadState : StyleLoadState

internal interface MapStyleStateOwner {
  fun setBaseStyle(value: BaseStyle)

  fun setStyleOptions(value: StyleOptions)

  val resourceCommands: StyleResourceCommands

  /**
   * Checks a call before it starts.
   *
   * @throws IllegalStateException once the map state or snapshotter has closed, or off the thread
   *   that it requires.
   */
  fun requireOpen()

  /**
   * Returns true while [binding] is the ready loaded style and the owner is open. Every check after
   * a call starts uses this, so a close during the call reads like a style change.
   */
  fun isCurrent(binding: StyleBinding): Boolean

  fun readyLoadedStyle(): StyleBinding?
}

/**
 * Desired and applied style state for one logical map or snapshotter.
 *
 * Call style commands and suspending reads on the runtime's main dispatcher.
 *
 * Once the map state or snapshotter has closed, starting a style command, write, or read throws
 * [IllegalStateException]. A close while a call runs is treated like a style change: the command or
 * write does nothing and logs a warning, and the read returns null.
 */
public class MapStyleState
internal constructor(
  baseStyle: BaseStyle,
  styleOptions: StyleOptions = StyleOptions(),
) {
  /** The map or snapshotter that owns this state, attached right after construction. */
  internal lateinit var owner: MapStyleStateOwner
    private set

  // Desired declarations and published handles are confined to main.
  private var declarations = StyleDeclarations(StyleSnapshot.Empty)

  internal var declaredRevision: StyleSnapshot
    get() = declarations.revision
    set(value) {
      declarations = StyleDeclarations(value)
    }

  internal fun desiredSourceDefinition(id: String): SourceDefinition? =
    declarations.sources[id] ?: owner.resourceCommands.sourceDefinition(id)

  internal fun isSourceWritable(id: String): Boolean = id !in declarations.sources

  internal fun isLayerWritable(id: String): Boolean = id !in declarations.layers

  internal fun isImageWritable(id: String): Boolean = id !in declarations.images

  internal fun requireSourceWritable(id: String) =
    requireWritable("Source", id, isSourceWritable(id))

  internal fun requireLayerWritable(id: String) = requireWritable("Layer", id, isLayerWritable(id))

  internal fun requireImageWritable(id: String) = requireWritable("Image", id, isImageWritable(id))

  internal fun requireLightWritable() =
    check(styleOptions.light == null && declarations.revision.light == null) {
      "Light is declared by StyleOptions"
    }

  internal fun requireSkyWritable() =
    check(styleOptions.sky == null && declarations.revision.sky == null) {
      "Sky is declared by StyleOptions"
    }

  internal fun requireProjectionWritable() =
    check(styleOptions.projection == null && declarations.revision.projection == null) {
      "Projection is declared by StyleOptions"
    }

  internal fun requireTerrainWritable() =
    check(styleOptions.terrain == null && declarations.revision.terrain == null) {
      "Terrain is declared by StyleOptions"
    }

  internal fun requireTransitionWritable() =
    check(styleOptions.transition == null && declarations.revision.transition == null) {
      "Transition is declared by StyleOptions"
    }

  internal fun requirePlacementTransitionsWritable() =
    check(
      styleOptions.placementTransitions == null &&
        declarations.revision.placementTransitions == null,
    ) {
      "Placement transitions are declared by StyleOptions"
    }

  internal fun requireGlobalStateWritable(name: String) =
    check(name !in styleOptions.globalState && name !in declarations.revision.globalState) {
      "Global-state property '$name' is declared by StyleOptions"
    }

  private fun requireWritable(kind: String, id: String, writable: Boolean) {
    check(writable) { "$kind ID '$id' is declared by the style content" }
  }

  internal fun isReadyBinding(binding: StyleBinding): Boolean =
    loadState == StyleLoadState.Ready && isCurrentLoadedStyle(binding)

  private var loadedStyle: StyleBinding? = null
  private var sourcesState: Map<String, SourceHandle> by
    mutableStateOf(emptyMap(), referentialEqualityPolicy())
  private var layersState: Map<String, LayerHandle> by
    mutableStateOf(emptyMap(), referentialEqualityPolicy())
  private var baseStyleState: BaseStyle by mutableStateOf(baseStyle, structuralEqualityPolicy())
  private var styleOptionsState: StyleOptions by
    mutableStateOf(styleOptions, structuralEqualityPolicy())

  internal var styleDeclared: Boolean = false

  /** The desired base style. A change replaces generation-bound resources. */
  public val baseStyle: BaseStyle
    get() = baseStyleState

  /** The desired declarative style-root overrides. */
  public val styleOptions: StyleOptions
    get() = styleOptionsState

  /** Style-level commands, or null when [rememberMapState] owns the base style and options. */
  public val asMutable: MutableMapStyleState?
    get() = if (styleDeclared) null else MutableMapStyleState(this)

  internal fun updateBaseStyle(value: BaseStyle) {
    owner.setBaseStyle(value)
  }

  internal fun updateStyleOptions(value: StyleOptions) {
    owner.setStyleOptions(value)
  }

  private val loadStateState = mutableStateOf<StyleLoadState>(StyleLoadState.Pending)
  internal val loadStates = MutableStateFlow<StyleLoadState>(StyleLoadState.Pending)

  public var loadState: StyleLoadState
    get() = loadStateState.value
    internal set(value) {
      loadStateState.value = value
      loadStates.value = value
    }

  // The base style is left out: a style URL or JSON can contain an access token.
  override fun toString(): String = formatToString("MapStyleState", "loadState" to loadState)

  /** Suspends while a style is loading. Source and layer handles are published when it ends. */
  internal suspend fun awaitLoaded() {
    loadStates.first { it !is StyleLoadState.Loading }
  }

  /** Sources in the current loaded-style generation. */
  public val sources: StyleSources = StyleSources(this)

  /** Layers in the current loaded-style generation. */
  public val layers: StyleLayers = StyleLayers(this)

  /** Style-image commands for the current loaded-style generation. */
  public val images: StyleImages = StyleImages(this)

  /** Global transition of the current loaded-style generation. */
  public val transition: StyleTransition = StyleTransition(this)

  /** Global expression values of the current loaded-style generation. */
  public val globalState: StyleGlobalState = StyleGlobalState(this)

  /** Light of the current loaded-style generation. */
  public val light: StyleLight = StyleLight(this)

  /** Sky of the current loaded-style generation. */
  public val sky: StyleSky = StyleSky(this)

  /** Projection of the current loaded-style generation. */
  public val projection: StyleProjection = StyleProjection(this)

  /** 3D terrain of the current loaded-style generation. */
  public val terrain: StyleTerrain = StyleTerrain(this)

  internal suspend fun globalStateValues(): JsonObject? = readStyle { it.globalState() }

  internal fun setGlobalStateProperty(name: String, value: JsonElement) {
    requireGlobalStateWritable(name)
    mutateStyle("Global state '$name'", value) { it.setGlobalStateProperty(name, value) }
  }

  internal suspend fun transitionOptions(): TransitionOptions? = readStyle { it.transition() }

  internal fun setTransitionOptions(options: TransitionOptions) {
    requireTransitionWritable()
    mutateStyle("The style transition") {
      it.setTransition(options.scaledBy(it.animatorDurationScale))
    }
  }

  internal suspend fun placementTransitions(): Boolean? = readStyle { it.placementTransitions() }

  internal fun setPlacementTransitions(enabled: Boolean) {
    requirePlacementTransitionsWritable()
    mutateStyle("The placement transition setting") { it.setPlacementTransitions(enabled) }
  }

  internal suspend fun lightProperty(name: String): JsonElement? = readStyle {
    it.lightProperty(name)
  }

  internal fun setLight(light: Light) {
    requireLightWritable()
    val value = light.toJson()
    mutateStyle("The light", value) {
      it.setLight(value.withScaledTransitions(it.animatorDurationScale))
    }
  }

  internal suspend fun skyProperty(name: String): JsonElement? = readStyle { it.skyProperty(name) }

  internal fun setSky(sky: Sky?) {
    requireSkyWritable()
    val value = sky?.toJson()
    mutateStyle("The sky", value) {
      it.setSky(value?.withScaledTransitions(it.animatorDurationScale))
    }
  }

  internal suspend fun projectionProperty(name: String): JsonElement? = readStyle {
    it.projectionProperty(name)
  }

  internal fun setProjection(projection: Projection) {
    requireProjectionWritable()
    val value = projection.toJson()
    mutateStyle("The projection", value) { it.setProjection(value) }
  }

  internal suspend fun terrainProperty(name: String): JsonElement? = readStyle {
    it.terrainProperty(name)
  }

  internal fun setTerrain(terrain: Terrain) {
    requireTerrainWritable()
    val value = terrain.toJson()
    mutateStyle("The terrain", value) { it.setTerrain(value) }
  }

  internal fun clearTerrain() {
    requireTerrainWritable()
    mutateStyle("The terrain") { it.setTerrain(null) }
  }

  /** Ordered read from the ready style; an expired binding has no result. */
  private suspend fun <T> readStyle(read: suspend (StyleBinding) -> T?): T? {
    owner.requireOpen()
    val current = readyLoadedStyle() ?: return null
    return operationGuard(current).read({ true }) { read(current) }
  }

  /** Submits a write inline on main, or logs that no style is ready. */
  private fun mutateStyle(
    target: String,
    value: JsonElement? = null,
    mutate: (StyleBinding) -> Unit,
  ) {
    owner.requireOpen()
    val current = readyLoadedStyle()
    if (current == null) {
      MapLog.w { "$target was not written: no style is ready" }
      return
    }
    try {
      mutate(current)
    } catch (error: StyleMutationException) {
      reportRejectedStyleWrite(target, value, error)
    }
  }

  internal fun forgetSourceHandle(id: String) {
    sourcesState = sourcesState - id
  }

  internal fun sourceHandle(id: String): SourceHandle? {
    if (readyLoadedStyle() == null) return null
    return sourcesState[id]
  }

  internal fun layerHandle(id: String): LayerHandle? {
    if (readyLoadedStyle() == null) return null
    return layersState[id]
  }

  internal fun readyLoadedStyle(): StyleBinding? {
    // Read here as well as in the owner, so snapshot observers track the load state even while no
    // style is loaded.
    if (loadState != StyleLoadState.Ready) return null
    return owner.readyLoadedStyle()
  }

  internal fun attach(owner: MapStyleStateOwner) {
    this.owner = owner
  }

  internal fun setBaseStyleState(value: BaseStyle) {
    baseStyleState = value
  }

  internal fun setStyleOptionsState(value: StyleOptions) {
    styleOptionsState = value
  }

  internal fun updateLoadedStyle(style: StyleBinding?) {
    declaredRevision = StyleSnapshot.Empty
    publishedResources = null
    loadedStyle = style
    sourcesState = emptyMap()
    layersState = emptyMap()
  }

  internal fun invalidateLoadedStyle() {
    declaredRevision = StyleSnapshot.Empty
    publishedResources = null
    loadedStyle?.invalidate()
    loadedStyle = null
    sourcesState = emptyMap()
    layersState = emptyMap()
  }

  internal fun isCurrentLoadedStyle(style: StyleBinding): Boolean = loadedStyle === style

  internal fun currentLoadedStyle(): StyleBinding? = loadedStyle

  /** Builds the resources of [current] from what main submitted to it. */
  internal fun resources(current: StyleBinding): LoadedStyleResources {
    val sourceMetadata =
      current.contents.sources.mapValues { (id, entry) ->
        val definition = desiredSourceDefinition(id)
        LoadedSourceMetadata(
          identity = current.identity.sources.get(id),
          kind = entry.kind,
          attributionHtml = entry.attributionHtml,
          composed = definition != null,
        )
      }
    val layerMetadata =
      current.contents.layers.associate { summary ->
        summary.id to LoadedLayerMetadata(current.identity.layers.get(summary.id), summary)
      }
    return LoadedStyleResources(current, sourceMetadata, layerMetadata)
  }

  /**
   * Reads the engine's metadata for source [id], such as attribution from TileJSON that arrived
   * after the source was added, and publishes it while [current] is still the loaded style.
   */
  internal suspend fun refreshSource(current: StyleBinding, id: String) {
    val entry = current.contents.sources[id] ?: return
    val source = current.getSource(id) ?: return
    if (!isCurrentLoadedStyle(current) || !current.isLoaded) return
    if (current.contents.sources[id] !== entry) return
    current.contents.updateSource(id, source, desiredSourceDefinition(id))
    publish(current)
  }

  /** [refreshSource] for every source, in one ordered read. */
  internal suspend fun refreshSources(current: StyleBinding) {
    val entries = current.contents.sources.toMap()
    val sources = current.sources()
    if (!isCurrentLoadedStyle(current) || !current.isLoaded) return
    entries.forEach { (id, entry) ->
      val source = sources[id] ?: return@forEach
      if (current.contents.sources[id] === entry) {
        current.contents.updateSource(id, source, desiredSourceDefinition(id))
      }
    }
    publish(current)
  }

  private var publishedResources: LoadedStyleResources? = null

  /** Republishes the handles of [current] after an imperative write, once they are published. */
  internal fun publish(current: StyleBinding) {
    if (publishedResources?.binding === current && current.isLoaded) {
      updateResources(resources(current))
    }
  }

  /** Builds and publishes handles on the state owner, reusing unchanged resource identities. */
  internal fun updateResources(resources: LoadedStyleResources) {
    val current = resources.binding
    current.identity.sources.retain(resources.sources.keys)
    current.identity.layers.retain(resources.layers.keys)
    val previous = publishedResources?.takeIf { it.binding === current }
    val sources =
      resources.sources
        .mapNotNull { (id, metadata) ->
          val kind = metadata.kind ?: return@mapNotNull null
          val handle =
            sourcesState[id]?.takeIf { previous?.sources?.get(id) == metadata }
              ?: current.sourceHandle(
                id = id,
                kind = kind,
                attributionHtml = metadata.attributionHtml,
                currentKind = {
                  if (!current.identity.sources.isCurrent(id, metadata.identity)) null
                  else if (metadata.composed)
                    desiredSourceDefinition(id)?.let { sourceKind(it, null) } ?: kind
                  else kind
                },
                operations = operationGuard(current),
              )
          id to handle
        }
        .toMap()
    val layers =
      resources.layers
        .mapNotNull { (id, metadata) ->
          val summary = metadata.summary ?: return@mapNotNull null
          val handle =
            layersState[id]?.takeIf { previous?.layers?.get(id) == metadata }
              ?: current.layerHandle(
                summary,
                isCurrentResource = { current.identity.layers.isCurrent(id, metadata.identity) },
                operations = operationGuard(current),
              )
          id to handle
        }
        .toMap()
    sourcesState = sources
    layersState = layers
    publishedResources = resources
  }

  internal fun sourceHandles(): Map<String, SourceHandle> =
    if (readyLoadedStyle() == null) emptyMap() else sourcesState

  internal fun layerHandles(): Map<String, LayerHandle> =
    if (readyLoadedStyle() == null) emptyMap() else layersState

  internal fun operationGuard(style: StyleBinding): StyleHandleOperationGuard =
    object : StyleHandleOperationGuard {
      override fun requireOpen() = owner.requireOpen()

      override fun isReady(): Boolean = owner.isCurrent(style)

      override fun post(target: String, isResourceCurrent: () -> Boolean, action: () -> Unit) {
        if (!isReady() || !style.isLoaded) {
          MapLog.w { "$target was not written: the loaded style changed first" }
          return
        }
        if (!isResourceCurrent()) {
          MapLog.w { "$target was not written: it was removed or replaced first" }
          return
        }
        try {
          action()
        } catch (error: StyleMutationException) {
          reportRejectedStyleWrite(target, null, error)
        }
      }

      override suspend fun <T> read(
        isResourceCurrent: () -> Boolean,
        action: suspend () -> T?,
      ): T? {
        fun live() = isReady() && style.isLoaded && isResourceCurrent()
        if (!live()) return null
        val result =
          try {
            action()
          } catch (error: CancellationException) {
            throw error
          } catch (error: Exception) {
            if (live()) throw error
            return null
          }
        return result.takeIf { live() }
      }

      override fun isSourceWritable(id: String): Boolean = this@MapStyleState.isSourceWritable(id)

      override fun isLayerWritable(id: String): Boolean = this@MapStyleState.isLayerWritable(id)

      override fun removeSource(id: String, identity: Any, onRemoved: () -> Unit) =
        owner.resourceCommands.removeSource(id, style, identity, onRemoved)

      override fun requireSourceWritable(id: String) = this@MapStyleState.requireSourceWritable(id)

      override fun requireLayerWritable(id: String) = this@MapStyleState.requireLayerWritable(id)
    }
}

private class StyleDeclarations(val revision: StyleSnapshot) {
  val sources = revision.sources.associateBy { it.id }
  val layers = revision.layers.associate { it.definition.id to it.definition.summary() }
  val images = revision.images.mapTo(mutableSetOf()) { it.id }
}

internal data class LoadedStyleResources(
  val binding: StyleBinding,
  val sources: Map<String, LoadedSourceMetadata>,
  val layers: Map<String, LoadedLayerMetadata>,
)

internal data class LoadedSourceMetadata(
  val identity: Any,
  val kind: String?,
  val attributionHtml: String,
  val composed: Boolean,
)

internal data class LoadedLayerMetadata(val identity: Any, val summary: LayerSummary?)

/**
 * One missing-image resolution, identified by [token] so a stale one cannot evict its successor.
 */
internal class MissingImageResolution(val token: Any, val work: Deferred<Unit>)
