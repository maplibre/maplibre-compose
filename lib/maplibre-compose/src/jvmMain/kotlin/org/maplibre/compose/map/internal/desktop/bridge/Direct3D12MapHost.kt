@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import org.jetbrains.skia.SurfaceColorFormat
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.NULL
import org.lwjgl.vulkan.KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME
import org.lwjgl.vulkan.KHRExternalMemoryWin32.VK_STRUCTURE_TYPE_MEMORY_WIN32_HANDLE_PROPERTIES_KHR
import org.lwjgl.vulkan.KHRExternalMemoryWin32.vkGetMemoryWin32HandlePropertiesKHR
import org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM
import org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL
import org.lwjgl.vulkan.VK10.VK_SUCCESS
import org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties
import org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D12_RESOURCE_BIT
import org.lwjgl.vulkan.VkMemoryWin32HandlePropertiesKHR
import org.lwjgl.vulkan.VkPhysicalDeviceProperties
import org.maplibre.compose.map.DesktopDirect3d12GpuContext
import org.maplibre.compose.map.Direct3D12PresentationHost
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.TextureRingTarget
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.GENERIC_ALL
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.address
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.comMethod
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.iid
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.invokeHResult
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.releaseCom
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.VulkanImageOwner

internal const val DXGI_FORMAT_B8G8R8A8_UNORM: Int = 87
private const val DXGI_FORMAT_R8G8B8A8_UNORM: Int = 28
private const val IntelVendorId = 0x8086

/**
 * On Intel, Vulkan and Direct3D can disagree on the tiling of a shared BGRA image when rounding its
 * width up to 32 and 128 pixels gives different results. Keep the requested width when both already
 * agree. Skia draws the full image into the original map bounds.
 */
internal fun direct3D12ImageWidth(width: Int, vendorId: Int): Int {
  val aligned = (width + 127) / 128 * 128
  return if (vendorId == IntelVendorId && aligned - width >= 32) aligned else width
}

/** An `ID3D12Resource` texture to composite into Compose's scene. */
internal data class Direct3DTextureTarget(
  /** `ID3D12Resource`. */
  val texture: NativePointer,
  /** `DXGI_FORMAT` of [texture]. */
  val format: Int = DXGI_FORMAT_B8G8R8A8_UNORM,
  /** How Skia should interpret [format]. */
  val colorFormat: SurfaceColorFormat = SurfaceColorFormat.BGRA_8888,
  /** The size [texture] was allocated at. */
  val extent: MapExtent,
  /**
   * The [org.maplibre.compose.map.internal.MapRenderTarget.generation] this texture corresponds to.
   */
  val generation: Long,
)

/**
 * Bridges MapLibre's Vulkan or OpenGL rendering into Compose's Direct3D 12 context on Windows.
 *
 * Vulkan uses BGRA textures; OpenGL uses RGBA textures. The presenter uses the matching format and
 * texture origin.
 */
internal class Direct3D12MapHost(
  presentationHost: Direct3D12PresentationHost,
  producer: MapRenderBackend = MapRenderBackend.Vulkan,
) :
  SharedTextureMapHost<DesktopDirect3d12GpuContext, Direct3D12MapHost.SharedRing>(
    presentationHost,
    RenderBackendPair(producer, ComposeRenderBackend.Direct3D12),
    "maplibre-windows-map-renderer",
  ) {
  private val presenter = SkiaTexturePresenter(Direct3DTextureWrapper, producer.surfaceOrigin)
  private val deviceChange =
    DeviceChangeRecovery<NativePointer>(
      "Compose changed Direct3D devices; recreating the map renderer",
    )
  private var vulkan: VulkanDevice? = null
  private var wgl: WindowsWglContext? = null

  private val dxgiFormat =
    if (producer == MapRenderBackend.OpenGl) DXGI_FORMAT_R8G8B8A8_UNORM
    else DXGI_FORMAT_B8G8R8A8_UNORM

  override val producerSyncKinds: GpuSyncKindFlag
    get() =
      if (producer == MapRenderBackend.Vulkan && vulkan?.timelineSemaphores == true) {
        GpuSyncKindFlag.VULKAN_TIMELINE_SEMAPHORE or GpuSyncKindFlag.CPU_COMPLETE
      } else {
        GpuSyncKindFlag.NONE
      }

  override fun awaitProducerSync(sync: GpuSync) {
    when (sync.kind) {
      GpuSyncKind.CPU_COMPLETE -> Unit
      GpuSyncKind.VULKAN_TIMELINE_SEMAPHORE -> {
        val device =
          checkNotNull(vulkan) { "Vulkan device is not available to wait on a timeline semaphore" }
        device.waitTimelineSemaphore(sync.handle.toLong(), sync.value.toLong())
      }
      else -> super.awaitProducerSync(sync)
    }
  }

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
    val device = withPreparedContext { it.device } ?: return MapFrameAcquisition.NotReady
    val current = textures.current
    val deviceChanged = deviceChange.changed(current?.device, device)
    if (current == null || current.extent != extent || deviceChanged) {
      reallocate(extent, device, deviceChanged)
    }
    val texture = checkNotNull(textures.current) { "Windows map texture is not initialized" }
    return MapFrameAcquisition.Acquired(
      MapFrame(target = texture.target(textures.generation)),
    )
  }

  /**
   * Replaces the current ring. The producer's view of it is closed on the renderer thread. After a
   * failure the previous ring has no producer view, so it is released on this thread; see
   * [release].
   */
  private fun reallocate(extent: MapExtent, device: NativePointer, deviceChanged: Boolean) {
    val previous = textures.current
    val generation = textures.generation + 1
    val created = rendererThread.run {
      previous?.closeImported()
      if (deviceChanged) closeProducers()
      runCatching { if (extent.isEmpty) null else createRing(extent, device, generation) }
    }
    created.onFailure { textures.takeCurrent()?.let(::release) }
    // The previous texture stays presentable until Compose has drawn a newer generation.
    textures.replaceCurrent(created.getOrThrow())
  }

  private fun imageExtent(device: NativePointer, extent: MapExtent): MapExtent {
    if (producer != MapRenderBackend.Vulkan) return extent
    val context = vulkan ?: VulkanDevice.forDirect3D12Device(device).also { vulkan = it }
    val width = direct3D12ImageWidth(extent.physicalWidth, context.vendorId())
    return if (width == extent.physicalWidth) extent
    else MapExtent.fromPhysical(width, extent.physicalHeight, extent.scaleFactor)
  }

  /** Allocates a ring on [device] and opens it for the producer. Runs on the renderer thread. */
  private fun createRing(extent: MapExtent, device: NativePointer, generation: Long): SharedRing {
    val imageExtent = imageExtent(device, extent)
    val slots = ArrayList<SharedTexture>(SharedTextureRingSize)
    try {
      repeat(SharedTextureRingSize) {
        slots += createTexture(extent, imageExtent, device, generation)
      }
    } catch (error: Throwable) {
      // Compose never drew these textures, so Skia holds no wrapper to drop on the GPU thread
      // first.
      runCatching {
          slots.closeEach {
            try {
              it.closeImported()
            } finally {
              WindowsDirect3DInterop.release(it.presentation.texture)
            }
          }
        }
        .exceptionOrNull()
        ?.let(error::addSuppressed)
      throw error
    }
    return SharedRing(slots, extent)
  }

  /** Allocates a texture on [device] and opens it for the producer. Runs on the renderer thread. */
  private fun createTexture(
    extent: MapExtent,
    imageExtent: MapExtent,
    device: NativePointer,
    generation: Long,
  ): SharedTexture {
    val texture = WindowsDirect3DInterop.createSharedTexture(device, imageExtent, dxgiFormat)
    try {
      val imported = importTexture(texture, device, extent, imageExtent.physicalWidth)
      return SharedTexture(presentationTarget(texture, imageExtent, generation), device, imported)
    } catch (error: Throwable) {
      // Compose never drew this texture, so Skia holds no wrapper to drop on the GPU thread first.
      WindowsDirect3DInterop.release(texture)
      throw error
    }
  }

  /** Opens [texture] for the producer. Runs on the renderer thread. */
  private fun importTexture(
    texture: NativePointer,
    device: NativePointer,
    extent: MapExtent,
    imageWidth: Int,
  ): ImportedMapTexture =
    WindowsDirect3DInterop.withSharedHandle(texture) { sharedHandle ->
      if (producer == MapRenderBackend.OpenGl) {
        val context = wgl ?: WindowsWglContext.create().also { wgl = it }
        context.importTexture(
          sharedHandle,
          extent,
          "Direct3D 12",
          WindowsDirect3DInterop.adapterLuidOf(device),
          allocationSize = WindowsDirect3DInterop.allocationSizeOf(device, extent, dxgiFormat),
        )
      } else {
        checkNotNull(vulkan).importDirect3D12Resource(sharedHandle, extent, imageWidth)
      }
    }

  private fun presentationTarget(texture: NativePointer, extent: MapExtent, generation: Long) =
    Direct3DTextureTarget(
      texture = texture,
      format = dxgiFormat,
      colorFormat =
        if (producer == MapRenderBackend.OpenGl) SurfaceColorFormat.RGBA_8888
        else SurfaceColorFormat.BGRA_8888,
      extent = extent,
      generation = generation,
    )

  override fun present(
    scope: DrawScope,
    context: DesktopDirect3d12GpuContext,
    texture: SharedRing,
    slot: Int,
    generation: Long,
    destination: MapDestination,
  ): Boolean =
    presenter.draw(
      scope,
      context.skiaContext,
      texture.slots[slot].presentation,
      destination,
      frameCompletion,
    )

  /**
   * Never call this from the renderer thread: dropping the Skia wrapper waits on the GPU thread,
   * which is usually the thread blocked on a renderer hop.
   */
  override fun release(texture: SharedRing) {
    val direct3DTextures = texture.slots.map { it.presentation.texture }
    // Skia holds a surface wrapping each texture; it must be dropped before the texture is.
    presentationHost.runOnGpuThread {
      direct3DTextures.forEach { presenter.forget(it.address) }
    }
    direct3DTextures.closeEach(WindowsDirect3DInterop::release)
  }

  override fun contextReplaced() {
    presenter.closeAll()
    textures.retireCurrent()
  }

  override fun closeTextures() {
    textures.current?.let { rendererThread.run(it::closeImported) }
    // Released on the closing thread, never the renderer thread; see release.
    textures.releaseAll()
    presentationHost.runOnGpuThread(presenter::closeAll)
  }

  override fun closeProducers() {
    val closing = vulkan
    vulkan = null
    closing?.close()
    wgl?.close()
    wgl = null
  }

  /** The textures of one ring, on one [device] and of one [extent]. */
  internal class SharedRing(val slots: List<SharedTexture>, val extent: MapExtent) {
    val device: NativePointer
      get() = slots.first().device

    fun target(generation: Long): MapRenderTarget =
      TextureRingTarget(slots.map { it.target(generation) })

    /** Runs on the renderer thread. */
    fun closeImported() = slots.closeEach(SharedTexture::closeImported)
  }

  /**
   * A Direct3D texture Compose draws, and the producer's view of it. Retiring a texture closes the
   * view at once; the Direct3D texture stays presentable until [release].
   */
  internal class SharedTexture(
    val presentation: Direct3DTextureTarget,
    val device: NativePointer,
    private val imported: ImportedMapTexture,
  ) {
    private var importedClosed = false

    fun target(generation: Long): MapRenderTarget {
      check(!importedClosed) { "Windows map texture is not initialized" }
      return imported.target(generation)
    }

    /** Runs on the renderer thread. */
    fun closeImported() {
      if (importedClosed) return
      imported.close()
      importedClosed = true
    }
  }
}

/**
 * Software adapters can report a different LUID per DXGI factory. Probe import support with a small
 * texture once per device so we know the vendor before sizing the map textures.
 */
private fun VulkanDevice.Companion.forDirect3D12Device(device: NativePointer): VulkanDevice {
  val probe = WindowsDirect3DInterop.createSharedTexture(device, MapExtent.fromPhysical(1, 1, 1.0))
  try {
    return WindowsDirect3DInterop.withSharedHandle(probe) { forDirect3D12Resource(it) }
  } finally {
    WindowsDirect3DInterop.release(probe)
  }
}

/** A Vulkan device that can import [sharedHandle], an NT handle to a Direct3D 12 resource. */
private fun VulkanDevice.Companion.forDirect3D12Resource(sharedHandle: Long): VulkanDevice =
  create(setOf(VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME)) { _, device ->
    MemoryStack.stackPush().use { stack ->
      val properties =
        VkMemoryWin32HandlePropertiesKHR.calloc(stack)
          .sType(VK_STRUCTURE_TYPE_MEMORY_WIN32_HANDLE_PROPERTIES_KHR)
      vkGetMemoryWin32HandlePropertiesKHR(
        device,
        VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D12_RESOURCE_BIT,
        sharedHandle,
        properties,
      ) == VK_SUCCESS && properties.memoryTypeBits() != 0
    }
  }

private fun VulkanDevice.vendorId(): Int =
  MemoryStack.stackPush().use { stack ->
    val properties = VkPhysicalDeviceProperties.malloc(stack)
    vkGetPhysicalDeviceProperties(physicalDevice, properties)
    properties.vendorID()
  }

/** A `VkImage` bound to the Direct3D 12 resource [sharedHandle] names. */
private fun VulkanDevice.importDirect3D12Resource(
  sharedHandle: Long,
  extent: MapExtent,
  imageWidth: Int,
) =
  VulkanImage.create(
    this,
    extent,
    VK_FORMAT_B8G8R8A8_UNORM,
    VK_IMAGE_LAYOUT_GENERAL,
    VulkanImageMemory.ImportedWin32(
      VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D12_RESOURCE_BIT,
      sharedHandle,
      "D3D12 resource",
    ),
    // Waiting for Vulkan to finish does not transfer ownership to Direct3D.
    owner = VulkanImageOwner.EXTERNAL,
    imageWidth = imageWidth,
  )

/**
 * The slice of Direct3D 12 this host needs, called through the JDK's foreign function API.
 *
 * The vtable indices below come from declaration order in `d3d12.h`; they are unchecked, and a
 * wrong index calls the wrong method rather than failing.
 */
private object WindowsDirect3DInterop {
  private const val ID3d12DeviceIidData1 = 0x189819F1
  private const val ID3d12DeviceIidData2 = 0x1DB6
  private const val ID3d12DeviceIidData3 = 0x4B57
  private const val ID3d12ResourceIidData1 = 0x696442BE
  private const val ID3d12ResourceIidData2 = 0xA72E
  private const val ID3d12ResourceIidData3 = 0x4059

  private const val D3D12_HEAP_TYPE_DEFAULT = 1
  private const val D3D12_HEAP_FLAG_SHARED = 0x1
  private const val D3D12_RESOURCE_DIMENSION_TEXTURE2D = 3
  private const val D3D12_RESOURCE_STATE_COMMON = 0
  private const val D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET = 0x1
  private const val D3D12_TEXTURE_LAYOUT_UNKNOWN = 0
  private const val ID3d12DeviceChildGetDeviceIndex = 7
  private const val ID3d12DeviceGetResourceAllocationInfoIndex = 25
  private const val ID3d12DeviceCreateCommittedResourceIndex = 27
  private const val ID3d12DeviceCreateSharedHandleIndex = 31
  private const val ID3d12DeviceGetAdapterLuidIndex = 43

  fun adapterLuidOf(device: NativePointer): Long =
    Arena.ofConfined().use { arena ->
      val luid = arena.allocate(ValueLayout.JAVA_LONG)
      // The Windows C ABI returns LUID through an explicit output pointer (d3d12.h).
      WindowsComInterop.linker
        .downcallHandle(
          comMethod(device.address, ID3d12DeviceGetAdapterLuidIndex),
          FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
        )
        .invokeWithArguments(address(device.address), luid)
      luid.get(ValueLayout.JAVA_LONG, 0)
    }

  /** The bytes [device] allocates for a texture from [createSharedTexture]. */
  fun allocationSizeOf(device: NativePointer, extent: MapExtent, dxgiFormat: Int): Long =
    Arena.ofConfined().use { arena ->
      // D3D12_RESOURCE_ALLOCATION_INFO: the size, then the alignment. Like LUID above, the struct
      // comes back through an output pointer.
      val info = arena.allocate(ValueLayout.JAVA_LONG, 2)
      WindowsComInterop.linker
        .downcallHandle(
          comMethod(device.address, ID3d12DeviceGetResourceAllocationInfoIndex),
          FunctionDescriptor.of(
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
          ),
        )
        .invokeWithArguments(
          address(device.address),
          info,
          0,
          1,
          textureDesc(arena, extent, dxgiFormat),
        )
      info.get(ValueLayout.JAVA_LONG, 0)
    }

  /**
   * Allocates an `ID3D12Resource` texture on Compose's device, shareable via [createSharedHandle].
   */
  fun createSharedTexture(
    device: NativePointer,
    extent: MapExtent,
    dxgiFormat: Int = DXGI_FORMAT_B8G8R8A8_UNORM,
  ): NativePointer {
    check(!extent.isEmpty) { "Cannot create a D3D12 texture for an empty extent" }
    Arena.ofConfined().use { arena ->
      val rawDevice = device.address
      val resourceOut = arena.allocate(ValueLayout.ADDRESS)
      invokeHResult(
        "ID3D12Device::CreateCommittedResource",
        comMethod(rawDevice, ID3d12DeviceCreateCommittedResourceIndex),
        address(rawDevice),
        heapProperties(arena),
        D3D12_HEAP_FLAG_SHARED,
        textureDesc(arena, extent, dxgiFormat),
        D3D12_RESOURCE_STATE_COMMON,
        MemorySegment.NULL,
        iidId3D12Resource(arena),
        resourceOut,
      )
      val resource = resourceOut.get(ValueLayout.ADDRESS, 0).address()
      check(resource != NULL) { "ID3D12Device::CreateCommittedResource returned null" }
      return NativePointer.ofAddress(resource)
    }
  }

  /** The import duplicates the NT handle, so we can close our copy when [block] returns. */
  inline fun <T> withSharedHandle(resource: NativePointer, block: (Long) -> T): T {
    val handle = createSharedHandle(resource)
    try {
      return block(handle)
    } finally {
      WindowsComInterop.closeWin32Handle(handle)
    }
  }

  private fun createSharedHandle(resource: NativePointer): Long {
    check(resource.address != 0L) { "Cannot share a null D3D12 resource" }
    Arena.ofConfined().use { arena ->
      val deviceOut = arena.allocate(ValueLayout.ADDRESS)
      invokeHResult(
        "ID3D12Resource::GetDevice",
        comMethod(resource.address, ID3d12DeviceChildGetDeviceIndex),
        address(resource.address),
        iidId3D12Device(arena),
        deviceOut,
      )
      val device = deviceOut.get(ValueLayout.ADDRESS, 0).address()
      try {
        val handleOut = arena.allocate(ValueLayout.ADDRESS)
        invokeHResult(
          "ID3D12Device::CreateSharedHandle",
          comMethod(device, ID3d12DeviceCreateSharedHandleIndex),
          address(device),
          address(resource.address),
          MemorySegment.NULL,
          GENERIC_ALL,
          MemorySegment.NULL,
          handleOut,
        )
        val handle = handleOut.get(ValueLayout.ADDRESS, 0).address()
        check(handle != NULL) { "ID3D12Device::CreateSharedHandle returned a null handle" }
        return handle
      } finally {
        // GetDevice addrefs its result, so this releases our reference, not Compose's device.
        releaseCom(device)
      }
    }
  }

  fun release(resource: NativePointer) {
    releaseCom(resource.address)
  }

  /** `D3D12_HEAP_PROPERTIES` for a default (device-local) heap on the single-adapter node. */
  private fun heapProperties(arena: Arena): MemorySegment {
    val props = arena.allocate(20)
    props.set(ValueLayout.JAVA_INT, 0, D3D12_HEAP_TYPE_DEFAULT)
    props.set(ValueLayout.JAVA_INT, 4, 0)
    props.set(ValueLayout.JAVA_INT, 8, 0)
    props.set(ValueLayout.JAVA_INT, 12, 1)
    props.set(ValueLayout.JAVA_INT, 16, 1)
    return props
  }

  /** `D3D12_RESOURCE_DESC` for a single-sampled, single-mip 2D texture. */
  private fun textureDesc(arena: Arena, extent: MapExtent, dxgiFormat: Int): MemorySegment {
    val desc = arena.allocate(56)
    desc.set(ValueLayout.JAVA_INT, 0, D3D12_RESOURCE_DIMENSION_TEXTURE2D)
    desc.set(ValueLayout.JAVA_LONG, 8, 0)
    desc.set(ValueLayout.JAVA_LONG, 16, extent.physicalWidth.toLong())
    desc.set(ValueLayout.JAVA_INT, 24, extent.physicalHeight)
    desc.set(ValueLayout.JAVA_SHORT, 28, 1.toShort())
    desc.set(ValueLayout.JAVA_SHORT, 30, 1.toShort())
    desc.set(ValueLayout.JAVA_INT, 32, dxgiFormat)
    desc.set(ValueLayout.JAVA_INT, 36, 1)
    desc.set(ValueLayout.JAVA_INT, 40, 0)
    desc.set(ValueLayout.JAVA_INT, 44, D3D12_TEXTURE_LAYOUT_UNKNOWN)
    desc.set(ValueLayout.JAVA_INT, 48, D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET)
    return desc
  }

  /** `IID_ID3D12Device`, `{189819F1-1DB6-4B57-BE54-1821339B85F7}`. */
  private fun iidId3D12Device(arena: Arena): MemorySegment =
    iid(
      arena,
      ID3d12DeviceIidData1,
      ID3d12DeviceIidData2,
      ID3d12DeviceIidData3,
      0xBE,
      0x54,
      0x18,
      0x21,
      0x33,
      0x9B,
      0x85,
      0xF7,
    )

  /** `IID_ID3D12Resource`, `{696442BE-A72E-4059-BC79-5B5C98040FAD}`. */
  private fun iidId3D12Resource(arena: Arena): MemorySegment =
    iid(
      arena,
      ID3d12ResourceIidData1,
      ID3d12ResourceIidData2,
      ID3d12ResourceIidData3,
      0xBC,
      0x79,
      0x5B,
      0x5C,
      0x98,
      0x04,
      0x0F,
      0xAD,
    )
}
