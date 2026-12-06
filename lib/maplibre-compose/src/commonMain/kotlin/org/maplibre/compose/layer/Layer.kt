package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposeNode
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.interaction.internal.FeatureInteractions
import org.maplibre.compose.layer.internal.LayerProperty
import org.maplibre.compose.layer.internal.LayerPropertyCompiler
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.internal.LayerDefinition
import org.maplibre.compose.style.internal.LayerNode
import org.maplibre.compose.style.internal.MapNodeApplier
import org.maplibre.compose.style.internal.StyleProperty
import org.maplibre.compose.style.internal.styleFontScale

/**
 * Declares an engine-supported layer [type] using named properties. Use this to wrap layer types
 * that do not have a built-in composable. The renderer must support the type and its properties.
 *
 * The surrounding [Anchor] determines placement. The layer is removed when it leaves composition
 * and restored after a style reload. Its handle is read-only. Support for feature queries depends
 * on the layer type.
 *
 * @param id Unique layer name. It must differ from the ID of every other declared layer and of
 *   every layer in the loaded base style; a repeated ID fails when the style content is applied. A
 *   changed [id] declares a different layer: the map removes the old layer and adds a new one.
 * @param type The layer type, such as `"fill"` or a type that a renderer plugin adds.
 * @param source A managed source. Alternatively, a root `source` property can name a source already
 *   in the style. If both are provided, their IDs must match.
 * @param properties Describes the complete layer, including click handlers via
 *   [LayerProperties.interactions]; omitted properties are removed on recomposition. Call
 *   composable helpers before this regular Kotlin builder. Expressions support painters, bitmaps,
 *   and text units. Paint transitions follow the system animation-duration scale.
 */
@Composable
@MaplibreComposable
public fun Layer(
  id: String,
  type: String,
  source: Source? = null,
  properties: LayerProperties.() -> Unit = {},
) {
  validateLayer(id, type)
  val density = LocalDensity.current
  val direction = LocalLayoutDirection.current
  val fontScale = styleFontScale()
  val locals = currentComposer.currentCompositionLocalMap
  val cache =
    remember(density, direction, fontScale, locals) {
      // Headless style compositions need a graphics context only if a property contains a painter.
      LayerPropertyCache(
        LayerPropertyCompiler(density, direction, fontScale) { locals[LocalGraphicsContext] },
      )
    }
  cache.begin()
  val builder = LayerProperties(cache)
  val snapshot =
    try {
      builder.properties()
      builder.finish(id, type, source?.id)
    } finally {
      builder.close()
      cache.end()
    }
  LayerNode(
    snapshot.definition,
    snapshot.images,
    source,
    snapshot.interactions,
  )
}

@Composable
@MaplibreComposable
private fun LayerNode(
  definition: LayerDefinition,
  images: Map<StyleProperty, LayerProperty<*>>,
  source: Source?,
  interactions: FeatureInteractions,
) {
  val anchor = LocalAnchor.current
  key(definition.id, definition.type, definition.sourceId, definition.value["source-layer"]) {
    ComposeNode<LayerNode, MapNodeApplier>(
      factory = { LayerNode(definition, anchor) },
      update = {
        set(definition) { this.definition = it }
        set(images) { imageProperties = it }
        set(source) { this.source = it }
        set(anchor) { this.anchor = it }
        set(interactions) { this.interactions = it }
      },
    )
  }
}

private fun validateLayer(id: String, type: String) {
  require(id.isNotBlank()) { "Layer ID must not be blank" }
  require(type.isNotBlank()) { "Layer type must not be blank" }
}

internal fun layerSourceId(
  properties: Map<String, JsonElement>,
  managedSourceId: String?,
): String? {
  val declared =
    properties["source"]?.let {
      require(it is JsonPrimitive && it.isString) { "Layer source must be a string, was $it" }
      it.content
    }
  require(managedSourceId == null || declared == null || managedSourceId == declared) {
    "Layer source '$declared' conflicts with its managed source '$managedSourceId'"
  }
  return managedSourceId ?: declared
}
