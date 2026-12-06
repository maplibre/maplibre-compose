package org.maplibre.compose.map.internal.desktop.bridge

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import org.lwjgl.system.MemoryUtil.NULL
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.GENERIC_ALL
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.IUnknownQueryInterfaceIndex
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.address
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.comMethod
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.iid
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.invokeHResult
import org.maplibre.compose.map.internal.desktop.bridge.WindowsComInterop.releaseCom

/** A D3D11 texture on ANGLE's device, exported as an NT handle for Vulkan. */
internal class WindowsD3D11SharedTexture(
  val sharedHandle: Long,
  val texture: Long,
) : AutoCloseable {
  override fun close() {
    releaseCom(texture)
    WindowsComInterop.closeWin32Handle(sharedHandle)
  }
}

/** The D3D11/DXGI calls this host needs, via the JDK foreign-function API. */
internal object WindowsD3D11Interop {
  private const val DXGI_FORMAT_R8G8B8A8_UNORM = 28
  private const val D3D11_BIND_SHADER_RESOURCE = 0x8
  private const val D3D11_BIND_RENDER_TARGET = 0x20
  private const val D3D11_RESOURCE_MISC_SHARED = 0x2
  private const val D3D11_RESOURCE_MISC_SHARED_NTHANDLE = 0x800
  private const val ID3d11DeviceCreateTexture2dIndex = 5
  private const val IDxgiDeviceGetAdapterIndex = 7
  private const val IDxgiAdapterGetDescIndex = 8
  private const val IDxgiResource1CreateSharedHandleIndex = 13
  private const val DxgiAdapterDescLuidOffset = 296L
  private const val DxgiAdapterDescSize = 304L

  /**
   * Allocates on [device] so ANGLE can wrap the same `ID3D11Texture2D`. Does not take ownership of
   * [device].
   */
  fun createSharedTextureOnDevice(device: Long, extent: MapExtent): WindowsD3D11SharedTexture {
    check(!extent.isEmpty) { "Cannot create a D3D11 texture for an empty extent" }
    Arena.ofConfined().use { arena ->
      val texture = createTexture(arena, device, extent)
      try {
        return WindowsD3D11SharedTexture(createSharedHandle(arena, texture), texture)
      } catch (error: RuntimeException) {
        releaseCom(texture)
        throw error
      }
    }
  }

  fun adapterLuidOf(device: Long): Long {
    Arena.ofConfined().use { arena ->
      val dxgiOut = arena.allocate(ValueLayout.ADDRESS)
      invokeHResult(
        "ID3D11Device::QueryInterface(IDXGIDevice)",
        comMethod(device, IUnknownQueryInterfaceIndex),
        address(device),
        iid(arena, 0x54ec77fa, 0x1377, 0x44e6, 0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c),
        dxgiOut,
      )
      val dxgi = dxgiOut.get(ValueLayout.ADDRESS, 0).address()
      try {
        val adapterOut = arena.allocate(ValueLayout.ADDRESS)
        invokeHResult(
          "IDXGIDevice::GetAdapter",
          comMethod(dxgi, IDxgiDeviceGetAdapterIndex),
          address(dxgi),
          adapterOut,
        )
        val adapter = adapterOut.get(ValueLayout.ADDRESS, 0).address()
        try {
          val desc = arena.allocate(DxgiAdapterDescSize)
          invokeHResult(
            "IDXGIAdapter::GetDesc",
            comMethod(adapter, IDxgiAdapterGetDescIndex),
            address(adapter),
            desc,
          )
          val luid = desc.get(ValueLayout.JAVA_LONG, DxgiAdapterDescLuidOffset)
          check(luid != 0L) { "IDXGIAdapter::GetDesc returned a zero LUID" }
          return luid
        } finally {
          releaseCom(adapter)
        }
      } finally {
        releaseCom(dxgi)
      }
    }
  }

  private fun createTexture(arena: Arena, device: Long, extent: MapExtent): Long {
    val desc = arena.allocate(44)
    desc.set(ValueLayout.JAVA_INT, 0, extent.physicalWidth)
    desc.set(ValueLayout.JAVA_INT, 4, extent.physicalHeight)
    desc.set(ValueLayout.JAVA_INT, 8, 1)
    desc.set(ValueLayout.JAVA_INT, 12, 1)
    desc.set(ValueLayout.JAVA_INT, 16, DXGI_FORMAT_R8G8B8A8_UNORM)
    desc.set(ValueLayout.JAVA_INT, 20, 1)
    desc.set(ValueLayout.JAVA_INT, 24, 0)
    desc.set(ValueLayout.JAVA_INT, 28, 0)
    desc.set(ValueLayout.JAVA_INT, 32, D3D11_BIND_RENDER_TARGET or D3D11_BIND_SHADER_RESOURCE)
    desc.set(ValueLayout.JAVA_INT, 36, 0)
    desc.set(
      ValueLayout.JAVA_INT,
      40,
      D3D11_RESOURCE_MISC_SHARED or D3D11_RESOURCE_MISC_SHARED_NTHANDLE,
    )
    val textureOut = arena.allocate(ValueLayout.ADDRESS)
    invokeHResult(
      "ID3D11Device::CreateTexture2D",
      comMethod(device, ID3d11DeviceCreateTexture2dIndex),
      address(device),
      desc,
      MemorySegment.NULL,
      textureOut,
    )
    val texture = textureOut.get(ValueLayout.ADDRESS, 0).address()
    check(texture != NULL) { "ID3D11Device::CreateTexture2D returned null" }
    return texture
  }

  private fun createSharedHandle(arena: Arena, texture: Long): Long {
    val resourceOut = arena.allocate(ValueLayout.ADDRESS)
    invokeHResult(
      "ID3D11Texture2D::QueryInterface(IDXGIResource1)",
      comMethod(texture, IUnknownQueryInterfaceIndex),
      address(texture),
      iid(arena, 0x30961379, 0x4609, 0x4a41, 0x99, 0x8e, 0x54, 0xfe, 0x56, 0x7e, 0xe0, 0xc1),
      resourceOut,
    )
    val resource = resourceOut.get(ValueLayout.ADDRESS, 0).address()
    try {
      val handleOut = arena.allocate(ValueLayout.ADDRESS)
      invokeHResult(
        "IDXGIResource1::CreateSharedHandle",
        comMethod(resource, IDxgiResource1CreateSharedHandleIndex),
        address(resource),
        MemorySegment.NULL,
        GENERIC_ALL,
        MemorySegment.NULL,
        handleOut,
      )
      val handle = handleOut.get(ValueLayout.ADDRESS, 0).address()
      check(handle != NULL) { "IDXGIResource1::CreateSharedHandle returned a null handle" }
      return handle
    } finally {
      releaseCom(resource)
    }
  }
}
