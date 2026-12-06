package org.maplibre.compose.map.internal

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RenderBackendNegotiationTest {
  private val openGlPresentationHostBridges =
    listOf(
      RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl),
      RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.OpenGl),
    )

  private fun selected(
    runtimeBackends: Set<MapRenderBackend>,
    requested: MapRenderBackend? = null,
  ): RenderBackendPair? = selectBridge(runtimeBackends, openGlPresentationHostBridges, requested)

  private fun diagnostic(
    runtimeBackends: Set<MapRenderBackend>,
    requested: MapRenderBackend? = null,
  ): String? =
    backendDiagnostic(
      runtimeBackends = runtimeBackends,
      hostBridges = openGlPresentationHostBridges,
      requested = requested,
      hostDescription = "fake presentation host",
      operatingSystem = "Linux",
      architecture = "amd64",
    )

  @Test
  fun selects_the_first_bridge_the_runtime_drives() {
    assertEquals(openGlPresentationHostBridges[0], selected(setOf(MapRenderBackend.OpenGl)))
  }

  @Test
  fun falls_back_to_a_later_bridge_when_the_runtime_does_not_drive_the_first() {
    assertEquals(openGlPresentationHostBridges[1], selected(setOf(MapRenderBackend.Vulkan)))
  }

  @Test
  fun selects_among_extra_backends_the_runtime_provides() {
    assertEquals(
      openGlPresentationHostBridges[1],
      selected(setOf(MapRenderBackend.Vulkan, MapRenderBackend.Metal)),
    )
  }

  @Test
  fun selects_nothing_when_the_runtime_drives_no_bridge() {
    assertNull(selected(setOf(MapRenderBackend.Metal)))
    assertNull(selected(emptySet()))
  }

  @Test
  fun selects_the_requested_backend_over_an_earlier_bridge() {
    assertEquals(
      openGlPresentationHostBridges[1],
      selected(setOf(MapRenderBackend.OpenGl, MapRenderBackend.Vulkan), MapRenderBackend.Vulkan),
    )
  }

  @Test
  fun does_not_fall_back_from_an_unusable_requested_backend() {
    assertNull(selected(setOf(MapRenderBackend.OpenGl), MapRenderBackend.Vulkan))
    assertNull(selected(setOf(MapRenderBackend.Metal), MapRenderBackend.Metal))
  }

  @Test
  fun accepts_a_presentation_host_bridge_whose_producer_the_runtime_provides() {
    assertNull(diagnostic(setOf(MapRenderBackend.Vulkan)))
    assertNull(diagnostic(setOf(MapRenderBackend.Vulkan), MapRenderBackend.Vulkan))
  }

  @Test
  fun reports_a_missing_runtime_dependency() {
    val message = checkNotNull(diagnostic(emptySet()))
    assertContains(message, "No MapLibre Native FFI runtime is on the classpath")
    assertContains(message, "maplibre-compose-runtime-<platform>")
  }

  @Test
  fun reports_an_unbridgeable_runtime_backend() {
    val message = checkNotNull(diagnostic(setOf(MapRenderBackend.Metal)))
    assertContains(message, "Metal")
    assertContains(message, "OpenGl -> OpenGl")
    assertContains(message, "Vulkan -> OpenGl")
    assertContains(message, "operating system: Linux (amd64)")
    assertContains(message, "requested backend: platform default")
    assertContains(message, "Compose host: fake presentation host")
    assertContains(
      message,
      "available bridges: ${openGlPresentationHostBridges.joinToString()}",
    )
  }

  @Test
  fun reports_a_requested_backend_the_runtime_lacks() {
    val message = checkNotNull(diagnostic(setOf(MapRenderBackend.OpenGl), MapRenderBackend.Vulkan))
    assertContains(message, "RenderOptions.renderBackend is Vulkan")
    assertContains(message, "renders only with OpenGl")
    assertContains(message, "requested backend: Vulkan")
  }

  @Test
  fun reports_a_requested_backend_the_host_cannot_bridge() {
    val message = checkNotNull(diagnostic(setOf(MapRenderBackend.Metal), MapRenderBackend.Metal))
    assertContains(message, "RenderOptions.renderBackend is Metal")
    assertContains(message, "fake presentation host bridges only OpenGl, Vulkan")
  }
}
