package org.maplibre.compose.style.internal

import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.source.Source

/**
 * The sources and layers of one loaded style, as main has committed them.
 *
 * This is the single source of truth for both published handles and handle liveness: each installed
 * source and layer carries an opaque installation [token][SourceEntry.token] preserved across
 * metadata updates, moves, and refused removals. Main only.
 */
internal class StyleContents(baseSources: Map<String, Source>, baseLayers: List<LayerSummary>) {
  /** What a source handle publishes, plus its installation [token]. */
  internal data class SourceEntry(
    val kind: String?,
    val attributionHtml: String,
    val token: Any = Any(),
  )

  /** One layer in stack order, plus its installation [token]. */
  internal data class LayerEntry(val summary: LayerSummary, val token: Any = Any())

  private val sourceEntries = linkedMapOf<String, SourceEntry>()
  private val layerEntries = mutableListOf<LayerEntry>()

  init {
    baseSources.forEach { (id, source) -> sourceEntries[id] = source.definition.toEntry() }
    baseLayers.forEach { summary -> layerEntries += LayerEntry(summary) }
  }

  val sources: Map<String, SourceEntry>
    get() = sourceEntries

  /** Layers from bottom to top. */
  val layers: List<LayerEntry>
    get() = layerEntries

  fun sourceToken(id: String): Any? = sourceEntries[id]?.token

  fun layerToken(id: String): Any? = layerEntries.firstOrNull { it.summary.id == id }?.token

  fun hasLayer(id: String): Boolean = layerEntries.any { it.summary.id == id }

  /** The layer ID directly above [id], or empty string when [id] is on top. */
  fun layerAbove(id: String): String {
    val index = layerEntries.indexOfFirst { it.summary.id == id }
    check(index >= 0) { "Layer ID '$id' not found in style" }
    return layerEntries.getOrNull(index + 1)?.summary?.id.orEmpty()
  }

  fun addSource(definition: SourceDefinition): SourceEntry =
    definition.toEntry().also { sourceEntries[definition.id] = it }

  fun removeSource(id: String): SourceEntry? = sourceEntries.remove(id)

  fun restoreSource(id: String, entry: SourceEntry) {
    if (id !in sourceEntries) sourceEntries[id] = entry
  }

  /** Takes the engine's metadata for [id], keeping the installed entry's kind. */
  fun updateSource(id: String, metadata: SourceEntry) {
    val existing = sourceEntries[id] ?: return
    sourceEntries[id] =
      existing.copy(
        kind = existing.kind ?: metadata.kind,
        attributionHtml = metadata.attributionHtml,
      )
  }

  /** Places [layer] directly below [beforeLayerId], or on top when that is empty. */
  fun insertLayer(layer: LayerSummary, beforeLayerId: String): LayerEntry =
    LayerEntry(layer).also { layerEntries.add(insertionIndex(beforeLayerId), it) }

  fun removeLayer(id: String): Boolean = layerEntries.removeAll { it.summary.id == id }

  fun moveLayer(id: String, beforeLayerId: String) {
    val index = layerEntries.indexOfFirst { it.summary.id == id }
    check(index >= 0) { "Layer ID '$id' not found in style" }
    val layer = layerEntries.removeAt(index)
    layerEntries.add(insertionIndex(beforeLayerId), layer)
  }

  private fun insertionIndex(beforeLayerId: String): Int {
    if (beforeLayerId.isEmpty()) return layerEntries.size
    val index = layerEntries.indexOfFirst { it.summary.id == beforeLayerId }
    check(index >= 0) { "Layer ID '$beforeLayerId' not found in style" }
    return index
  }
}

private fun SourceDefinition.toEntry() = StyleContents.SourceEntry(styleSpecType, attributionHtml)
