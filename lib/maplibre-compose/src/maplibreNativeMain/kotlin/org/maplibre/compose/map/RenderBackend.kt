package org.maplibre.compose.map

import org.maplibre.compose.mlnffi.MapRenderBackend

/**
 * A graphics API that MapLibre Native can render the map with.
 *
 * Each platform's runtime supports some of these: Metal on iOS and macOS, and Vulkan and OpenGL
 * (OpenGL ES on Android) on Android, Linux, and Windows.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
public enum class RenderBackend {
  /** Apple's Metal. */
  Metal,

  /** Vulkan. */
  Vulkan,

  /** OpenGL, or OpenGL ES on Android. */
  OpenGl,
}

internal fun RenderBackend.toMapRenderBackend(): MapRenderBackend =
  when (this) {
    RenderBackend.Metal -> MapRenderBackend.Metal
    RenderBackend.Vulkan -> MapRenderBackend.Vulkan
    RenderBackend.OpenGl -> MapRenderBackend.OpenGl
  }
