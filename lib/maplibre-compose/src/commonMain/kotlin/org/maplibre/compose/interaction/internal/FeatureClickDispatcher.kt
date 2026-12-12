package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.State
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.ClickTiming
import org.maplibre.compose.interaction.FeatureClickEvent
import org.maplibre.compose.interaction.FeatureClickHandler
import org.maplibre.compose.interaction.FeatureHit
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.internal.FeatureQuery
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.nativeffi.PointerKind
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

  /** Runs each of [queries] around [offset] in one engine visit. */
  suspend fun queryRenderedFeaturesByLayer(
    offset: DpOffset,
    queries: Set<FeatureQuery>,
  ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>>
}

/**
 * Delivers clicks to the map's feature rows and the layer click handlers of [desiredRevision] in
 * front-to-back order, then to the matching unhandled callback of [interactions]. [captureTarget]
 * returns the map that a click starting now targets, or null while no map is presented.
 */
internal class FeatureClickDispatcher(
  private val captureTarget: () -> MapClickTarget?,
  private val desiredRevision: State<State<StyleSnapshot?>>,
  private val interactions: State<MapInteractions>,
  private val gestureOptions: State<GestureOptions>,
) {
  fun capture(family: TapFamily): ClickPath? {
    val target = captureTarget() ?: return null
    val handles = { row: FeatureInteractions -> row.handler(family) != null }
    val rows = rows(handles)

    // The same click must not query a replacement map or style.
    fun valid(): Boolean = target.isCurrent

    return ClickPath(::valid) { event ->
      if (!valid()) return@ClickPath ClickResult.Consume
      val hitRows = target.hitRows(rows, handles, event) ?: return@ClickPath ClickResult.Consume
      for ((row, hits) in hitRows) {
        // A query suspends, and a handler can change the map: check again before entering app code.
        if (!valid()) return@ClickPath ClickResult.Consume
        val handler = row.current()?.handler(family) ?: continue
        if (handler.onClick(FeatureClickEvent(event, hits)).consumed) {
          return@ClickPath ClickResult.Consume
        }
      }
      if (!valid()) return@ClickPath ClickResult.Consume

      unhandled(family, event)
    }
  }

  /**
   * Whether a tap at [event] is a click at once, with no wait for a second tap, because a second
   * tap there could do nothing: no double-click handler would receive it, and it would not zoom the
   * map. A row with [ClickTiming.Instant] gives up that zoom on its features.
   */
  suspend fun isInstantClick(event: ClickEvent): Boolean {
    val callbacks = interactions.value.callbacks
    // These handlers receive a double click anywhere on the map.
    if (callbacks.doubleClick != null || callbacks.unhandledDoubleClick != null) return false
    val zooms = secondTapZooms(event)
    val takesTaps = { row: FeatureInteractions -> row.onClick != null || row.onDoubleClick != null }
    val rows = rows(takesTaps)
    if (!zooms && rows.none { it.current()?.onDoubleClick != null }) return true
    val target = captureTarget() ?: return false
    val hitRows = target.hitRows(rows, takesTaps, event) ?: return false
    if (!target.isCurrent) return false
    val hit = hitRows.mapNotNull { (row, _) -> row.current() }
    // A row's double-click handler receives a double click on its features.
    if (hit.any { it.onDoubleClick != null }) return false
    return !zooms || hit.firstOrNull { it.onClick != null }?.clickTiming == ClickTiming.Instant
  }

  /** Whether a second tap after the tap at [event] makes a double-tap zoom or a quick zoom. */
  private fun secondTapZooms(event: ClickEvent): Boolean {
    val gestures = gestureOptions.value
    // Only a touch quick zooms.
    val quickZooms =
      gestures.quickZoom.enabled && event.pointerTypes.any { it.toKind() == PointerKind.TOUCH }
    return gestures.zoom.enabled && (gestures.doubleTap.enabled || quickZooms)
  }

  /** The rows that [handles] accepts, each reading its latest handlers. */
  private fun rows(handles: (FeatureInteractions) -> Boolean): List<Row> =
    // Map rows come first so that, among rows with the same topmost layer, they run before the
    // layer's own row.
    mapRows().mapNotNull { (key, row) ->
      if (!handles(row.interactions)) null
      else Row(row.layerIds, row.interactions.hitPadding) { mapRows()[key]?.interactions }
    } +
      desiredRevision.value.value?.layers.orEmpty().mapNotNull { node ->
        if (!handles(node.interactions)) null
        else
          Row(setOf(node.definition.id), node.interactions.hitPadding) {
            desiredRevision.value.value
              ?.layers
              ?.firstOrNull {
                it.definition.id == node.definition.id && it.registration === node.registration
              }
              ?.interactions
          }
      }

  /**
   * The rows of [rows] that [handles] still accepts and that have features at [event], front first,
   * each with its hits. Null once this map is no longer current.
   */
  private suspend fun MapClickTarget.hitRows(
    rows: List<Row>,
    handles: (FeatureInteractions) -> Boolean,
    event: ClickEvent,
  ): List<Pair<Row, List<FeatureHit>>>? {
    if (rows.isEmpty()) return emptyList()
    // The published handles carry the engine's layer order, including base-style layers, so a tap
    // makes no engine call. They appear one owner read after the style loads; a tap in that
    // window waits for them rather than reading the unpublished set as an empty layer stack. A
    // presentation that ends first drops the tap.
    val order = layerOrder()
    if (!isCurrent) return null
    val stackIndex = order.asReversed().withIndex().associate { (index, id) -> id to index }
    // Each row runs at the position of its topmost layer; the stable sort keeps declaration
    // order for ties.
    val targets =
      rows
        .mapNotNull { row ->
          val ids = row.layerIds.filter { it in stackIndex }.sortedBy { stackIndex[it] }
          if (ids.isEmpty() || row.current()?.let(handles) != true) null else row to ids
        }
        .sortedBy { (_, ids) -> stackIndex.getValue(ids.first()) }
    if (targets.isEmpty()) return emptyList()

    // Only rows that handle this click are queried, all in one engine visit. Repeated rows
    // with growing padding query the same layer more than once.
    val hits =
      queryRenderedFeaturesByLayer(
        event.screenOffset,
        targets.flatMapTo(mutableSetOf()) { (row, ids) ->
          ids.map { FeatureQuery(it, row.hitPadding) }
        },
      )
    return targets.mapNotNull { (row, ids) ->
      val rowHits = ids.flatMap { id ->
        hits[FeatureQuery(id, row.hitPadding)].orEmpty().map { FeatureHit(id, it) }
      }
      if (rowHits.isEmpty()) null else row to rowHits
    }
  }

  private fun unhandled(family: TapFamily, event: ClickEvent): ClickResult =
    interactions.value.callbacks.unhandled(family)?.onClick(event) ?: ClickResult.Pass

  // A row's layers and padding identify it across callback updates. An occurrence number tells
  // repeated rows apart without letting an unrelated insertion change their identity.
  private fun mapRows(): Map<RowKey, FeatureInteractionRow> {
    val occurrences = mutableMapOf<Pair<Set<String>, Dp>, Int>()
    return interactions.value.callbacks.features.associateBy { row ->
      val query = row.layerIds to row.interactions.hitPadding
      val occurrence = occurrences.getOrElse(query) { 0 }
      occurrences[query] = occurrence + 1
      RowKey(row.layerIds, row.interactions.hitPadding, occurrence)
    }
  }

  private data class RowKey(val layerIds: Set<String>, val hitPadding: Dp, val occurrence: Int)

  /** A row captured with a click; [current] reads its latest handlers, or null once removed. */
  private class Row(
    val layerIds: Set<String>,
    val hitPadding: Dp,
    val current: () -> FeatureInteractions?,
  )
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
      queries: Set<FeatureQuery>,
    ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>> =
      attachment.queryRenderedFeaturesByLayer(offset, queries)
  }
}

private fun FeatureInteractions.handler(family: TapFamily): FeatureClickHandler? =
  when (family) {
    TapFamily.Tap -> onClick
    TapFamily.DoubleTap -> onDoubleClick
    TapFamily.SecondaryClick,
    TapFamily.LongPress -> onLongClick
  }

private fun InteractionCallbacks.unhandled(family: TapFamily): ClickHandler? =
  when (family) {
    TapFamily.Tap -> unhandledClick
    TapFamily.DoubleTap -> unhandledDoubleClick
    TapFamily.SecondaryClick,
    TapFamily.LongPress -> unhandledLongClick
  }
