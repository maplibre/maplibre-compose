@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.style.internal

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.source.GeometryTileProvider
import org.maplibre.compose.source.VectorTileProvider

/** A source installed in exactly one loaded-style generation. */
internal class SourceInstallation(
  private val style: StyleBinding,
  definition: SourceDefinition,
) {
  private val current = AtomicReference(definition)
  private val forwardingGeometryProvider = GeometryTileProvider { tile ->
    (current.load() as SourceDefinition.CustomGeometry).provider.loadTile(tile)
  }
  private val forwardingVectorProvider = VectorTileProvider { tile ->
    (current.load() as SourceDefinition.CustomVector).provider.loadTile(tile)
  }

  val id: String = definition.id
  val definition: SourceDefinition
    get() = current.load()

  /** The engine's outcome for adding this source. */
  val added: StyleCommand = style.addSource(definition.forInstallation())

  fun update(definition: SourceDefinition) {
    style.requireCurrent()
    require(definition.id == id) { "A source handle cannot change resource identity" }
    val previousDefinition = current.load()
    if (definition == previousDefinition) return
    when {
      previousDefinition is SourceDefinition.GeoJson && definition is SourceDefinition.GeoJson -> {
        require(previousDefinition.options == definition.options) {
          "GeoJSON source options cannot change without replacing source '$id'"
        }
        style.submitGeoJsonData(id, definition.data)
      }
      previousDefinition is SourceDefinition.Image && definition is SourceDefinition.Image -> {
        val coordinates = definition.coordinates.takeIf { it != previousDefinition.coordinates }
        val mediaChanged =
          previousDefinition.image != definition.image || previousDefinition.url != definition.url
        val image = if (mediaChanged) definition.image else null
        val url = if (mediaChanged && definition.image == null) definition.url.orEmpty() else null
        if (coordinates != null || image != null || url != null) {
          style.updateImageSource(id, url = url, coordinates = coordinates, image = image)
        }
      }
      previousDefinition is SourceDefinition.CustomGeometry &&
        definition is SourceDefinition.CustomGeometry -> {
        require(previousDefinition.options == definition.options) {
          "Custom geometry source options cannot change without replacing source '$id'"
        }
      }
      previousDefinition is SourceDefinition.CustomVector &&
        definition is SourceDefinition.CustomVector -> {
        require(previousDefinition.options == definition.options) {
          "Custom vector source options cannot change without replacing source '$id'"
        }
      }
      else -> error("Source '$id' changed type or immutable options while it was installed")
    }
    current.store(definition)
  }

  fun remove(): StyleCommand {
    style.requireCurrent()
    style.identity.sources.remove(id)
    return style.removeSource(id)
  }

  private fun SourceDefinition.forInstallation(): SourceDefinition =
    when (this) {
      is SourceDefinition.CustomGeometry -> copy(provider = forwardingGeometryProvider)
      is SourceDefinition.CustomVector -> copy(provider = forwardingVectorProvider)
      else -> this
    }
}

/**
 * A layer installed in exactly one loaded-style generation. The animator duration scale scales the
 * layer's paint transitions for the engine; a changed scale rewrites them on the next update.
 */
internal class LayerInstallation(
  private val style: StyleBinding,
  definition: LayerDefinition,
  beforeLayerId: String,
  animatorDurationScale: Float = 1f,
) {
  val id: String = definition.id
  var definition: LayerDefinition = definition
    private set

  private var durationScale = animatorDurationScale
  private var current = definition.resolveFor(animatorDurationScale)

  /** The engine's outcome for adding this layer. */
  val added: StyleCommand

  init {
    style.requireCurrent()
    added = style.addLayer(current, beforeLayerId)
  }

  /**
   * Applies the property writes that bring the installed layer from its current definition to
   * [definition], as one batch. A rejected write is the engine keeping the previous value, so
   * [current] advances regardless.
   */
  fun update(definition: LayerDefinition, animatorDurationScale: Float = 1f) {
    style.requireCurrent()
    require(definition.id == id) { "A layer handle cannot change resource identity" }
    if (definition == this.definition && animatorDurationScale == durationScale) return
    val next = definition.resolveFor(animatorDurationScale)
    if (next == current) {
      this.definition = definition
      durationScale = animatorDurationScale
      return
    }
    val writes = layerPropertyWrites(id, current, next)
    style.setLayerProperties(writes)
    current = next
    this.definition = definition
    durationScale = animatorDurationScale
  }

  fun remove(): StyleCommand {
    style.requireCurrent()
    style.identity.layers.remove(id)
    return style.removeLayer(id)
  }

  fun move(beforeLayerId: String): StyleCommand {
    style.requireCurrent()
    return style.moveLayer(id, beforeLayerId)
  }

  /** Describes this layer in a warning about a write the engine rejected. */
  fun describe(): String =
    "Layer '$id' of type '${definition.type}'" +
      (definition.sourceId?.let { " over source '$it'" } ?: "")
}

/** One layer property change in a reconciled revision. */
internal data class LayerPropertyWrite(
  val layerId: String,
  val name: String,
  val value: JsonElement,
)

/**
 * The property writes that bring layer [layerId] from the layer object [previous] to [next]: every
 * layout, paint, and root property whose value differs, with a removed property set to the value
 * that clears it. Within each section, a transition goes before the value it times, so an engine
 * that updates between the two writes animates the new value with the new timing.
 */
internal fun layerPropertyWrites(
  layerId: String,
  previous: JsonObject,
  next: JsonObject,
): List<LayerPropertyWrite> = buildList {
  fun collect(previous: JsonObject?, next: JsonObject?, clear: (String) -> JsonElement) {
    val names = previous.orEmpty().keys + next.orEmpty().keys
    names
      .sortedByDescending { it.endsWith(TransitionSuffix) }
      .forEach { name ->
        val oldValue = previous?.get(name)
        val newValue = next?.get(name)
        if (oldValue != newValue) add(LayerPropertyWrite(layerId, name, newValue ?: clear(name)))
      }
  }
  collect(previous["layout"] as? JsonObject, next["layout"] as? JsonObject) { JsonNull }
  collect(previous["paint"] as? JsonObject, next["paint"] as? JsonObject) { name ->
    // MapLibre Native rejects a null paint transition and keeps the previous one.
    if (name.endsWith(TransitionSuffix)) ClearedTransition else JsonNull
  }
  RootLayerPropertyNames.forEach { name ->
    val oldValue = previous[name]
    val newValue = next[name]
    if (oldValue != newValue)
      add(LayerPropertyWrite(layerId, name, newValue ?: rootClearingValue(name)))
  }
}

private val RootLayerPropertyNames = listOf("source-layer", "minzoom", "maxzoom", "filter")

/** The value that clears a removed root property, restoring spec defaults for zoom bounds. */
private fun rootClearingValue(name: String): JsonElement =
  when (name) {
    "minzoom" -> JsonPrimitive(0)
    "maxzoom" -> JsonPrimitive(24)
    else -> JsonNull
  }

/** The layer object the engine receives: this definition with its paint transitions scaled. */
internal fun LayerDefinition.resolveFor(animatorDurationScale: Float): JsonObject {
  val paint = value["paint"] as? JsonObject ?: return value
  val scaled = paint.withScaledTransitions(animatorDurationScale)
  return if (scaled === paint) value else JsonObject(value + ("paint" to scaled))
}
