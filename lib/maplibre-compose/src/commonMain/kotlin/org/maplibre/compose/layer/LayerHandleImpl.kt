package org.maplibre.compose.layer

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.style.StyleHandleOperationGuard
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.internal.ClearedTransition
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.TransitionSuffix
import org.maplibre.compose.style.internal.scaledBy
import org.maplibre.compose.style.internal.toTransitionJson
import org.maplibre.compose.style.internal.toTransitionOptions

internal class LayerHandleImpl
internal constructor(
  override val id: String,
  override val type: String,
  override val source: String?,
  override val sourceLayer: String?,
  private val style: StyleBinding,
  private val isCurrentResource: () -> Boolean,
  private val operations: StyleHandleOperationGuard,
) : LayerHandle {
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
    write(name) {
      operations.requireLayerWritable(id)
      operations.post("$type layer '$id'", isCurrentResource) {
        style.setLayerProperty(id, name, value)
      }
    }
  }

  override val asMutable: MutableLayerHandle?
    get() {
      operations.requireOpen()
      return if (isLive() && operations.isLayerWritable(id)) MutableLayerHandleImpl(this) else null
    }

  /** False once the loaded style reloads or this layer is removed or replaced. */
  private fun isLive(): Boolean = operations.isReady() && style.isLoaded && isCurrentResource()

  /** Runs [action] while this handle is live; an expired handle logs and does nothing. */
  private inline fun write(name: String, action: () -> Unit) {
    operations.requireOpen()
    if (isLive()) action()
    else MapLog.w { "$type layer '$id' ignored a write to '$name': the handle has expired" }
  }

  /** Returns null when this handle has expired, including during [action]. */
  private suspend fun <T> read(action: suspend () -> T?): T? {
    operations.requireOpen()
    // A close during the read is a style change, not a use after close.
    return operations.read(isCurrentResource, action)
  }

  private companion object {
    val FixedRootProperties = setOf("source", "source-layer")
  }
}

internal fun StyleBinding.layerHandle(
  summary: LayerSummary,
  isCurrentResource: () -> Boolean,
  operations: StyleHandleOperationGuard,
): LayerHandle {
  requireCurrent()
  return LayerHandleImpl(
    id = summary.id,
    type = summary.type,
    source = summary.source,
    sourceLayer = summary.sourceLayer,
    style = this,
    isCurrentResource = isCurrentResource,
    operations = operations,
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
