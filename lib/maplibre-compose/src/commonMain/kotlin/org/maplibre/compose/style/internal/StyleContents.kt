package org.maplibre.compose.style.internal

import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.source.Source

/**
 * The sources and layers of one loaded style, as main has submitted them.
 *
 * It starts from the base style and follows each structural write when it is submitted. The engine
 * runs writes in submission order, so this matches the engine unless the engine rejects a write;
 * whoever submitted that write then restores what the engine kept. Sources and layers that a caller
 * adds through [MapState.withMapHandle][org.maplibre.compose.map.withMapHandle] are not reflected.
 * Main only.
 */
internal class StyleContents(baseSources: Map<String, Source>, baseLayers: List<LayerSummary>) {
  /** What a source handle publishes: the source's style-spec type and its attribution. */
  internal data class SourceEntry(val kind: String?, val attributionHtml: String)

  private val sourceEntries = linkedMapOf<String, SourceEntry>()
  private val layerEntries = mutableListOf<LayerSummary>()

  /** Counts layer-order changes, so an engine read can tell whether a write followed it. */
  var layerOrderVersion: Long = 0
    private set

  init {
    baseSources.forEach { (id, source) -> sourceEntries[id] = source.definition.toEntry() }
    layerEntries += baseLayers
  }

  /** Sources in submission order. */
  val sources: Map<String, SourceEntry>
    get() = sourceEntries

  /** Layers from bottom to top. */
  val layers: List<LayerSummary>
    get() = layerEntries

  fun layerIds(): List<String> = layerEntries.map { it.id }

  fun hasLayer(id: String): Boolean = layerEntries.any { it.id == id }

  fun addSource(definition: SourceDefinition) {
    sourceEntries[definition.id] = definition.toEntry()
  }

  fun restoreSource(id: String, entry: SourceEntry) {
    sourceEntries[id] = entry
  }

  fun removeSource(id: String): SourceEntry? = sourceEntries.remove(id)

  /** Takes the engine's metadata for [id], keeping the kind its definition gave it. */
  fun updateSource(id: String, metadata: SourceEntry, definition: SourceDefinition?) {
    if (id in sourceEntries) {
      sourceEntries[id] =
        SourceEntry(definition?.styleSpecType ?: metadata.kind, metadata.attributionHtml)
    }
  }

  /** Places [layer] directly below [beforeLayerId], or on top when that is empty. */
  fun insertLayer(layer: LayerSummary, beforeLayerId: String) {
    layerEntries.add(insertionIndex(beforeLayerId), layer)
    layerOrderVersion++
  }

  fun removeLayer(id: String) {
    if (layerEntries.removeAll { it.id == id }) layerOrderVersion++
  }

  fun moveLayer(id: String, beforeLayerId: String) {
    val index = layerEntries.indexOfFirst { it.id == id }
    check(index >= 0) { "Layer ID '$id' not found in style" }
    val layer = layerEntries.removeAt(index)
    layerEntries.add(insertionIndex(beforeLayerId), layer)
    layerOrderVersion++
  }

  /** Replaces the layer order with the one the engine reported. */
  fun replaceLayers(layers: List<LayerSummary>) {
    layerEntries.clear()
    layerEntries += layers
    layerOrderVersion++
  }

  private fun insertionIndex(beforeLayerId: String): Int {
    if (beforeLayerId.isEmpty()) return layerEntries.size
    val index = layerEntries.indexOfFirst { it.id == beforeLayerId }
    check(index >= 0) { "Layer ID '$beforeLayerId' not found in style" }
    return index
  }
}

private fun SourceDefinition.toEntry() = StyleContents.SourceEntry(styleSpecType, attributionHtml)
