package org.maplibre.compose.map.internal

import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.ExportedRingTarget as FfiExportedRingTarget
import org.maplibre.nativeffi.GpuDeviceDescriptor
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.MetalBorrowedTexturesTarget
import org.maplibre.nativeffi.MetalDeviceDescriptor
import org.maplibre.nativeffi.MetalLayerTarget
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.OffscreenTarget
import org.maplibre.nativeffi.OpenGlBorrowedTexturesTarget
import org.maplibre.nativeffi.OpenGlSurfaceTarget as FfiOpenGlSurfaceTarget
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.VulkanBorrowedTexturesTarget
import org.maplibre.nativeffi.VulkanDeviceDescriptor

/** Attaches a target that renders into [target] on [device]. */
internal fun MapHandle.attachTarget(
  target: MapRenderTarget,
  extent: MapExtent,
  device: GpuDeviceHandle?,
  options: RenderAttachOptions,
): Completion<Unit> =
  when (target) {
    is PlatformWindowTarget -> target.attach(this, extent, device, options)
    else -> attachTarget(target.toRenderTarget(extent), device, options)
  }

/** Gives this map [target]; an attached map renders only into targets of its device. */
internal fun MapHandle.replaceTarget(
  target: MapRenderTarget,
  extent: MapExtent,
): Completion<*> =
  when (target) {
    is PlatformWindowTarget -> target.replaceTarget(this, extent)
    else -> setTarget(target.toRenderTarget(extent))
  }

/**
 * The device a session on [target] renders on, which the caller releases once the session's release
 * completes, or null for a device that the session creates and releases itself.
 */
internal fun acquireTargetDevice(target: MapRenderTarget): DeviceLease<GpuDeviceHandle>? =
  if (target is PlatformWindowTarget) target.acquireDevice()
  else wrapTargetDevice(target)?.let { DeviceLease(it) }

private fun wrapTargetDevice(target: MapRenderTarget): GpuDeviceHandle? =
  when (val slot = target.firstSlot) {
    is ExportedRingTarget ->
      when (val spec = slot.device) {
        is ExportedRingDevice.Wrapped -> GpuDeviceHandle.wrap(spec.descriptor)
        is ExportedRingDevice.Created ->
          try {
            GpuDeviceHandle.create(spec.options)
          } catch (error: MaplibreException) {
            if (error.status != Status.NOT_FOUND) throw error
            throw BridgeUnavailableException(
              "MapLibre has no graphics device that matches the window's",
              error,
            )
          }
      }
    is VulkanImageTarget ->
      GpuDeviceHandle.wrap(
        GpuDeviceDescriptor.Vulkan(VulkanDeviceDescriptor(context = slot.context)),
      )
    is MetalTextureTarget -> wrapMetalDevice(slot.device)
    is MetalSurfaceTarget -> slot.device.takeUnless { it.isNull }?.let(::wrapMetalDevice)
    is OpenGlTextureTarget -> GpuDeviceHandle.wrap(slot.context)
    is OpenGlSurfaceTarget -> GpuDeviceHandle.wrap(slot.context)
    else -> null
  }

// The session renders on a queue of its own, and its frames are complete when acquired.
private fun wrapMetalDevice(device: NativePointer): GpuDeviceHandle =
  GpuDeviceHandle.wrap(
    GpuDeviceDescriptor.Metal(
      MetalDeviceDescriptor(
        device = device,
        commandQueue = NativePointer.NULL_POINTER,
      ),
    ),
  )

/**
 * Identifies the host GPU objects that a session on this target renders with. A session renders on
 * the device it attached with, so it can move only to targets with an equal key.
 */
internal val MapRenderTarget.deviceKey: Any?
  get() =
    when (val slot = firstSlot) {
      is ExportedRingTarget -> slot.device
      is VulkanImageTarget -> slot.context
      is MetalTextureTarget -> slot.device
      is MetalSurfaceTarget -> slot.device
      is OpenGlTextureTarget -> slot.context
      is OpenGlSurfaceTarget -> slot.context
      else -> null
    }

/**
 * The FFI render target that renders into [this] at [extent]. A texture target is a borrowed ring
 * of its one texture.
 */
private fun MapRenderTarget.toRenderTarget(extent: MapExtent): RenderTarget =
  when (this) {
    is ExportedRingTarget ->
      RenderTarget.ExportedRing(
        FfiExportedRingTarget(
          logicalSize = extent.toLogicalSize(),
          textureCount = textureCount,
          exportKinds = exportKinds,
        ),
      )
    is ReadbackTarget -> RenderTarget.Offscreen(OffscreenTarget(extent.toLogicalSize()))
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
    else -> error("Unsupported render target: $this")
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
          textures = slots.map { (it as MetalTextureTarget).texture },
        ),
      )
    is OpenGlTextureTarget ->
      RenderTarget.OpenGlBorrowedTextures(
        OpenGlBorrowedTexturesTarget(
          logicalSize = logicalSize,
          physicalWidth = physicalWidth,
          physicalHeight = physicalHeight,
          textures = slots.map { (it as OpenGlTextureTarget).textureName.toUInt() },
          target = first.textureTarget.toUInt(),
        ),
      )
    else -> error("A borrowed ring can't hold $first")
  }
}
