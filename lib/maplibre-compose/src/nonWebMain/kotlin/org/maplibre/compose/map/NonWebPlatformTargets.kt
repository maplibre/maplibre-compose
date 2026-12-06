package org.maplibre.compose.map

import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.MetalSurfaceTarget
import org.maplibre.compose.map.internal.MetalTextureTarget
import org.maplibre.compose.map.internal.OpenGlSurfaceTarget
import org.maplibre.compose.map.internal.OpenGlTextureTarget
import org.maplibre.compose.map.internal.TextureRingTarget
import org.maplibre.compose.map.internal.VulkanImageTarget
import org.maplibre.compose.map.internal.firstSlot
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MetalBorrowedTexture
import org.maplibre.nativeffi.MetalBorrowedTexturesTarget
import org.maplibre.nativeffi.MetalLayerTarget
import org.maplibre.nativeffi.OpenGlBorrowedTexture
import org.maplibre.nativeffi.OpenGlBorrowedTexturesTarget
import org.maplibre.nativeffi.OpenGlSurfaceTarget as FfiOpenGlSurfaceTarget
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.VulkanBorrowedTexturesTarget

/**
 * Attaches a session to a target that only a platform source set defines, such as a window, on
 * [device].
 */
internal expect fun attachPlatformTarget(
  map: MapHandle,
  target: MapRenderTarget,
  extent: MapExtent,
  device: GpuDeviceHandle?,
  options: RenderSessionAttachOptions,
): RenderSessionHandle

/**
 * The index in [target]'s [TextureRingTarget.slots] of the texture that this acquired frame is in.
 * Any other target holds one texture, in slot 0.
 */
internal expect fun AcquiredFrameHandle.textureSlot(target: MapRenderTarget): Int

/** Gives [session] the window of a target that only a platform source set defines. */
internal expect fun replacePlatformTarget(
  session: RenderSessionHandle,
  target: MapRenderTarget,
  extent: MapExtent,
): Completion<*>

/** Attaches a session that renders into [target] on [device]. */
internal fun MapHandle.attachTarget(
  target: MapRenderTarget,
  extent: MapExtent,
  device: GpuDeviceHandle?,
  options: RenderSessionAttachOptions,
): RenderSessionHandle =
  target.toRenderTarget(extent)?.let { attach(it, device, options) }
    ?: attachPlatformTarget(this, target, extent, device, options)

/** Gives [session] [target]; a session renders only into targets of its device. */
internal fun RenderSessionHandle.replaceTarget(
  target: MapRenderTarget,
  extent: MapExtent,
): Completion<*> =
  target.toRenderTarget(extent)?.let { setTarget(it) }
    ?: replacePlatformTarget(this, target, extent)

/**
 * Wraps the host's Vulkan or Metal device that owns [target], so that a session renders into the
 * host's GPU objects. Returns null for a target whose session creates its own device.
 */
internal expect fun wrapPlatformDevice(target: MapRenderTarget): GpuDeviceHandle?

/**
 * The device a session on [target] renders on, which the caller releases once the session's release
 * completes, or null for a device that the session creates and releases itself.
 */
internal fun wrapTargetDevice(target: MapRenderTarget): GpuDeviceHandle? =
  when (val slot = target.firstSlot) {
    is OpenGlTextureTarget -> GpuDeviceHandle.wrapOpenGl(slot.context)
    is OpenGlSurfaceTarget -> GpuDeviceHandle.wrapOpenGl(slot.context)
    else -> wrapPlatformDevice(slot)
  }

/**
 * Identifies the host GPU objects that a session on this target renders with. A session renders on
 * the device it attached with, so it can move only to targets with an equal key.
 */
internal val MapRenderTarget.deviceKey: Any?
  get() =
    when (val slot = firstSlot) {
      is VulkanImageTarget -> slot.context
      is MetalTextureTarget -> slot.device
      is MetalSurfaceTarget -> slot.device
      is OpenGlTextureTarget -> slot.context
      is OpenGlSurfaceTarget -> slot.context
      else -> null
    }

/**
 * The FFI render target that renders into [this] at [extent], or null for a target that only a
 * platform source set defines. A texture target is a borrowed ring of its one texture.
 */
private fun MapRenderTarget.toRenderTarget(extent: MapExtent): RenderTarget? =
  when (this) {
    is TextureRingTarget -> borrowedRing(slots, extent)
    is VulkanImageTarget,
    is MetalTextureTarget,
    is OpenGlTextureTarget -> borrowedRing(listOf(this), extent)
    is MetalSurfaceTarget ->
      RenderTarget.MetalLayer(
        MetalLayerTarget(
          logicalSize = extent.toLogicalSize(),
          layer = layer,
        ),
      )
    is OpenGlSurfaceTarget ->
      RenderTarget.OpenGlSurface(
        FfiOpenGlSurfaceTarget(
          logicalSize = extent.toLogicalSize(),
          surface = surface,
        ),
      )
    else -> null
  }

/** The borrowed ring of [slots]' textures, which share their kind and format. */
private fun borrowedRing(slots: List<MapRenderTarget>, extent: MapExtent): RenderTarget {
  val logicalSize = extent.toLogicalSize()
  val physicalWidth = extent.physicalWidth.coerceAtLeast(1).toUInt()
  val physicalHeight = extent.physicalHeight.coerceAtLeast(1).toUInt()
  return when (val first = slots.first()) {
    is VulkanImageTarget ->
      RenderTarget.VulkanBorrowedTextures(
        VulkanBorrowedTexturesTarget(
          logicalSize = logicalSize,
          physicalWidth = physicalWidth,
          physicalHeight = physicalHeight,
          textures = slots.map { (it as VulkanImageTarget).texture },
          format = first.format,
          finalLayout = first.finalLayout,
        ),
      )
    is MetalTextureTarget ->
      RenderTarget.MetalBorrowedTextures(
        MetalBorrowedTexturesTarget(
          logicalSize = logicalSize,
          physicalWidth = physicalWidth,
          physicalHeight = physicalHeight,
          textures = slots.map { MetalBorrowedTexture((it as MetalTextureTarget).texture) },
        ),
      )
    is OpenGlTextureTarget ->
      RenderTarget.OpenGlBorrowedTextures(
        OpenGlBorrowedTexturesTarget(
          logicalSize = logicalSize,
          physicalWidth = physicalWidth,
          physicalHeight = physicalHeight,
          textures =
            slots.map { OpenGlBorrowedTexture((it as OpenGlTextureTarget).textureName.toUInt()) },
          target = first.textureTarget.toUInt(),
        ),
      )
    else -> error("A borrowed ring can't hold $first")
  }
}
