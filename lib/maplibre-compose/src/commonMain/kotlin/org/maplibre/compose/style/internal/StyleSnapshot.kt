package org.maplibre.compose.style.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.internal.FeatureInteractions
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.style.TransitionOptions

/** Declared sky override: [value] is null for [org.maplibre.compose.style.Sky.None]. */
internal data class SkyOverride(val value: JsonObject?)

/**
 * Declared terrain override: [definition] is null for [org.maplibre.compose.style.Terrain.None].
 */
internal data class TerrainOverride(val definition: TerrainDefinition?)

/** An immutable, engine-ready snapshot of committed style content. */
internal data class StyleSnapshot(
  val sources: List<SourceDefinition>,
  val layers: List<Layer>,
  val images: List<StyleImageDefinition>,
  /** The animator duration scale the composition read; layer transitions are scaled by it. */
  val animatorDurationScale: Float = 1f,
  val fontScale: Float? = null,
  /** At least one committed property is waiting for painter preparation. */
  val imagesPending: Boolean = false,
  val light: JsonObject? = null,
  val sky: SkyOverride? = null,
  val projection: JsonObject? = null,
  val terrain: TerrainOverride? = null,
  val transition: TransitionOptions? = null,
  val placementTransitions: Boolean? = null,
  val globalState: Map<String, JsonElement> = emptyMap(),
) {
  init {
    requireUniqueIds("Source", sources.map(SourceDefinition::id))
    requireUniqueIds("Layer", layers.map { it.definition.id })
    requireUniqueIds("Image", images.map(StyleImageDefinition::id))
  }

  private fun requireUniqueIds(kind: String, ids: List<String>) {
    val duplicate = ids.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
    require(duplicate == null) { "$kind ID '$duplicate' is declared more than once" }
  }

  companion object {
    val Empty = StyleSnapshot(emptyList(), emptyList(), emptyList())
  }

  /** One layer definition at its explicit position in a style snapshot. */
  data class Layer(
    val definition: LayerDefinition,
    val anchor: Anchor,
    val interactions: FeatureInteractions = FeatureInteractions(),
    val registration: Any? = null,
  )
}
