@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.DesktopGpuContext
import org.maplibre.compose.map.DesktopMapPresentationHostImpl
import org.maplibre.compose.map.internal.ExportedRingDevice
import org.maplibre.compose.map.internal.ExportedRingTarget
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.nativeffi.AcquiredFrameTexture
import org.maplibre.nativeffi.AcquiredFrameTextureKind
import org.maplibre.nativeffi.GpuExportKindFlag

/**
 * Desktop host backed by MapLibre Native FFI's [ExportedRingTarget].
 *
 * MapLibre allocates, resizes, and owns the ring textures on its own GPU worker thread. Subclasses
 * supply the device specification for [acquireFrame] and import each acquired frame's exported
 * handle on Compose's GPU thread in [importFrame].
 */
internal abstract class ExportedRingMapHost<C : DesktopGpuContext, T : Any>(
  protected val presentationHost: DesktopMapPresentationHostImpl<C>,
  final override val backends: RenderBackendPair,
  private val exportKinds: GpuExportKindFlag,
  private val textureKind: AcquiredFrameTextureKind,
  rendererThreadName: String,
) : MapHost {
  protected val producer: MapRenderBackend
    get() = backends.producer

  private val rendererThread = MapRendererThread(rendererThreadName)
  protected val frameCompletion = ComposeFrameCompletion()
  private var targetGeneration = 1L
  private val slots = mutableMapOf<SlotKey, ImportedSlot<T>>()
  private var activeGeneration: GenerationExtent? = null
  private var retiredGeneration: GenerationExtent? = null

  /**
   * Resolves the FFI device specification matching [context]. Called under [withPreparedContext]
   * before each frame.
   */
  protected abstract fun resolveDevice(context: C): ExportedRingDevice

  /** Returns a stable native identity for [texture] (pointer, handle, or fd). */
  protected abstract fun frameNativeKey(texture: AcquiredFrameTexture): Long

  /** Imports [texture] (sized [extent]) into Compose's [context] for presentation. */
  protected abstract fun importFrame(
    context: C,
    texture: AcquiredFrameTexture,
    extent: MapExtent,
  ): T

  /** Draws [texture] into Compose's [scope] using [context]. */
  protected abstract fun present(
    scope: DrawScope,
    context: C,
    texture: T,
    destination: MapDestination,
  ): Boolean

  /** Releases [texture] and any Skia surface wrapping it. Runs on Compose's GPU thread. */
  protected abstract fun releaseSlot(texture: T)

  /**
   * Releases or abandons Skia surfaces after Compose replaced its context. Subclasses whose context
   * was lost (such as OpenGL) abandon names without deleting them.
   */
  protected abstract fun onContextReplaced(textures: List<T>)

  /** Releases all Skia wrappers and imported textures during [close]. */
  protected abstract fun onCloseSlots(textures: List<T>)

  protected fun <R> withComposeContext(action: (C) -> R): R? = presentationHost.withContext(action)

  protected fun <R> withPreparedContext(action: (C) -> R): R? = withComposeContext { context ->
    frameCompletion.prepare(context.skiaContext, ::contextReplaced)
    action(context)
  }

  protected fun clearSlots() {
    targetGeneration += 1
    val existing = slots.values.map { it.texture }
    slots.clear()
    activeGeneration = null
    retiredGeneration = null
    existing.closeEach(::releaseSlot)
  }

  private fun releaseGeneration(generation: GenerationExtent) {
    val matching = slots.keys.filter { it.generation == generation }
    val textures = matching.mapNotNull { slots.remove(it)?.texture }
    textures.closeEach(::releaseSlot)
  }

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
    withPreparedContext { context ->
      val device = resolveDevice(context)
      MapFrameAcquisition.Acquired(
        MapFrame(
          target =
            ExportedRingTarget(
              device = device,
              exportKinds = exportKinds,
              textureCount = SharedTextureRingSize.toUInt(),
              backend = producer,
              extent = extent,
              generation = targetGeneration,
            ),
        ),
      )
    } ?: MapFrameAcquisition.NotReady

  override fun <R> withProducerAccess(frame: MapFrame, action: () -> R): R =
    withRendererAccess(action)

  override fun <R> withRendererAccess(action: () -> R): R = rendererThread.run(action)

  override fun enqueueRenderer(action: () -> Unit): Boolean = rendererThread.post(action)

  override fun completeProducerAccess(frame: MapFrame) {
    val acquired = frame.acquiredFrame
    frame.acquiredFrame = null
    val release = frame.releaseAfterReads

    val imported =
      if (acquired != null) {
        withComposeContext { context ->
          frameCompletion.adoptContext(context.skiaContext, ::contextReplaced)
          val frameExtent =
            frame.renderedExtent
              ?: acquired.getInfo().let {
                MapExtent.fromPhysical(it.width.toInt(), it.height.toInt(), it.scaleFactor)
              }
          val slot = frame.slot
          val generationKey =
            GenerationExtent(
              frame.target.generation,
              frameExtent.physicalWidth,
              frameExtent.physicalHeight,
            )
          if (activeGeneration != null && activeGeneration != generationKey) {
            val previousRetired = retiredGeneration
            if (previousRetired != null && previousRetired != generationKey) {
              releaseGeneration(previousRetired)
            }
            retiredGeneration = activeGeneration
          }
          if (retiredGeneration == generationKey) retiredGeneration = null
          activeGeneration = generationKey

          val slotKey = SlotKey(generationKey, slot)
          acquired.withTexture(textureKind) { exportedTexture ->
            val nativeKey = frameNativeKey(exportedTexture)
            val existing = slots[slotKey]
            if (existing == null || existing.nativeKey != nativeKey) {
              val texture = importFrame(context, exportedTexture, frameExtent)
              slots[slotKey] = ImportedSlot(nativeKey, texture)
              if (existing != null) releaseSlot(existing.texture)
            }
          }
          if (release != null) {
            frame.releaseAfterReads = null
            frameCompletion.holdFrame(release)
          }
        } != null
      } else {
        presentationHost.onGpuThread {
          if (release != null) {
            frame.releaseAfterReads = null
            frameCompletion.holdFrame(release)
          }
        }
        true
      }
    if (!imported && release != null) {
      frame.releaseAfterReads = null
      presentationHost.onGpuThread { release(false) }
    }
  }

  final override fun completeConsumerAccess() {
    // Advance the generation before the session detaches its exported ring so a replacement ring
    // that reuses closed FD numbers, handles, or pointers does not collide with retired slots,
    // while keeping the last rendered generation presentable until the new generation draws.
    val idle = presentationHost.onGpuThread {
      if (!frameCompletion.isIdle) false
      else {
        targetGeneration += 1
        true
      }
    }
    if (idle) return
    val completed =
      try {
        withPreparedContext { targetGeneration += 1 } != null
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        MapLog.w(error) { "Could not finish Compose map reads; abandoning the held frame" }
        false
      }
    if (!completed) {
      presentationHost.onGpuThread {
        targetGeneration += 1
        frameCompletion.abandon()
      }
    }
  }

  final override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean {
    if (target.backend != producer) return false
    return withComposeContext { context ->
      frameCompletion.adoptContext(context.skiaContext, ::contextReplaced)
      val generationKey =
        GenerationExtent(
          target.generation,
          target.extent.physicalWidth,
          target.extent.physicalHeight,
        )
      val entry = slots[SlotKey(generationKey, slot)] ?: return@withComposeContext false
      val drew = present(scope, context, entry.texture, destination)
      if (drew && generationKey == activeGeneration) {
        retiredGeneration?.let { retired ->
          retiredGeneration = null
          releaseGeneration(retired)
        }
      }
      drew
    } ?: false
  }

  private fun contextReplaced() {
    targetGeneration += 1
    val existing = slots.values.map { it.texture }
    slots.clear()
    activeGeneration = null
    retiredGeneration = null
    onContextReplaced(existing)
  }

  final override fun close() {
    try {
      try {
        completeConsumerAccess()
      } finally {
        try {
          presentationHost.onGpuThread { frameCompletion.abandon() }
        } finally {
          val existing = slots.values.map { it.texture }
          slots.clear()
          activeGeneration = null
          retiredGeneration = null
          onCloseSlots(existing)
        }
      }
    } finally {
      rendererThread.close()
    }
  }

  private data class GenerationExtent(val generation: Long, val width: Int, val height: Int)

  private data class SlotKey(val generation: GenerationExtent, val slot: Int)

  private class ImportedSlot<T>(val nativeKey: Long, val texture: T)
}
