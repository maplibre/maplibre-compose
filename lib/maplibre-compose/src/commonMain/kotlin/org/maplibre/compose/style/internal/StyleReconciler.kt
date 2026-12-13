package org.maplibre.compose.style.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.Status

/**
 * Reconciles complete desired revisions into one loaded base-style generation.
 *
 * All diffs run synchronously on main inside one engine command group. Rejected structural writes
 * clean up their Kotlin entries in main-thread completion callbacks without blocking sibling layers
 * or re-querying the engine.
 */
internal class StyleReconciler {
  private var fontScale: Float? = null

  // Reconciliation state is confined to main.
  private var binding: StyleBinding? = null
  private val sources = linkedMapOf<String, SourceInstallation>()
  private val layers = linkedMapOf<String, AppliedLayer>()
  private val light = RootOverride<JsonObject?>()
  private val sky = RootOverride<JsonObject?>()
  private val projection = RootOverride<JsonObject?>()
  private val terrain = RootOverride<TerrainDefinition?>()
  private val transition = RootOverride<TransitionOptions>()
  private val appliedGlobalState = linkedMapOf<String, JsonElement>()

  /**
   * The image and display scale this reconciler wrote for each ID it may have installed, or null
   * after the engine rejected a write and may hold either image.
   */
  private val images = linkedMapOf<String, AppliedImage?>()

  /**
   * Sources whose removal failed during a same-ID replacement, restored when the replacement add
   * fails right behind it in FIFO order.
   */
  private val refusedRemovals =
    mutableMapOf<String, Pair<SourceInstallation, StyleContents.SourceEntry>>()

  /** Source definitions the engine rejected, skipped until the revision changes them. */
  private val rejectedSources = mutableMapOf<String, SourceDefinition>()

  /**
   * Layer additions the engine rejected, skipped until definition or source installation changes.
   */
  private val rejectedLayers = mutableMapOf<String, LayerRejection>()

  /**
   * Structural commands still in flight on [binding], retained across revisions so a replacement
   * composition that reuses pending resources still waits for them before reporting ready.
   */
  private val pendingCommands = mutableListOf<StyleCommand>()

  /** Resolves application anchor predicates on the composition's caller, before any write. */
  fun prepare(style: StyleBinding, revision: StyleSnapshot): PreparedRevision {
    style.requireCurrent()
    val placements = hashMapOf<Anchor, Placement>()
    val layers =
      revision.layers.map { desired ->
        PlacedLayer(
          desired,
          placements.getOrPut(desired.anchor) { placement(desired.anchor, style.baseLayers) },
        )
      }
    return PreparedRevision(style.identity, revision, layers)
  }

  /** Submits the revision's writes synchronously on main and returns all pending commands. */
  fun apply(
    style: StyleBinding,
    prepared: PreparedRevision,
    onContentsChanged: () -> Unit = {},
  ): List<StyleCommand> {
    style.requireCurrent(prepared.identity)
    if (binding !== style) reset(style)
    val commands = mutableListOf<StyleCommand>()
    applyRevision(style, prepared, commands, onContentsChanged)
    pendingCommands.removeAll { it.isCompleted }
    pendingCommands += commands
    return pendingCommands.toList()
  }

  /**
   * Applies or clears only the projection root override for [style]. Used by snapshotters before
   * reading the viewport so `LocalViewport` reflects the effective projection.
   */
  fun applyProjection(style: StyleBinding, projection: JsonObject?) {
    style.requireCurrent()
    if (binding !== style) reset(style)
    this.projection.sync(projection, style.baseProjection, style::setProjection)
  }

  /** Waits for the structural commands returned by [apply] so rejection callbacks have run. */
  suspend fun awaitCommands(commands: List<StyleCommand>) {
    for (command in commands) {
      try {
        command.await()
      } catch (_: StyleMutationException) {
        // Rejection cleanup already ran in the command's onRejected callback on main.
      } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
      }
    }
    pendingCommands.removeAll { it.isCompleted }
  }

  private fun applyRevision(
    style: StyleBinding,
    prepared: PreparedRevision,
    commands: MutableList<StyleCommand>,
    onContentsChanged: () -> Unit,
  ) {
    val revision = prepared.revision
    val contents = style.contents
    revision.fontScale?.let { next ->
      if (fontScale != next) {
        style.setGlobalStateProperty(FontScaleGlobalState, JsonPrimitive(next))
        fontScale = next
      }
    }
    val desiredSources = revision.sources.associateBy(SourceDefinition::id)
    rejectedSources.entries.removeAll { (id, rejected) -> desiredSources[id] != rejected }
    val replacedSourceIds =
      sources.mapNotNullTo(mutableSetOf()) { (id, applied) ->
        desiredSources[id]?.takeIf { !applied.definition.canUpdateTo(it) }?.let { id }
      }
    val placedLayers = prepared.layers
    val desiredLayers = placedLayers.associateBy { it.definition.id }
    rejectedLayers.entries.removeAll { (id, rejected) ->
      desiredLayers[id]?.definition != rejected.definition
    }

    layers.values.toList().forEach { applied ->
      val desired = desiredLayers[applied.definition.id]
      if (
        desired == null ||
          desired.placement != applied.placement ||
          desired.definition.type != applied.definition.type ||
          desired.definition.sourceId != applied.definition.sourceId ||
          !desired.definition.hasSameConstructionProperties(applied.definition) ||
          desired.definition.sourceId in replacedSourceIds
      ) {
        removeLayer(style, applied, commands)
      }
    }

    val desiredTerrainDef = revision.terrain?.definition
    val currentTerrain = terrain.applied
    if (
      terrain.declared &&
        currentTerrain != null &&
        (revision.terrain == null ||
          desiredTerrainDef == null ||
          desiredTerrainDef.sourceId != currentTerrain.sourceId ||
          desiredTerrainDef.sourceId in replacedSourceIds)
    ) {
      if (revision.terrain == null) {
        terrain.clear { style.setTerrain(style.baseTerrain) }
      } else {
        style.setTerrain(null)
        terrain.applied = null
      }
    }

    sources.values.toList().forEach { applied ->
      val desired = desiredSources[applied.definition.id]
      when {
        desired == null -> removeSource(style, applied, commands, onContentsChanged)
        applied.definition.canUpdateTo(desired) -> applied.update(desired)
        desired.id !in rejectedSources -> {
          removeSource(style, applied, commands, onContentsChanged)
          addSource(style, desired, commands, onContentsChanged)
        }
      }
    }
    revision.sources.forEach { definition ->
      if (definition.id !in sources && definition.id !in rejectedSources) {
        addSource(style, definition, commands, onContentsChanged)
      }
    }

    syncRootObjects(style, revision)
    syncImages(style, revision.images)
    syncLayers(style, placedLayers, revision.animatorDurationScale, commands, onContentsChanged)
  }

  private fun syncLayers(
    style: StyleBinding,
    placedLayers: List<PlacedLayer>,
    animatorDurationScale: Float,
    commands: MutableList<StyleCommand>,
    onContentsChanged: () -> Unit,
  ) {
    val contents = style.contents
    val baseOrder = style.baseLayers.withIndex().associate { (index, layer) -> layer.id to index }
    val groups =
      placedLayers
        .groupByTo(linkedMapOf()) { it.placement }
        .entries
        .sortedBy { (placement, _) ->
          when (placement) {
            Placement.Bottom -> -1
            is Placement.Below -> baseOrder[placement.layerId] ?: Int.MAX_VALUE
            Placement.Top -> Int.MAX_VALUE
          }
        }
    groups.forEach { (placement, group) ->
      val anchorBefore =
        when (placement) {
          Placement.Top -> ""
          is Placement.Below -> placement.layerId
          Placement.Bottom ->
            contents.layers
              .firstOrNull { entry ->
                val applied = layers[entry.summary.id]
                applied == null || (applied.confirmed && applied.placement != Placement.Bottom)
              }
              ?.summary
              ?.id
              .orEmpty()
        }
      // 1. Update and reorder confirmed layers back-to-front against confirmed anchors.
      var nextAnchor = anchorBefore
      for (index in group.lastIndex downTo 0) {
        val desired = group[index]
        val applied = layers[desired.definition.id]?.takeIf { it.confirmed } ?: continue
        applied.installation.update(desired.definition, animatorDurationScale)
        if (contents.layerAbove(applied.definition.id) != nextAnchor) {
          moveLayer(style, applied, nextAnchor, commands)
        }
        nextAnchor = applied.definition.id
      }
      // 2. Place unconfirmed and new layers forward, referencing only confirmed layers or anchor.
      val confirmedIds = layers.filterValues { it.confirmed }.keys
      for (index in group.indices) {
        val desired = group[index]
        val id = desired.definition.id
        val existing = layers[id]
        if (existing != null && existing.confirmed) continue
        val before =
          ((index + 1) until group.size).firstNotNullOfOrNull { next ->
            group[next].definition.id.takeIf { it in confirmedIds }
          } ?: anchorBefore
        if (existing != null) {
          existing.installation.update(desired.definition, animatorDurationScale)
          if (contents.layerAbove(id) != before) moveLayer(style, existing, before, commands)
          continue
        }
        if (desired.definition.sourceId in rejectedSources) continue
        if (rejectedLayers[id] == layerRejection(style, desired.definition, before)) continue
        addLayer(
          style,
          desired,
          placement,
          before,
          animatorDurationScale,
          commands,
          onContentsChanged,
        )
      }
    }
  }

  private fun syncRootObjects(style: StyleBinding, revision: StyleSnapshot) {
    val scale = revision.animatorDurationScale
    light.sync(revision.light?.withScaledTransitions(scale), style.baseLight, style::setLight)
    sky.syncOverride(
      declared = revision.sky != null,
      desired = revision.sky?.value?.withScaledTransitions(scale),
      base = style.baseSky,
      write = style::setSky,
    )
    projection.sync(revision.projection, style.baseProjection, style::setProjection)
    val terrainOverride = revision.terrain
    if (terrainOverride == null) {
      terrain.clear { style.setTerrain(style.baseTerrain) }
    } else {
      val desired = terrainOverride.definition
      if (desired == null || desired.sourceId !in rejectedSources) {
        terrain.set(desired) { style.setTerrain(it?.value) }
      }
    }
    transition.sync(
      revision.transition?.scaledBy(scale),
      style.baseTransition,
      style::setTransition,
    )

    val desiredGlobalState = revision.globalState
    for (key in appliedGlobalState.keys.toList()) {
      if (key !in desiredGlobalState) {
        style.setGlobalStateProperty(key, JsonNull)
        appliedGlobalState.remove(key)
      }
    }
    for ((key, value) in desiredGlobalState) {
      if (key !in appliedGlobalState || appliedGlobalState[key] != value) {
        style.setGlobalStateProperty(key, value)
        appliedGlobalState[key] = value
      }
    }
  }

  private fun reset(style: StyleBinding) {
    binding = style
    fontScale = null
    sources.clear()
    layers.clear()
    images.clear()
    light.reset()
    sky.reset()
    projection.reset()
    terrain.reset()
    transition.reset()
    appliedGlobalState.clear()
    refusedRemovals.clear()
    rejectedSources.clear()
    rejectedLayers.clear()
    pendingCommands.clear()
  }

  private fun addSource(
    style: StyleBinding,
    definition: SourceDefinition,
    commands: MutableList<StyleCommand>,
    onContentsChanged: () -> Unit,
  ) {
    if (definition.id in style.contents.sources) {
      rejectedSources[definition.id] = definition
      MapLog.w {
        "Source '${definition.id}' was not added: the style already has a source with this ID"
      }
      return
    }
    val installation = SourceInstallation(style, definition)
    sources[definition.id] = installation
    val entry = style.contents.addSource(definition)
    val command = installation.added
    commands += command
    command.onRejected { error ->
      if (binding !== style || sources[definition.id] !== installation) return@onRejected
      sources.remove(definition.id)
      if (style.contents.sources[definition.id]?.token === entry.token) {
        style.contents.removeSource(definition.id)
      }
      val restored = refusedRemovals.remove(definition.id)
      if (restored != null) {
        sources[definition.id] = restored.first
        style.contents.restoreSource(definition.id, restored.second)
      } else {
        rejectedSources[definition.id] = definition
        MapLog.w(error) {
          "Source '${definition.id}' was not added, and layers over it wait until its definition " +
            "changes: ${error.message}"
        }
      }
      onContentsChanged()
    }
  }

  private fun removeSource(
    style: StyleBinding,
    applied: SourceInstallation,
    commands: MutableList<StyleCommand>,
    onContentsChanged: () -> Unit,
  ) {
    sources.remove(applied.id)
    val entry = style.contents.removeSource(applied.id)
    val command = applied.remove()
    commands += command
    command.onRejected { error ->
      if ((error.cause as? MaplibreException)?.status == Status.NOT_FOUND) return@onRejected
      MapLog.w(error) { "Source '${applied.id}' was not removed: ${error.message}" }
      if (binding !== style || entry == null) return@onRejected
      if (applied.id !in sources) {
        sources[applied.id] = applied
        style.contents.restoreSource(applied.id, entry)
        onContentsChanged()
      } else {
        refusedRemovals[applied.id] = applied to entry
      }
    }
  }

  private fun addLayer(
    style: StyleBinding,
    desired: PlacedLayer,
    placement: Placement,
    before: String,
    animatorDurationScale: Float,
    commands: MutableList<StyleCommand>,
    onContentsChanged: () -> Unit,
  ) {
    val definition = desired.definition
    if (style.contents.hasLayer(definition.id)) {
      rejectedLayers[definition.id] = layerRejection(style, definition, before)
      MapLog.w {
        "Layer '${definition.id}' was not added: the style already has a layer with this ID"
      }
      return
    }
    val applied =
      AppliedLayer(
        placement = placement,
        installation = LayerInstallation(style, definition, before, animatorDurationScale),
      )
    layers[definition.id] = applied
    val entry = style.contents.insertLayer(definition.summary(), before)
    val command = applied.installation.added
    commands += command
    command.invokeOnCompletion { error ->
      if (error == null && binding === style && layers[definition.id] === applied) {
        applied.confirmed = true
      }
    }
    command.onRejected { error ->
      if (binding !== style || layers[definition.id] !== applied) return@onRejected
      layers.remove(definition.id)
      if (style.contents.layerToken(definition.id) === entry.token) {
        style.contents.removeLayer(definition.id)
      }
      val rejection = layerRejection(style, definition, before)
      rejectedLayers[definition.id] = rejection
      if (
        (before.isEmpty() || style.contents.hasLayer(before)) &&
          (definition.sourceId == null || rejection.sourceToken != null)
      ) {
        MapLog.w(error) {
          "${applied.installation.describe()} was not added, and stays out of the style until " +
            "its definition changes: ${error.message}. Layer JSON: ${definition.value}"
        }
      }
      onContentsChanged()
    }
  }

  private fun removeLayer(
    style: StyleBinding,
    applied: AppliedLayer,
    commands: MutableList<StyleCommand>,
  ) {
    layers.remove(applied.definition.id)
    style.contents.removeLayer(applied.definition.id)
    commands += applied.installation.remove()
  }

  private fun moveLayer(
    style: StyleBinding,
    applied: AppliedLayer,
    before: String,
    commands: MutableList<StyleCommand>,
  ) {
    style.contents.moveLayer(applied.definition.id, before)
    commands += applied.installation.move(before)
  }

  /** Reapplies installed Compose style images after the map's display scale changes. */
  fun resyncImagesForScale(style: StyleBinding) {
    if (binding !== style || !style.isLoaded) return
    val scale = style.scale
    val toUpdate =
      images.values.mapNotNull { applied ->
        applied?.takeIf { it.scale != scale }?.definition
      }
    if (toUpdate.isEmpty()) return
    style.commandGroup {
      toUpdate.forEach { definition -> writeImage(style, definition, scale) }
    }
  }

  private fun syncImages(style: StyleBinding, desired: List<StyleImageDefinition>) {
    val desiredById = desired.associateBy(StyleImageDefinition::id)
    images.keys.toList().forEach { id ->
      if (id !in desiredById) {
        style.removeImage(id)
        images.remove(id)
      }
    }
    val scale = style.scale
    desired.forEach { definition ->
      val id = definition.id
      val desiredApplied = AppliedImage(definition, scale)
      if (images[id] == desiredApplied) return@forEach
      writeImage(style, definition, scale)
    }
  }

  private fun writeImage(style: StyleBinding, definition: StyleImageDefinition, scale: Float) {
    val id = definition.id
    val applied = AppliedImage(definition, scale)
    images[id] = applied
    style.setImage(definition, scale).onRejected { error ->
      if (binding !== style || images[id] !== applied) return@onRejected
      images[id] = null
      reportRejectedStyleWrite("Image '$id'", null, error)
    }
  }

  private fun layerRejection(style: StyleBinding, definition: LayerDefinition, before: String) =
    LayerRejection(
      definition,
      before,
      sourceToken = definition.sourceId?.let(style.contents::sourceToken),
    )

  /**
   * Tracks one declarative root-property override (`light`, `sky`, `projection`, `terrain`,
   * `transition`).
   */
  private class RootOverride<T> {
    var applied: T? = null
    var declared: Boolean = false

    fun reset() {
      applied = null
      declared = false
    }

    inline fun set(desired: T, write: (T) -> Unit) {
      if (!declared || applied != desired) {
        write(desired)
        applied = desired
        declared = true
      }
    }

    inline fun clear(restore: () -> Unit) {
      if (declared) {
        restore()
        applied = null
        declared = false
      }
    }

    inline fun sync(desired: T?, base: T, write: (T) -> Unit) {
      if (desired != null) set(desired, write) else clear { write(base) }
    }

    inline fun syncOverride(declared: Boolean, desired: T, base: T, write: (T) -> Unit) {
      if (declared) set(desired, write) else clear { write(base) }
    }
  }

  private data class AppliedImage(val definition: StyleImageDefinition, val scale: Float)

  private data class LayerRejection(
    val definition: LayerDefinition,
    val before: String,
    val sourceToken: Any?,
  )

  private class AppliedLayer(
    val placement: Placement,
    val installation: LayerInstallation,
  ) {
    var confirmed: Boolean = false
    val definition: LayerDefinition
      get() = installation.definition
  }

  internal class PreparedRevision(
    val identity: StyleIdentity,
    val revision: StyleSnapshot,
    val layers: List<PlacedLayer>,
  )

  internal class PlacedLayer(desired: StyleSnapshot.Layer, val placement: Placement) {
    val definition: LayerDefinition = desired.definition
  }

  /**
   * An anchor resolved against one base-style generation. Layers with equal placements form one
   * group in style-content order, so two anchors that resolve to the same position never move each
   * other's layers.
   */
  internal sealed interface Placement {
    data object Top : Placement

    data object Bottom : Placement

    /** Directly under the base-style layer [layerId]. */
    data class Below(val layerId: String) : Placement
  }
}

/**
 * Resolves [anchor] against [baseLayers], the base-style layers of one loaded generation in stack
 * order.
 */
internal fun placement(anchor: Anchor, baseLayers: List<LayerSummary>): StyleReconciler.Placement =
  when (anchor) {
    is Anchor.Top -> StyleReconciler.Placement.Top
    is Anchor.Bottom -> StyleReconciler.Placement.Bottom
    is Anchor.Below ->
      baseLayers
        .firstOrNull { anchor.predicate(it) }
        ?.let { StyleReconciler.Placement.Below(it.id) } ?: StyleReconciler.Placement.Top
    is Anchor.Above -> {
      val highest = baseLayers.indexOfLast { anchor.predicate(it) }
      when {
        highest < 0 -> StyleReconciler.Placement.Bottom
        highest == baseLayers.lastIndex -> StyleReconciler.Placement.Top
        else -> StyleReconciler.Placement.Below(baseLayers[highest + 1].id)
      }
    }
  }

internal fun SourceDefinition.canUpdateTo(next: SourceDefinition): Boolean =
  when {
    this is SourceDefinition.GeoJson && next is SourceDefinition.GeoJson -> options == next.options
    this is SourceDefinition.Image && next is SourceDefinition.Image -> true
    this is SourceDefinition.CustomGeometry && next is SourceDefinition.CustomGeometry ->
      options == next.options
    this is SourceDefinition.CustomVector && next is SourceDefinition.CustomVector ->
      options == next.options
    else -> this == next
  }
