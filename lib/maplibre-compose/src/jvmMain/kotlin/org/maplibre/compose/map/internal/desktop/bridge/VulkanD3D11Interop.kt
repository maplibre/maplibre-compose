package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.vulkan.KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME
import org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM
import org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL
import org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT
import org.maplibre.compose.map.internal.MapExtent

/** A Vulkan device on the DXGI adapter [adapterLuid] names, able to import Win32 handles. */
internal fun VulkanDevice.Companion.forAdapter(adapterLuid: Long): VulkanDevice {
  require(adapterLuid != 0L) { "Direct3D adapter LUID is required" }
  return create(setOf(VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME)) { physical, _ ->
    vulkanDeviceLuid(physical) == adapterLuid
  }
}

/** A `VkImage` bound to the D3D11 texture [sharedHandle] names, allocated at [extent]. */
internal fun VulkanDevice.importD3D11Texture(sharedHandle: Long, extent: MapExtent) =
  VulkanImage.create(
    this,
    extent,
    VK_FORMAT_R8G8B8A8_UNORM,
    VK_IMAGE_LAYOUT_GENERAL,
    VulkanImageMemory.ImportedWin32(
      VK_EXTERNAL_MEMORY_HANDLE_TYPE_D3D11_TEXTURE_BIT,
      sharedHandle,
      "D3D11 texture",
    ),
  )
