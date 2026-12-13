package org.maplibre.compose.map.internal.desktop.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.map.AngleD3D11PresentationHost
import org.maplibre.compose.map.DesktopDirect3d12GpuContext
import org.maplibre.compose.map.DesktopGpuContext
import org.maplibre.compose.map.DesktopMapPresentationHost
import org.maplibre.compose.map.DesktopMapPresentationHostImpl
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.Direct3D12PresentationHost
import org.maplibre.compose.map.MetalPresentationHost
import org.maplibre.compose.map.OpenGlPresentationHost
import org.maplibre.compose.map.XdgPortalWindow
import org.maplibre.compose.map.checkOperatingSystem
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHostException
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MetalTextureTarget
import org.maplibre.compose.map.internal.ProductionBridgeTestRenderDriver
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem
import org.maplibre.nativeffi.NativePointer

class DesktopMapPresentationHostBridgeLifecycleTest {
  @Test
  fun capabilities_are_available_before_gpu_initialization_and_keep_producer_preference() {
    val access = GpuAccess()
    for (host in contextlessHosts(access)) {
      val producers =
        if (host is MetalPresentationHost) {
          listOf(MapRenderBackend.Metal)
        } else {
          listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl)
        }
      assertEquals(producers, host.bridges.map { it.producer })
    }
    assertEquals(0, access.contextReads)
    assertEquals(0, access.actions)
  }

  @Test
  fun factory_does_not_create_a_bridge_to_a_different_consumer() {
    assertIs<MapHostResult.Failed>(
      MetalPresentationHost("test", { null }, { it.run() })
        .create(RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.Direct3D12)),
    )
    assertIs<MapHostResult.Failed>(
      Direct3D12PresentationHost("test", { null }, { it.run() })
        .create(RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Direct3D12)),
    )
  }

  @Test
  fun context_is_read_again_under_gpu_access_after_initialization_and_replacement() {
    ProductionBridgeTestRenderDriver.create().use { driver ->
      driver.withComposeContext { borrowed ->
        when (borrowed) {
          is DesktopMetalGpuContext ->
            assertContextReplacement(
              borrowed,
              DesktopMetalGpuContext(borrowed.skiaContext, borrowed.device),
            ) { getter, access ->
              MetalPresentationHost("test", getter, access)
            }
          is DesktopDirect3d12GpuContext ->
            assertContextReplacement(
              borrowed,
              DesktopDirect3d12GpuContext(borrowed.skiaContext, borrowed.device),
            ) { getter, access ->
              Direct3D12PresentationHost("test", getter, access)
            }
          is DesktopOpenGlGpuContext ->
            assertContextReplacement(
              borrowed,
              DesktopOpenGlGpuContext(borrowed.skiaContext, borrowed.withContextCurrent),
            ) { getter, access ->
              OpenGlPresentationHost("test", getter, access)
            }
        }
      }
    }
  }

  private fun <C : DesktopGpuContext> assertContextReplacement(
    first: C,
    next: C,
    factory: (() -> C?, (Runnable) -> Unit) -> DesktopMapPresentationHostImpl<C>,
  ) {
    val access = GpuAccess()
    var context: C? = null
    val host = factory({ access.read(context) }, access::run)
    assertEquals(null, host.withContext { error("No context yet") })
    context = first
    assertSame(first, host.withContext { it })
    context = next
    assertSame(next, host.withContext { it })
    context = null
    assertEquals(null, host.withContext { error("Context was removed") })
    assertEquals(4, access.contextReads)
  }

  @Test
  fun nested_gpu_access_is_synchronous_and_propagates_action_failures() {
    val access = GpuAccess()
    val host =
      MetalPresentationHost("test", { access.read<DesktopMetalGpuContext>(null) }, access::run)
    val failure = IllegalStateException("test failure")
    assertSame(
      failure,
      assertFailsWith<IllegalStateException> {
        host.onGpuThread { host.onGpuThread { throw failure } }
      },
    )
    assertEquals(2, access.actions)
    assertTrue(!access.hasGpuAccess)
    assertEquals(null, host.currentContext())
  }

  @Test
  fun missing_synchronous_gpu_action_is_reported() {
    val host = MetalPresentationHost("test", { null }, {})
    assertFailsWith<IllegalStateException> { host.currentContext() }
  }

  @Test
  fun portal_window_is_read_lazily_and_can_become_available() {
    var reads = 0
    var window: XdgPortalWindow? = null
    val host =
      OpenGlPresentationHost(
        "test",
        { null },
        { it.run() },
        {
          reads++
          window
        },
      )
    assertEquals(0, reads)
    assertEquals(null, host.xdgPortalWindow)
    window = XdgPortalWindow.X11(123)
    assertSame(window, host.xdgPortalWindow)
    assertEquals(2, reads)
  }

  @Test
  fun factories_reject_other_operating_systems() {
    checkOperatingSystem("linuxOpenGl", HostOperatingSystem.Linux, osName = "Linux")
    val failure =
      assertFailsWith<IllegalStateException> {
        checkOperatingSystem("windowsAngle", HostOperatingSystem.Windows, osName = "Mac OS X")
      }
    assertEquals(
      "DesktopMapPresentationHost.windowsAngle requires Windows, but this is 'Mac OS X'",
      failure.message,
    )

    val factories =
      listOf(
        HostOperatingSystem.Macos to
          {
            DesktopMapPresentationHost.macosMetal("test", { null }, { it.run() })
          },
        HostOperatingSystem.Windows to
          {
            DesktopMapPresentationHost.windowsDirect3d12("test", { null }, { it.run() })
          },
        HostOperatingSystem.Linux to
          {
            DesktopMapPresentationHost.linuxOpenGl("test", { null }, { it.run() })
          },
        HostOperatingSystem.Windows to
          {
            DesktopMapPresentationHost.windowsAngle("test", { null }, { it.run() })
          },
      )
    for ((required, create) in factories) {
      if (required == HostOperatingSystem.current()) {
        val _ = create()
      } else {
        assertFailsWith<IllegalStateException> { create() }
      }
    }
  }

  @Test
  fun maps_get_separate_bridges_and_wait_for_a_context() {
    val access = GpuAccess()
    for (windowHost in contextlessHosts(access)) {
      for (backends in windowHost.bridges) {
        val first = assertIs<MapHostResult.Created>(windowHost.create(backends)).host
        first.use {
          val second = assertIs<MapHostResult.Created>(windowHost.create(backends)).host
          second.use {
            assertNotSame(first, second)

            assertEquals(MapFrameAcquisition.NotReady, first.acquireFrame(Extent))
            assertEquals(MapFrameAcquisition.NotReady, second.acquireFrame(Extent))
          }
        }
      }
    }
    assertTrue(access.contextReads > 0)
    assertTrue(access.actions > 0)
    assertTrue(!access.hasGpuAccess)
  }

  @Test
  fun complete_consumer_access_abandons_held_frames_when_context_lookup_throws() {
    val access = GpuAccess()
    val throwingHosts =
      listOf(
        MetalPresentationHost("metal", { throw MapHostException("wrong renderer") }, access::run),
        Direct3D12PresentationHost(
          "d3d12",
          { throw MapHostException("wrong renderer") },
          access::run,
        ),
        OpenGlPresentationHost(
          "opengl",
          { throw MapHostException("wrong renderer") },
          access::run,
        ),
      )
    for (windowHost in throwingHosts) {
      for (backends in windowHost.bridges) {
        val host = assertIs<MapHostResult.Created>(windowHost.create(backends)).host
        val releaseResults = mutableListOf<Boolean>()
        try {
          val frame =
            MapFrame(
              MetalTextureTarget(
                device = NativePointer.NULL_POINTER,
                texture = NativePointer.NULL_POINTER,
                extent = Extent,
                generation = 1L,
              ),
            )
          frame.releaseAfterReads = { completed -> releaseResults += completed }
          host.completeProducerAccess(frame)
          host.completeConsumerAccess()
          assertEquals(listOf(false), releaseResults)
        } finally {
          host.close()
        }
        assertEquals(listOf(false), releaseResults)
      }
    }
    assertFalse(access.hasGpuAccess)
  }

  @Test
  fun linux_and_windows_presentation_hosts_supply_a_readback_fallback_and_metal_does_not() {
    val access = GpuAccess()
    val metal = MetalPresentationHost("metal", { null }, access::run)
    for (backends in metal.bridges) {
      val created = assertIs<MapHostResult.Created>(metal.create(backends))
      created.host.use { assertEquals(null, created.createFallback) }
    }

    val fallbackHosts =
      listOf(
        Direct3D12PresentationHost("d3d12", { null }, access::run),
        OpenGlPresentationHost("opengl", { null }, access::run),
        AngleD3D11PresentationHost("angle", { null }, access::run),
      )
    for (windowHost in fallbackHosts) {
      for (backends in windowHost.bridges) {
        val created = assertIs<MapHostResult.Created>(windowHost.create(backends))
        created.host.use {
          val fallbackFactory = checkNotNull(created.createFallback) { "${windowHost.description}" }
          fallbackFactory(IllegalStateException("deliberate")).use { fallback ->
            assertIs<ReadbackMapHost>(fallback)
            assertEquals(backends, fallback.backends)
          }
        }
      }
    }
  }

  private fun contextlessHosts(access: GpuAccess): List<DesktopMapPresentationHostImpl<*>> =
    listOf(
      MetalPresentationHost("test", { access.read(null) }, access::run),
      Direct3D12PresentationHost("test", { access.read(null) }, access::run),
      OpenGlPresentationHost("test", { access.read(null) }, access::run),
      AngleD3D11PresentationHost("test", { access.read(null) }, access::run),
    )

  private class GpuAccess {
    var contextReads = 0
      private set

    var actions = 0
      private set

    var hasGpuAccess = false
      private set

    fun <C> read(context: C?): C? {
      check(hasGpuAccess) { "Context must be read under GPU access" }
      contextReads++
      return context
    }

    fun run(action: Runnable) {
      actions++
      val previous = hasGpuAccess
      hasGpuAccess = true
      try {
        action.run()
      } finally {
        hasGpuAccess = previous
      }
    }
  }

  private companion object {
    val Extent = MapExtent.fromPhysical(physicalWidth = 64, physicalHeight = 64, scaleFactor = 1.0)
  }
}
