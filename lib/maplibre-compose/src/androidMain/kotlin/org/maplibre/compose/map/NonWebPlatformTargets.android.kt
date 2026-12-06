package org.maplibre.compose.map

import org.maplibre.compose.map.internal.AndroidSurfaceTarget
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.OpenGlTextureTarget
import org.maplibre.compose.map.internal.TextureRingTarget
import org.maplibre.compose.map.internal.VulkanImageTarget
import org.maplibre.compose.map.internal.firstSlot
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuDeviceOptions
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.VulkanDeviceDescriptor
import org.maplibre.nativeffi.attachAndroidSurface
import org.maplibre.nativeffi.setAndroidSurfaceTarget
import org.maplibre.nativeffi.withVulkanTexture
import org.maplibre.nativeffi.wrapVulkan

internal actual fun attachPlatformTarget(
  map: MapHandle,
  target: MapRenderTarget,
  extent: MapExtent,
  device: GpuDeviceHandle?,
  options: RenderSessionAttachOptions,
): RenderSessionHandle =
  when (target) {
    is AndroidSurfaceTarget ->
      map.attachAndroidSurface(target.surface, extent.toLogicalSize(), device, options)
    else -> error("Unsupported platform target: $target")
  }

internal actual fun replacePlatformTarget(
  session: RenderSessionHandle,
  target: MapRenderTarget,
  extent: MapExtent,
): Completion<*> =
  when (target) {
    is AndroidSurfaceTarget ->
      session.setAndroidSurfaceTarget(target.surface, extent.toLogicalSize())
    else -> error("Unsupported platform target: $target")
  }

internal actual fun wrapPlatformDevice(target: MapRenderTarget): GpuDeviceHandle? =
  when (target) {
    // One runtime carries both backends, so the device picks the one the map renders with.
    is AndroidSurfaceTarget ->
      GpuDeviceHandle.create(GpuDeviceOptions(backend = target.backend.ffi))
    is VulkanImageTarget ->
      GpuDeviceHandle.wrapVulkan(VulkanDeviceDescriptor(context = target.context))
    else -> null
  }

internal actual fun AcquiredFrameHandle.textureSlot(target: MapRenderTarget): Int =
  if (target !is TextureRingTarget) 0
  else
    when (target.firstSlot) {
      is VulkanImageTarget -> withVulkanTexture { it.slot.toInt() }
      is OpenGlTextureTarget -> withOpenGlTexture { it.slot.toInt() }
      else -> 0
    }
