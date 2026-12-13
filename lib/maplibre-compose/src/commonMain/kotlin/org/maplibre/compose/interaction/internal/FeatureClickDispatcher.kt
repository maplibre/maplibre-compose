package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.FeatureClickEvent
import org.maplibre.compose.interaction.FeatureClickHandler
import org.maplibre.compose.interaction.FeatureHit
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.internal.FeatureQuery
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
  private val desiredRevision: () -> StyleSnapshot?,
  private val interactions: () -> MapInteractions,
  private val gestureOptions: () -> GestureOptions,
) {
  fun capture(family: TapFamily): ClickPath? {
    val target = captureTarget() ?: return null
    val handles = { row: FeatureInteractions -> row.handler(family) != null }
    val rows = rows(handles)
    return clickPath(target, family) { event -> target.hitRows(rows, handles, event) }
  }

  /**
   * Returns a [ClickPath] when a tap at [event] is a click at once, with no wait for a second tap,
   * because a second tap there could do nothing: no double-click handler would receive it, and it
   * would not zoom the map. A row without [FeatureInteractions.secondTapGestures] gives up that
   * zoom on its features. When a feature query ran to decide, the returned path reuses its hits.
   */
  suspend fun confirmInstantClick(event: ClickEvent): ClickPath? {
    val callbacks = interactions().callbacks
    // These handlers receive a double click anywhere on the map.
    if (callbacks.doubleClick != null || callbacks.unhandledDoubleClick != null) return null
    val zooms = secondTapZooms(event)
    val takesTaps = { row: FeatureInteractions -> row.onClick != null || row.onDoubleClick != null }
    val featuresBefore = callbacks.features
    val revisionBefore = desiredRevision()
    val rows = rows(takesTaps)
    val target = captureTarget() ?: return null
    if (!zooms && rows.none { it.current()?.onDoubleClick != null }) {
      val handles = { row: FeatureInteractions -> row.onClick != null }
      return clickPath(target, TapFamily.Tap) { target.hitRows(rows, handles, it) }
    }
    val hitRows = target.hitRows(rows, takesTaps, event) ?: return null
    if (!target.isCurrent) return null
    val latestCallbacks = interactions().callbacks
    if (latestCallbacks.doubleClick != null || latestCallbacks.unhandledDoubleClick != null) {
      return null
    }
    // Defer to the double-tap window if row definitions or paddings changed during the query.
    if (latestCallbacks.features !== featuresBefore || desiredRevision() !== revisionBefore) {
      return null
    }
    val hit = hitRows.mapNotNull { (row, _) -> row.current() }
    // A row's double-click handler receives a double click on its features.
    if (hit.any { it.onDoubleClick != null }) return null
    val instant =
      !secondTapZooms(event) || hit.firstOrNull { it.onClick != null }?.secondTapGestures == false
    if (!instant) return null
    return clickPath(target, TapFamily.Tap) { hitRows }
  }

  private fun clickPath(
    target: MapClickTarget,
    family: TapFamily,
    queryHitRows: suspend (ClickEvent) -> List<Pair<Row, List<FeatureHit>>>?,
  ): ClickPath {
    // The same click must not query a replacement map or style.
    fun valid(): Boolean = target.isCurrent

    return ClickPath(::valid) { event ->
      if (!valid()) return@ClickPath ClickResult.Consume
      val hitRows = queryHitRows(event) ?: return@ClickPath ClickResult.Consume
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

  /** Whether a second tap after the tap at [event] makes a double-tap zoom or a quick zoom. */
  private fun secondTapZooms(event: ClickEvent): Boolean {
    val gestures = gestureOptions()
    // Only a touch quick zooms.
    val quickZooms =
      gestures.quickZoom.enabled && event.pointerTypes.any { it.toKind() == PointerKind.TOUCH }
    return gestures.zoom.enabled && (gestures.doubleTap.enabled || quickZooms)
  }

  /** The rows that [handles] accepts, each reading its latest handlers. */
  private fun rows(handles: (FeatureInteractions) -> Boolean): List<Row> {
    val result = mutableListOf<Row>()
    // Map rows come first so that, among rows with the same topmost layer, they run before the
    // layer's own row. A row's layers, padding, and occurrence number identify it across callback
    // updates without letting an unrelated insertion change its identity.
    val occurrences = mutableMapOf<Pair<Set<String>, Dp>, Int>()
    for (row in interactions().callbacks.features) {
      val key = row.layerIds to row.interactions.hitPadding
      val occurrence = occurrences.getOrElse(key) { 0 }
      occurrences[key] = occurrence + 1
      if (handles(row.interactions)) {
        result +=
          Row(row.layerIds, row.interactions.hitPadding) {
            currentMapRow(row.layerIds, row.interactions.hitPadding, occurrence)
          }
      }
    }
    for (node in desiredRevision()?.layers.orEmpty()) {
      if (handles(node.interactions)) {
        result +=
          Row(setOf(node.definition.id), node.interactions.hitPadding) {
            desiredRevision()
              ?.layers
              ?.firstOrNull {
                it.definition.id == node.definition.id && it.registration === node.registration
              }
              ?.interactions
          }
      }
    }
    return result
  }

  private fun currentMapRow(
    layerIds: Set<String>,
    hitPadding: Dp,
    occurrence: Int,
  ): FeatureInteractions? {
    var seen = 0
    for (row in interactions().callbacks.features) {
      if (row.layerIds == layerIds && row.interactions.hitPadding == hitPadding) {
        if (seen == occurrence) return row.interactions
        seen++
      }
    }
    return null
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
    interactions().callbacks.unhandled(family)?.onClick(event) ?: ClickResult.Pass

  /** A row captured with a click; [current] reads its latest handlers, or null once removed. */
  private class Row(
    val layerIds: Set<String>,
    val hitPadding: Dp,
    val current: () -> FeatureInteractions?,
  )
}

/**
 * The map that a click starting now targets: the current attachment of this state with its loaded
 * style, or null while no map is presented.
 */
internal fun MapState.captureClickTarget(): MapClickTarget? {
  val attachment = currentMapAttachment ?: return null
  val loaded = style.currentLoadedStyle()
  return object : MapClickTarget {
    override val isCurrent: Boolean
      get() =
        !isClosed &&
          attachment.isValid &&
          currentMapAttachment === attachment &&
          style.currentLoadedStyle() === loaded &&
          (loaded == null || loaded.isLoaded)

    override suspend fun layerOrder(): List<String> {
      attachmentAuthority.awaitStyle(attachment)
      return if (loaded?.isLoaded == true) style.layerHandles().keys.toList() else emptyList()
    }

    override suspend fun queryRenderedFeaturesByLayer(
      offset: DpOffset,
      queries: Set<FeatureQuery>,
    ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>> = attachment.afterViewport {
      it.queryRenderedFeaturesByLayer(offset, queries)
    }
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
