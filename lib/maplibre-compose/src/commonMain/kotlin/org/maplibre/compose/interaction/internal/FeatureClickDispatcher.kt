package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.State
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layer.FeaturesClickHandler
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry

/**
 * The presented map and loaded style that one click was captured on. The click reads the layer
 * order and rendered features from it, and stops once it is no longer current.
 */
internal interface MapClickTarget {
  /** False once the map, its presentation, or its loaded style has changed or closed. */
  val isCurrent: Boolean

  /**
   * The loaded style's layer IDs, bottom to top. Waits while the style is loading and its layers
   * are not yet published.
   */
  suspend fun layerOrder(): List<String>

  /** Queries the features under [offset] in each layer of [hitPadding], in one engine visit. */
  suspend fun queryRenderedFeaturesByLayer(
    offset: DpOffset,
    hitPadding: Map<String, Dp>,
  ): Map<String, List<Feature<Geometry, JsonObject?>>>
}

/**
 * Delivers clicks to the layer click handlers of the [desiredRevision] in front-to-back order, then
 * to the unhandled-click callback of [interactions]. [captureTarget] returns the map that a click
 * starting now targets, or null while no map is presented.
 */
internal class FeatureClickDispatcher(
  private val captureTarget: () -> MapClickTarget?,
  private val desiredRevision: State<State<StyleSnapshot?>>,
  private val interactions: State<MapInteractions>,
) {
  fun capture(family: TapFamily): ClickPath? {
    val target = captureTarget() ?: return null
    val nodes =
      desiredRevision.value.value
        ?.layers
        ?.filter { it.handler(family) != null }
        ?.associateBy { it.definition.id }
        .orEmpty()

    // The same click must not query a replacement map or style.
    fun valid(): Boolean = target.isCurrent

    fun current(node: StyleSnapshot.Layer): StyleSnapshot.Layer? =
      desiredRevision.value.value?.layers?.firstOrNull {
        it.definition.id == node.definition.id && it.registration === node.registration
      }

    return ClickPath(::valid) { event ->
      if (!valid()) return@ClickPath ClickResult.Consume
      // The published handles carry the engine's layer order, so a tap makes no engine call. They
      // appear one owner read after the style loads; a tap in that window waits for them rather
      // than reading the unpublished set as an empty layer stack. A presentation that ends
      // first drops the tap.
      val layerIds =
        if (nodes.isEmpty()) emptyList()
        else {
          val order = target.layerOrder()
          if (!valid()) return@ClickPath ClickResult.Consume
          order
        }
      val targets =
        layerIds.asReversed().mapNotNull { id ->
          nodes[id]?.takeIf { current(it)?.handler(family) != null }
        }
      if (targets.isEmpty()) return@ClickPath unhandled(family, event)

      // Only layers with a handler for this click are queried, all in one engine visit.
      val hits =
        target.queryRenderedFeaturesByLayer(
          event.screenOffset,
          targets.associate { it.definition.id to it.hitPadding },
        )

      for (node in targets) {
        // A query suspends, and a handler can change the map: check again before entering app code.
        if (!valid()) return@ClickPath ClickResult.Consume
        val handler = current(node)?.handler(family) ?: continue
        val features = hits[node.definition.id].orEmpty()
        if (features.isEmpty()) continue
        if (event.handler(features).consumed) return@ClickPath ClickResult.Consume
      }
      if (!valid()) return@ClickPath ClickResult.Consume

      unhandled(family, event)
    }
  }

  private fun unhandled(family: TapFamily, event: ClickEvent): ClickResult =
    if (family == TapFamily.Tap)
      interactions.value.callbacks.unhandledClick?.invoke(event) ?: ClickResult.Pass
    else ClickResult.Pass
}

/**
 * The map that a click starting now targets: the current attachment of this state with the style in
 * [loadedStyle], or null while no map is presented.
 */
internal fun MapState.captureClickTarget(loadedStyle: State<StyleBinding?>): MapClickTarget? {
  val attachment = currentMapAttachment ?: return null
  val style = loadedStyle.value
  return object : MapClickTarget {
    override val isCurrent: Boolean
      get() =
        !isClosed &&
          attachment.isValid &&
          currentMapAttachment === attachment &&
          loadedStyle.value === style &&
          (style == null || style.isLoaded)

    override suspend fun layerOrder(): List<String> {
      attachmentAuthority.awaitStyle(attachment)
      return if (style?.isLoaded == true) this@captureClickTarget.style.layerHandles().keys.toList()
      else emptyList()
    }

    override suspend fun queryRenderedFeaturesByLayer(
      offset: DpOffset,
      hitPadding: Map<String, Dp>,
    ): Map<String, List<Feature<Geometry, JsonObject?>>> =
      attachment.queryRenderedFeaturesByLayer(offset, hitPadding)
  }
}

private fun StyleSnapshot.Layer.handler(family: TapFamily): FeaturesClickHandler? =
  when (family) {
    TapFamily.Tap -> onClick
    TapFamily.DoubleTap -> onDoubleClick
    TapFamily.SecondaryClick,
    TapFamily.LongPress -> onLongClick
  }
