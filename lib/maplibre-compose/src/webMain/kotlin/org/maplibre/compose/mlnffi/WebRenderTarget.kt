package org.maplibre.compose.mlnffi

import kotlin.js.JsAny
import org.maplibre.compose.map.MapExtent

/**
 * A borrowed WebGL2 texture in Compose's shared `WebGL2RenderingContext`.
 *
 * [gl] is the shared `WebGL2RenderingContext`, [texture] is the `GL_TEXTURE_2D` (`RGBA8`)
 * `WebGLTexture` owned by Compose's `WebGLRenderTarget`, and [onGlStateMutated] tells Compose
 * (Skiko) to reset its cached GL state whenever driver work runs outside
 * `WebGLRenderTarget.render`.
 */
internal class WebGlBorrowedRenderTarget(
  val gl: JsAny,
  val texture: JsAny,
  override val extent: MapExtent,
  override val generation: Long,
  val deviceKey: Any,
  val onGlStateMutated: () -> Unit = {},
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend = MapRenderBackend.OpenGl
}

/**
 * A standalone browser `HTMLCanvasElement` (or `OffscreenCanvas`) that MapLibre renders directly
 * into on its own WebGL2 context.
 */
internal class WebCanvasRenderTarget(
  val canvas: JsAny,
  override val extent: MapExtent,
  override val generation: Long,
) : MlnFfiRenderTarget {
  override val backend: MapRenderBackend = MapRenderBackend.OpenGl
}
