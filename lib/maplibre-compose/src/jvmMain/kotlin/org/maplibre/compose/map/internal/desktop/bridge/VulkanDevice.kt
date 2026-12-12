package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.system.MemoryStack
import org.lwjgl.vulkan.VK
import org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO
import org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO
import org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO
import org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO
import org.lwjgl.vulkan.VK10.VK_SUCCESS
import org.lwjgl.vulkan.VK10.VK_UUID_SIZE
import org.lwjgl.vulkan.VK10.vkCreateDevice
import org.lwjgl.vulkan.VK10.vkCreateInstance
import org.lwjgl.vulkan.VK10.vkDestroyDevice
import org.lwjgl.vulkan.VK10.vkDestroyInstance
import org.lwjgl.vulkan.VK10.vkDeviceWaitIdle
import org.lwjgl.vulkan.VK10.vkEnumeratePhysicalDevices
import org.lwjgl.vulkan.VK10.vkGetDeviceQueue
import org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties
import org.lwjgl.vulkan.VK11.VK_API_VERSION_1_1
import org.lwjgl.vulkan.VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2
import org.lwjgl.vulkan.VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES
import org.lwjgl.vulkan.VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2
import org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2
import org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2
import org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2
import org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES
import org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_SEMAPHORE_WAIT_INFO
import org.lwjgl.vulkan.VK12.vkWaitSemaphores
import org.lwjgl.vulkan.VkApplicationInfo
import org.lwjgl.vulkan.VkDevice
import org.lwjgl.vulkan.VkDeviceCreateInfo
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo
import org.lwjgl.vulkan.VkInstance
import org.lwjgl.vulkan.VkInstanceCreateInfo
import org.lwjgl.vulkan.VkPhysicalDevice
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties
import org.lwjgl.vulkan.VkPhysicalDeviceProperties
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features
import org.lwjgl.vulkan.VkQueue
import org.lwjgl.vulkan.VkSemaphoreWaitInfo
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.VulkanContextDescriptor

/**
 * Owns the Vulkan instance, device, and graphics queue shared by desktop bridge implementations.
 */
internal class VulkanDevice private constructor() : AutoCloseable {
  private var instance: VkInstance? = null
  private var selected: VkDevice? = null
  private var queue: VkQueue? = null
  private var queueFamily = 0
  private var timelineSemaphoresEnabled = false
  val device: VkDevice
    get() = checkNotNull(selected)

  val physicalDevice: VkPhysicalDevice
    get() = device.physicalDevice

  val timelineSemaphores: Boolean
    get() = timelineSemaphoresEnabled

  val descriptor: VulkanContextDescriptor
    get() =
      VulkanContextDescriptor(
        instance = NativePointer.ofAddress(checkNotNull(instance).address()),
        physicalDevice = NativePointer.ofAddress(physicalDevice.address()),
        device = NativePointer.ofAddress(device.address()),
        graphicsQueue = NativePointer.ofAddress(checkNotNull(queue).address()),
        graphicsQueueFamilyIndex = queueFamily.toUInt(),
        getInstanceProcAddr =
          NativePointer.ofAddress(vulkanFunctionAddress("vkGetInstanceProcAddr")),
        getDeviceProcAddr = NativePointer.ofAddress(vulkanFunctionAddress("vkGetDeviceProcAddr")),
      )

  fun waitIdle() {
    selected?.let { checkVulkan(vkDeviceWaitIdle(it), "vkDeviceWaitIdle") }
  }

  fun waitTimelineSemaphore(semaphore: Long, value: Long) {
    require(semaphore != 0L) { "Timeline semaphore handle must not be null" }
    MemoryStack.stackPush().use { stack ->
      val waitInfo =
        VkSemaphoreWaitInfo.calloc(stack)
          .sType(VK_STRUCTURE_TYPE_SEMAPHORE_WAIT_INFO)
          .semaphoreCount(1)
          .pSemaphores(stack.longs(semaphore))
          .pValues(stack.longs(value))
      checkVulkan(vkWaitSemaphores(device, waitInfo, -1L), "vkWaitSemaphores")
    }
  }

  private fun initialize(
    extensions: Set<String>,
    accepts: (VkPhysicalDevice, VkDevice) -> Boolean,
  ) {
    ensureVulkanFunctionProvider()
    val instanceVersion =
      if (VK.getInstanceVersionSupported() >= VK_API_VERSION_1_2) VK_API_VERSION_1_2
      else VK_API_VERSION_1_1
    MemoryStack.stackPush().use { stack ->
      val app =
        VkApplicationInfo.calloc(stack)
          .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
          .pApplicationName(stack.UTF8("maplibre-compose"))
          .apiVersion(instanceVersion)
      val info =
        VkInstanceCreateInfo.calloc(stack)
          .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
          .pApplicationInfo(app)
      val out = stack.mallocPointer(1)
      checkVulkan(vkCreateInstance(info, null, out), "vkCreateInstance")
      val instance = VkInstance(out[0], info).also { this.instance = it }
      val count = stack.mallocInt(1)
      checkVulkan(vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices")
      val candidates = stack.mallocPointer(count[0])
      checkVulkan(
        vkEnumeratePhysicalDevices(instance, count, candidates),
        "vkEnumeratePhysicalDevices",
      )
      for (index in 0 until count[0]) {
        val physical = VkPhysicalDevice(candidates[index], instance)
        val supported = stack.vulkanDeviceExtensions(physical)
        if (!supported.containsAll(extensions)) continue
        val family = stack.findVulkanGraphicsQueueFamily(physical)
        if (family < 0) continue
        val supportsTimeline =
          instanceVersion >= VK_API_VERSION_1_2 && supportsTimelineSemaphore(stack, physical)
        val queues =
          VkDeviceQueueCreateInfo.calloc(1, stack)
            .sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
            .queueFamilyIndex(family)
            .pQueuePriorities(stack.floats(1f))
        val deviceInfo =
          VkDeviceCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
            .pQueueCreateInfos(queues)
            .ppEnabledExtensionNames(stack.vulkanStringBuffer(extensions))
        if (supportsTimeline) {
          val vulkan12 =
            VkPhysicalDeviceVulkan12Features.calloc(stack)
              .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
              .timelineSemaphore(true)
          deviceInfo.pNext(vulkan12.address())
        }
        if (vkCreateDevice(physical, deviceInfo, null, out) != VK_SUCCESS) continue
        val candidate = VkDevice(out[0], physical, deviceInfo)
        var accepted = false
        try {
          accepted = accepts(physical, candidate)
          if (accepted) {
            selected = candidate
            queueFamily = family
            timelineSemaphoresEnabled = supportsTimeline
            vkGetDeviceQueue(candidate, family, 0, out)
            queue = VkQueue(out[0], candidate)
            return
          }
        } finally {
          if (!accepted) vkDestroyDevice(candidate, null)
        }
      }
      throw BridgeUnavailableException(
        "No Vulkan device supports $extensions and matches the Compose graphics device",
      )
    }
  }

  private fun supportsTimelineSemaphore(stack: MemoryStack, physical: VkPhysicalDevice): Boolean {
    val properties = VkPhysicalDeviceProperties.calloc(stack)
    vkGetPhysicalDeviceProperties(physical, properties)
    if (properties.apiVersion() < VK_API_VERSION_1_2) return false
    val vulkan12 =
      VkPhysicalDeviceVulkan12Features.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
    val features =
      VkPhysicalDeviceFeatures2.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
        .pNext(vulkan12.address())
    vkGetPhysicalDeviceFeatures2(physical, features)
    return vulkan12.timelineSemaphore()
  }

  override fun close() {
    selected?.let {
      vkDeviceWaitIdle(it)
      vkDestroyDevice(it, null)
    }
    selected = null
    queue = null
    timelineSemaphoresEnabled = false
    instance?.let { vkDestroyInstance(it, null) }
    instance = null
  }

  companion object {
    fun create(
      extensions: Set<String> = emptySet(),
      accepts: (VkPhysicalDevice, VkDevice) -> Boolean = { _, _ -> true },
    ): VulkanDevice {
      val context = VulkanDevice()
      try {
        context.initialize(extensions, accepts)
        return context
      } catch (error: Throwable) {
        context.close()
        throw error
      }
    }
  }
}

internal fun vulkanDeviceUuid(candidate: VkPhysicalDevice): String =
  MemoryStack.stackPush().use { stack ->
    val id =
      VkPhysicalDeviceIDProperties.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES)
    val properties =
      VkPhysicalDeviceProperties2.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2)
        .pNext(id.address())
    vkGetPhysicalDeviceProperties2(candidate, properties)
    id.deviceUUID().toUuidHex(VK_UUID_SIZE)
  }

internal fun vulkanDeviceLuid(candidate: VkPhysicalDevice): Long =
  MemoryStack.stackPush().use { stack ->
    val id =
      VkPhysicalDeviceIDProperties.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES)
    val properties =
      VkPhysicalDeviceProperties2.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2)
        .pNext(id.address())
    vkGetPhysicalDeviceProperties2(candidate, properties)
    if (id.deviceLUIDValid()) id.deviceLUID().getLong(0) else 0L
  }
