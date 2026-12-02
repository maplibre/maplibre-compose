package org.maplibre.compose.map

import org.maplibre.compose.desktop.bridge.MacAngleLibraries
import org.maplibre.compose.desktop.bridge.ensureVulkanFunctionProvider
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MetalSurfaceTarget
import org.maplibre.compose.mlnffi.MetalTextureTarget
import org.maplibre.compose.mlnffi.MlnFfiRenderTarget
import org.maplibre.compose.mlnffi.OpenGlTextureTarget
import org.maplibre.compose.mlnffi.TextureRingTarget
import org.maplibre.compose.mlnffi.VulkanImageTarget
import org.maplibre.compose.mlnffi.firstSlot
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.attachMetalBorrowedTexture
import org.maplibre.nativeffi.attachMetalSurface
import org.maplibre.nativeffi.attachVulkanBorrowedTexture
import org.maplibre.nativeffi.setMetalBorrowedTextureTarget
import org.maplibre.nativeffi.setMetalSurfaceTarget
import org.maplibre.nativeffi.setVulkanBorrowedTextureTarget
import org.maplibre.nativeffi.withMetalTexture
import org.maplibre.nativeffi.withVulkanTexture

internal actual fun attachPlatformTarget(
  map: MapHandle,
  target: MlnFfiRenderTarget,
  extent: MapExtent,
  options: RenderSessionAttachOptions,
): RenderSessionHandle =
  when (val first = target.firstSlot) {
    is VulkanImageTarget ->
      map.attachVulkanBorrowedTexture(
        target.slotsOf<VulkanImageTarget>().toVulkanDescriptor(extent),
        options,
      )
    is MetalTextureTarget ->
      map.attachMetalBorrowedTexture(
        target.slotsOf<MetalTextureTarget>().toMetalDescriptor(extent),
        options,
      )
    is MetalSurfaceTarget -> map.attachMetalSurface(first.toDescriptor(extent), options)
    else -> error("Unsupported platform target: $target")
  }

internal actual fun replacePlatformTarget(
  session: RenderSessionHandle,
  target: MlnFfiRenderTarget,
  extent: MapExtent,
): Completion<*> =
  when (val first = target.firstSlot) {
    is VulkanImageTarget ->
      session.setVulkanBorrowedTextureTarget(
        target.slotsOf<VulkanImageTarget>().toVulkanReplacement(extent),
      )
    is MetalTextureTarget ->
      session.setMetalBorrowedTextureTarget(
        target.slotsOf<MetalTextureTarget>().toMetalReplacement(extent),
      )
    is MetalSurfaceTarget -> session.setMetalSurfaceTarget(first.toReplacement(extent))
    else -> error("Unsupported platform target: $target")
  }

internal actual fun AcquiredFrameHandle.textureSlot(target: MlnFfiRenderTarget): Int =
  if (target !is TextureRingTarget) 0
  else
    when (target.firstSlot) {
      is MetalTextureTarget -> withMetalTexture { it.slot.toInt() }
      is VulkanImageTarget -> withVulkanTexture { it.slot.toInt() }
      is OpenGlTextureTarget -> withOpenGlTexture { it.slot.toInt() }
      else -> 0
    }

internal actual fun initializePlatformGraphics(backends: Set<MapRenderBackend>) {
  if (System.getProperty("os.name").startsWith("Mac")) {
    if (MapRenderBackend.OpenGl in backends) MacAngleLibraries.load()
    if (MapRenderBackend.Vulkan in backends) ensureVulkanFunctionProvider()
  }
}
