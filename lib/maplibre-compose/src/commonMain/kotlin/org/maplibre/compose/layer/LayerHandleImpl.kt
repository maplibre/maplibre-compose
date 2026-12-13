package org.maplibre.compose.layer

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.internal.ClearedTransition
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleMutationException
import org.maplibre.compose.style.internal.TransitionSuffix
import org.maplibre.compose.style.internal.reportRejectedStyleWrite
import org.maplibre.compose.style.internal.scaledBy
import org.maplibre.compose.style.internal.toTransitionJson
import org.maplibre.compose.style.internal.toTransitionOptions

internal class LayerHandleImpl(
  override val id: String,
  override val type: String,
  override val source: String?,
  override val sourceLayer: String?,
  private val style: StyleBinding,
  private val styleState: MapStyleState,
) : LayerHandle {
  private val resourceIdentity = style.contents.layerToken(id)

  override suspend fun getProperty(name: String): JsonElement? = read {
    style.layerProperty(id, name)
  }

  internal fun setLayoutProperty(name: String, value: JsonElement) {
    setProperty(name, value)
  }

  internal fun setPaintProperty(name: String, value: JsonElement) {
    setProperty(name, value)
  }

  internal fun setPaintTransition(property: String, options: TransitionOptions?) {
    setPaintProperty(
      property + TransitionSuffix,
      options?.scaledBy(style.animatorDurationScale)?.toTransitionJson() ?: ClearedTransition,
    )
  }

  override suspend fun getPaintTransition(property: String): TransitionOptions? =
    getProperty(property + TransitionSuffix)?.toTransitionOptions()

  internal fun setRootProperty(name: String, value: JsonElement) {
    require(name !in FixedRootProperties) {
      "'$name' is fixed for the generation of $type layer '$id'"
    }
    setProperty(name, value)
  }

  internal fun clearFilter() {
    setProperty("filter", JsonNull)
  }

  private fun setProperty(name: String, value: JsonElement) {
    styleState.owner.requireOpen()
    if (!isLive()) {
      MapLog.w { "$type layer '$id' ignored a write to '$name': the handle has expired" }
      return
    }
    styleState.requireLayerWritable(id)
    try {
      style.setLayerProperty(id, name, value)
    } catch (error: StyleMutationException) {
      reportRejectedStyleWrite("$type layer '$id'", null, error)
    }
  }

  override val asMutable: MutableLayerHandle?
    get() {
      styleState.owner.requireOpen()
      return if (isLive() && styleState.isLayerWritable(id)) MutableLayerHandleImpl(this) else null
    }

  private fun isResourceCurrent(): Boolean =
    resourceIdentity != null && style.contents.layerToken(id) === resourceIdentity

  /** False once the loaded style reloads or this layer is removed or replaced. */
  private fun isLive(): Boolean = styleState.isStyleLive(style) && isResourceCurrent()

  /** Returns null when this handle has expired, including during [action]. */
  private suspend fun <T> read(action: suspend () -> T?): T? {
    styleState.owner.requireOpen()
    // A close during the read is a style change, not a use after close.
    return styleState.readHandle(style, ::isResourceCurrent, action)
  }

  private companion object {
    val FixedRootProperties = setOf("source", "source-layer")
  }
}

internal fun StyleBinding.layerHandle(
  summary: LayerSummary,
  styleState: MapStyleState,
): LayerHandle {
  requireCurrent()
  return LayerHandleImpl(
    id = summary.id,
    type = summary.type,
    source = summary.source,
    sourceLayer = summary.sourceLayer,
    style = this,
    styleState = styleState,
  )
}

private class MutableLayerHandleImpl(private val layer: LayerHandleImpl) :
  MutableLayerHandle, LayerHandle by layer {
  override fun setLayoutProperty(name: String, value: JsonElement) =
    layer.setLayoutProperty(name, value)

  override fun setPaintProperty(name: String, value: JsonElement) =
    layer.setPaintProperty(name, value)

  override fun setRootProperty(name: String, value: JsonElement) =
    layer.setRootProperty(name, value)

  override fun setPaintTransition(property: String, options: TransitionOptions?) =
    layer.setPaintTransition(property, options)

  override fun clearFilter() = layer.clearFilter()
}
