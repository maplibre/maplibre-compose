package org.maplibre.compose.map

import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MetalSurfaceTarget
import org.maplibre.compose.mlnffi.MetalTextureTarget
import org.maplibre.compose.mlnffi.MlnFfiRenderTarget
import org.maplibre.compose.mlnffi.TextureRingTarget
import org.maplibre.compose.mlnffi.VulkanImageTarget
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.LogicalSize
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MetalBorrowedTexture
import org.maplibre.nativeffi.MetalBorrowedTextureDescriptor
import org.maplibre.nativeffi.MetalBorrowedTextureReplacement
import org.maplibre.nativeffi.MetalContextDescriptor
import org.maplibre.nativeffi.MetalSurfaceDescriptor
import org.maplibre.nativeffi.MetalSurfaceReplacement
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.RenderSessionAttachOptions
import org.maplibre.nativeffi.RenderSessionHandle
import org.maplibre.nativeffi.VulkanBorrowedTexture
import org.maplibre.nativeffi.VulkanBorrowedTextureDescriptor
import org.maplibre.nativeffi.VulkanBorrowedTextureReplacement

internal expect fun attachPlatformTarget(
  map: MapHandle,
  target: MlnFfiRenderTarget,
  extent: MapExtent,
  options: RenderSessionAttachOptions,
): RenderSessionHandle

/**
 * The index in [target]'s [TextureRingTarget.slots] of the texture that this acquired frame is in.
 * Any other target holds one texture, in slot 0.
 */
internal expect fun AcquiredFrameHandle.textureSlot(target: MlnFfiRenderTarget): Int

/** Gives [session] the window or textures of [target]. */
internal expect fun replacePlatformTarget(
  session: RenderSessionHandle,
  target: MlnFfiRenderTarget,
  extent: MapExtent,
): Completion<*>

/** The slots of a ring, or a single-element list for a single texture target. */
internal inline fun <reified T : MlnFfiRenderTarget> MlnFfiRenderTarget.slotsOf(): List<T> =
  when (this) {
    is TextureRingTarget -> slots.map { it as T }
    else -> listOf(this as T)
  }

/**
 * The target's size in logical pixels, which the map's scale factor turns into pixels. MapLibre
 * rejects an empty size.
 */
internal fun MapExtent.toLogicalSize() =
  LogicalSize(width = width.coerceAtLeast(1).toUInt(), height = height.coerceAtLeast(1).toUInt())

internal fun List<VulkanImageTarget>.toVulkanDescriptor(
  extent: MapExtent,
): VulkanBorrowedTextureDescriptor {
  val first = first()
  return VulkanBorrowedTextureDescriptor(
    logicalSize = extent.toLogicalSize(),
    physicalWidth = extent.physicalWidth.coerceAtLeast(1).toUInt(),
    physicalHeight = extent.physicalHeight.coerceAtLeast(1).toUInt(),
    context = first.context.toFfi(),
    textures = map(VulkanImageTarget::toBorrowedTexture),
    format = first.format.toUInt(),
    finalLayout = first.finalLayout.toUInt(),
    owner = first.owner,
  )
}

internal fun List<VulkanImageTarget>.toVulkanReplacement(extent: MapExtent) =
  VulkanBorrowedTextureReplacement(
    logicalSize = extent.toLogicalSize(),
    physicalWidth = extent.physicalWidth.coerceAtLeast(1).toUInt(),
    physicalHeight = extent.physicalHeight.coerceAtLeast(1).toUInt(),
    textures = map(VulkanImageTarget::toBorrowedTexture),
  )

private fun VulkanImageTarget.toBorrowedTexture() =
  VulkanBorrowedTexture(image = image.address.toULong(), imageView = imageView.address.toULong())

internal fun List<MetalTextureTarget>.toMetalDescriptor(extent: MapExtent) =
  MetalBorrowedTextureDescriptor(
    logicalSize = extent.toLogicalSize(),
    physicalWidth = extent.physicalWidth.coerceAtLeast(1).toUInt(),
    physicalHeight = extent.physicalHeight.coerceAtLeast(1).toUInt(),
    textures = map { MetalBorrowedTexture(NativePointer.ofAddress(it.texture.address)) },
    // The session renders on a queue of its own, and its frames are complete when acquired.
    commandQueue = NativePointer.NULL_POINTER,
  )

internal fun List<MetalTextureTarget>.toMetalReplacement(extent: MapExtent) =
  MetalBorrowedTextureReplacement(
    logicalSize = extent.toLogicalSize(),
    physicalWidth = extent.physicalWidth.coerceAtLeast(1).toUInt(),
    physicalHeight = extent.physicalHeight.coerceAtLeast(1).toUInt(),
    textures = map { MetalBorrowedTexture(NativePointer.ofAddress(it.texture.address)) },
  )

internal fun MetalSurfaceTarget.toDescriptor(extent: MapExtent) =
  MetalSurfaceDescriptor(
    logicalSize = extent.toLogicalSize(),
    context = MetalContextDescriptor(device = NativePointer.ofAddress(device.address)),
    layer = NativePointer.ofAddress(layer.address),
  )

internal fun MetalSurfaceTarget.toReplacement(extent: MapExtent) =
  MetalSurfaceReplacement(
    logicalSize = extent.toLogicalSize(),
    layer = NativePointer.ofAddress(layer.address),
  )

/** Loads platform graphics libraries before the FFI resolves their entry points. */
internal expect fun initializePlatformGraphics(backends: Set<MapRenderBackend>)
