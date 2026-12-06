package org.maplibre.compose.mlnffi

import androidx.compose.runtime.Immutable
import org.maplibre.compose.map.MapExtent
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.OpenGlContextDescriptor
import org.maplibre.nativeffi.VulkanBorrowedTexture
import org.maplibre.nativeffi.VulkanContextDescriptor

/**
 * A platform window that MapLibre presents to with a graphics context that it creates, rendering on
 * its own worker. A platform source set defines each kind and attaches it through
 * `attachPlatformTarget`.
 */
internal interface PlatformWindowTarget : MlnFfiRenderTarget {
  /** The platform's window object. A different one needs the session to present to it instead. */
  val window: Any
}

/** A `VkImage` MapLibre renders into. */
@Immutable
internal data class VulkanImageTarget(
  /** The Vulkan context owning [texture]. */
  val context: VulkanContextDescriptor,
  /** The `VkImage` and its `VkImageView`. */
  val texture: VulkanBorrowedTexture,
  /** `VkFormat` of [texture]. */
  val format: UInt,
  /** `VkImageLayout` MapLibre must leave [texture] in for the host to consume it. */
  val finalLayout: UInt,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.Vulkan
}

/** An `id<MTLTexture>` MapLibre renders into. */
@Immutable
internal data class MetalTextureTarget(
  /** `id<MTLDevice>` that owns [texture]. The session renders on it. */
  val device: NativePointer,
  /** `id<MTLTexture>`. */
  val texture: NativePointer,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.Metal
}

/**
 * A `CAMetalLayer` MapLibre renders into and presents directly.
 *
 * The session writes the layer's `drawableSize` from [extent]'s physical size when it attaches,
 * resizes, or retargets.
 */
@Immutable
internal data class MetalSurfaceTarget(
  /** `id<MTLDevice>` for the session, or a null pointer for the system default device. */
  val device: NativePointer,
  /** The `CAMetalLayer` MapLibre presents through. */
  val layer: NativePointer,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.Metal
}

/**
 * An OpenGL texture MapLibre renders into. OpenGL work is bound to whichever context is current on
 * the calling thread, so the target carries [makeContextCurrent] as well as its context.
 *
 * The session renders with a context of its own in [context]'s share group.
 */
@Immutable
internal data class OpenGlTextureTarget(
  /** The context [textureName] belongs to. */
  val context: OpenGlContextDescriptor,
  /** GL texture name. */
  val textureName: Int,
  /** GL texture target, such as `GL_TEXTURE_2D`. */
  val textureTarget: Int,
  /**
   * Makes the context owning this texture current on the calling thread.
   *
   * The session calls this before any OpenGL work touching the target. It must be safe to call when
   * the context is already current.
   */
  val makeContextCurrent: () -> Unit,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.OpenGl
}

/** A platform-native OpenGL surface MapLibre renders into and presents directly. */
@Immutable
internal data class OpenGlSurfaceTarget(
  /** The context for [surface]. */
  val context: OpenGlContextDescriptor,
  /** Provider-native surface handle. */
  val surface: NativePointer,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.OpenGl
}

/**
 * A ring of textures that MapLibre renders into, one frame per texture: the session renders the
 * next frame into a texture that the host doesn't hold, so a ring of two lets it render while the
 * host draws the previous frame. An acquired frame's [MlnFfiMapFrame.slot] names its texture in
 * [slots].
 *
 * Every slot is a [MetalTextureTarget], [VulkanImageTarget], or [OpenGlTextureTarget] of one kind,
 * extent, and generation, on one device or context.
 */
@Immutable
internal data class TextureRingTarget(val slots: List<MlnFfiRenderTarget>) : MlnFfiRenderTarget {
  init {
    require(slots.isNotEmpty()) { "A texture ring needs at least one texture" }
    val first = slots.first()
    require(
      first is MetalTextureTarget || first is VulkanImageTarget || first is OpenGlTextureTarget,
    ) {
      "A texture ring can't hold $first"
    }
    require(
      slots.all {
        it::class == first::class && it.extent == first.extent && it.generation == first.generation
      },
    ) {
      "A texture ring's textures must share their kind, extent, and generation"
    }
  }

  override val backend: MapRenderBackend
    get() = slots.first().backend

  override val extent: MapExtent
    get() = slots.first().extent

  override val generation: Long
    get() = slots.first().generation
}

/** The target that describes each texture of this one: a ring's first slot, or this target. */
internal val MlnFfiRenderTarget.firstSlot: MlnFfiRenderTarget
  get() = (this as? TextureRingTarget)?.slots?.first() ?: this
