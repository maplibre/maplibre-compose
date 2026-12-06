package org.maplibre.compose.map.internal

import androidx.compose.runtime.Immutable
import org.maplibre.nativeffi.RenderBackend
import org.maplibre.nativeffi.RenderBackendFlag

/**
 * A graphics backend MapLibre Native can render a map with.
 *
 * MapLibre is the *producer*: it renders into a target that Compose later draws. Which backends are
 * available depends on the platform's MapLibre Native FFI runtime.
 */
internal enum class MapRenderBackend(
  /** The FFI's name for this backend. */
  val ffi: RenderBackend,
  /** This backend's bit in the runtime's supported-backend mask. */
  val flag: RenderBackendFlag,
) {
  Metal(RenderBackend.METAL, RenderBackendFlag.METAL),
  Vulkan(RenderBackend.VULKAN, RenderBackendFlag.VULKAN),
  OpenGl(RenderBackend.OPEN_GL, RenderBackendFlag.OPEN_GL),
}

/**
 * A graphics backend Compose can draw with.
 *
 * Compose is the *consumer*: it imports the target MapLibre rendered into and composites it with
 * the rest of the UI. Which backend is in use depends on the Compose host and operating system.
 */
internal enum class ComposeRenderBackend {
  Metal,
  Direct3D12,
  OpenGl,
}

/**
 * One producer/consumer combination MapLibre Compose can bridge.
 *
 * Support is declared per pair, since bridging Vulkan to OpenGL is different work from bridging
 * Vulkan to Direct3D 12.
 */
@Immutable
internal data class RenderBackendPair(
  /** The backend MapLibre Native renders with. */
  val producer: MapRenderBackend,
  /** The backend Compose draws with. */
  val consumer: ComposeRenderBackend,
) {
  override fun toString(): String = "$producer -> $consumer"
}
