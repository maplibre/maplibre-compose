package org.maplibre.compose.map.internal

import androidx.compose.runtime.Immutable
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.GpuDeviceDescriptor
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuDeviceOptions
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.VulkanBorrowedTexture
import org.maplibre.nativeffi.VulkanContextDescriptor
import org.maplibre.nativeffi.VulkanImageOwner

/** How an [ExportedRingTarget] obtains its FFI [GpuDeviceHandle]. */
internal interface ExportedRingDevice {
  val backend: MapRenderBackend?

  fun acquire(): DeviceLease<GpuDeviceHandle>

  /** Wraps a host-owned GPU device (for example, Compose's Metal device on macOS). */
  data class Wrapped(val descriptor: GpuDeviceDescriptor, override val backend: MapRenderBackend) :
    ExportedRingDevice {
    override fun acquire() = DeviceLease(GpuDeviceHandle.wrap(descriptor))
  }

  /** Creates a dedicated FFI GPU device matching the host's backend and adapter. */
  data class Created(val options: GpuDeviceOptions, override val backend: MapRenderBackend) :
    ExportedRingDevice {
    override fun acquire() = DeviceLease(GpuDeviceHandle.create(options))
  }
}

/**
 * A ring of textures allocated, resized, and exported by MapLibre Native FFI on its own worker.
 *
 * The host imports each acquired frame's texture (IOSurface/Metal texture, DXGI shared handle,
 * Android hardware buffer, or Vulkan opaque fd) and lets FFI manage ring allocations across resizes
 * and scale-factor changes.
 */
internal data class ExportedRingTarget(
  val device: ExportedRingDevice,
  val exportKinds: GpuExportKindFlag,
  val textureCount: UInt = 2u,
  val androidHardwareBufferUsage: ULong = 0uL,
  override val extent: MapExtent,
  override val generation: Long,
) : MapRenderTarget {
  override val backend: MapRenderBackend?
    get() = device.backend
}

/** One session's use of a device. Release it once, reporting whether the device was lost. */
internal class DeviceLease<T : AutoCloseable>(
  val handle: T,
  private val onRelease: (lost: Boolean) -> Unit = { handle.close() },
) {
  fun release(lost: Boolean = false) = onRelease(lost)
}

/**
 * An offscreen texture MapLibre allocates and owns on a device matching [backend]. After each
 * rendered frame, the presentation controller reads pixels back into [MapFrame.readback] for a host
 * that cannot share GPU memory with Compose.
 */
@Immutable
internal data class ReadbackTarget(
  override val backend: MapRenderBackend,
  override val extent: MapExtent,
  override val generation: Long,
) : MapRenderTarget

/**
 * A platform window that MapLibre presents to with a graphics context that it creates, rendering on
 * its own worker.
 */
internal interface PlatformWindowTarget : MapRenderTarget {
  /** Acquires the device the session renders on until it detaches. */
  fun acquireDevice(): DeviceLease<GpuDeviceHandle>

  /** Attaches this platform window target directly to [map]. */
  fun attach(
    map: MapHandle,
    extent: MapExtent,
    device: GpuDeviceHandle?,
    options: RenderAttachOptions,
  ): Completion<Unit>

  /** Replaces [map]'s target with this platform window target. */
  fun replaceTarget(map: MapHandle, extent: MapExtent): Completion<*>
}

/** A `VkImage` MapLibre renders into. */
@Immutable
internal data class VulkanImageTarget(
  /** The Vulkan context owning [texture]. */
  val context: VulkanContextDescriptor,
  /** The `VkPhysicalDeviceFeatures2` chain enabled on [context]'s device, or null if none. */
  val enabledFeatures: NativePointer = NativePointer.NULL_POINTER,
  /** The `VkImage` and its `VkImageView`. */
  val texture: VulkanBorrowedTexture,
  /** `VkFormat` of [texture]. */
  val format: UInt,
  /** `VkImageLayout` MapLibre must leave [texture] in for the host to consume it. */
  val finalLayout: UInt,
  /** The queue family MapLibre hands the image to after rendering. */
  val owner: VulkanImageOwner = VulkanImageOwner.GRAPHICS_QUEUE,
  override val extent: MapExtent,
  override val generation: Long,
  /** Width of the render attachment in pixels. The map still occupies [extent] on screen. */
  val imageWidth: Int = extent.physicalWidth,
) : MapRenderTarget {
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
) : MapRenderTarget {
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
) : MapRenderTarget {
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
  val context: GpuDeviceDescriptor,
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
) : MapRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.OpenGl
}

/** A platform-native OpenGL surface MapLibre renders into and presents directly. */
@Immutable
internal data class OpenGlSurfaceTarget(
  /** The context for [surface]. */
  val context: GpuDeviceDescriptor,
  /** Provider-native surface handle. */
  val surface: NativePointer,
  override val extent: MapExtent,
  override val generation: Long,
) : MapRenderTarget {
  override val backend: MapRenderBackend
    get() = MapRenderBackend.OpenGl
}

/**
 * A ring of textures that MapLibre renders into, one frame per texture: the session renders the
 * next frame into a texture that the host doesn't hold, so a ring of two lets it render while the
 * host draws the previous frame. An acquired frame's [MapFrame.slot] names its texture in [slots].
 *
 * Every slot is a [MetalTextureTarget], [VulkanImageTarget], or [OpenGlTextureTarget] of one kind,
 * extent, and generation, on one device or context.
 */
@Immutable
internal data class TextureRingTarget(val slots: List<MapRenderTarget>) : MapRenderTarget {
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

  override val backend: MapRenderBackend?
    get() = slots.first().backend

  override val extent: MapExtent
    get() = slots.first().extent

  override val generation: Long
    get() = slots.first().generation
}

/** The target that describes each texture of this one: a ring's first slot, or this target. */
internal val MapRenderTarget.firstSlot: MapRenderTarget
  get() = (this as? TextureRingTarget)?.slots?.first() ?: this
