package org.maplibre.compose.map.internal

import kotlin.js.JsAny
import org.maplibre.compose.map.MapExtent

/**
 * A texture that Compose's `WebGLRenderTarget` owns, in the `WebGL2RenderingContext` that Compose
 * draws with.
 *
 * [gl] is that context and [texture] is the `RGBA8` `WebGLTexture`. [onGlStateMutated] tells Skiko
 * to reset its cached GL state after MapLibre uses the context outside `WebGLRenderTarget.render`.
 */
internal class WebGlBorrowedRenderTarget(
  val gl: JsAny,
  val texture: JsAny,
  override val extent: MapExtent,
  override val generation: Long,
  val deviceKey: Any,
  val onGlStateMutated: () -> Unit,
) : MapRenderTarget {
  override val backend: MapRenderBackend = MapRenderBackend.OpenGl
}

/** An `HTMLCanvasElement` or `OffscreenCanvas` that MapLibre renders into with its own context. */
internal class WebCanvasRenderTarget(
  val canvas: JsAny,
  override val extent: MapExtent,
  override val generation: Long,
) : MapRenderTarget {
  override val backend: MapRenderBackend = MapRenderBackend.OpenGl
}
