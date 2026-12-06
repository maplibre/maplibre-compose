package org.maplibre.compose.map

import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.MetalSurfaceTarget
import org.maplibre.compose.map.internal.MetalTextureTarget
import org.maplibre.compose.map.internal.OpenGlTextureTarget
import org.maplibre.compose.map.internal.TextureRingTarget
import org.maplibre.compose.map.internal.firstSlot
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MetalDeviceDescriptor
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.withMetalTexture
import org.maplibre.nativeffi.wrapMetal

internal actual fun attachPlatformTarget(
  map: MapHandle,
  target: MapRenderTarget,
  extent: MapExtent,
  device: GpuDeviceHandle?,
  options: RenderSessionAttachOptions,
): RenderSessionHandle = error("Unsupported platform target: $target")

internal actual fun replacePlatformTarget(
  session: RenderSessionHandle,
  target: MapRenderTarget,
  extent: MapExtent,
): Completion<*> = error("Unsupported platform target: $target")

internal actual fun wrapPlatformDevice(target: MapRenderTarget): GpuDeviceHandle? =
  when (target) {
    is MetalTextureTarget -> wrapMetalDevice(target.device)
    is MetalSurfaceTarget -> target.device.takeUnless { it.isNull }?.let(::wrapMetalDevice)
    else -> null
  }

internal actual fun AcquiredFrameHandle.textureSlot(target: MapRenderTarget): Int =
  if (target !is TextureRingTarget) 0
  else
    when (target.firstSlot) {
      is MetalTextureTarget -> withMetalTexture { it.slot.toInt() }
      is OpenGlTextureTarget -> withOpenGlTexture { it.slot.toInt() }
      else -> 0
    }

// The session renders on a queue of its own, and its frames are complete when acquired.
private fun wrapMetalDevice(device: NativePointer) =
  GpuDeviceHandle.wrapMetal(
    MetalDeviceDescriptor(
      device = device,
      commandQueue = NativePointer.NULL_POINTER,
    ),
  )
