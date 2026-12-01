package org.maplibre.compose.gljs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.webgl.WebGLRenderTarget
import androidx.compose.ui.platform.webgl.rememberWebGLRenderTarget
import androidx.compose.ui.unit.IntSize
import org.maplibre.compose.map.MapExtent

/** The target for one map frame. */
internal sealed interface GlJsFrameTarget {
  data class Composited(val target: GlJsRenderTarget) : GlJsFrameTarget

  /** Compose has not finished creating its GPU renderer. */
  data object NotReady : GlJsFrameTarget

  /** The measured extent exceeds the GPU limits; wait for a different extent. */
  data object UnsupportedSize : GlJsFrameTarget

  /** A Compose surface without a GPU renderer. The map renders into an unobserved canvas. */
  data object OwnCanvas : GlJsFrameTarget
}

/** Runs MapLibre frames and supplies the painter that presents them. */
internal interface GlJsCompositor : AutoCloseable {
  val painter: Painter?

  /** Runs [renderMap] in the WebGL period that this compositor provides. */
  fun render(extent: MapExtent, renderMap: (GlJsFrameTarget) -> Unit): GlJsFrameTarget
}

internal typealias GlJsCompositorFactory = @Composable (size: IntSize) -> GlJsCompositor

/** Supplies a test compositor when a Compose surface has no WebGL context. */
internal val LocalGlJsCompositor = staticCompositionLocalOf<GlJsCompositorFactory?> { null }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberGlJsCompositor(size: IntSize): GlJsCompositor {
  val factory = LocalGlJsCompositor.current
  if (factory != null) return factory(size)
  val target = rememberWebGLRenderTarget(size)
  val compositor =
    remember(target) {
      if (target == null) DetachedGlJsCompositor() else ComposeGlJsCompositor(target)
    }
  if (compositor is ComposeGlJsCompositor) {
    SideEffect { compositor.requestedSize = size }
  }
  return compositor
}

/** Uses the WebGL target and lifecycle that Compose UI provides. */
@OptIn(ExperimentalComposeUiApi::class)
internal class ComposeGlJsCompositor(private val target: WebGLRenderTarget) : GlJsCompositor {
  private val mapTarget = ComposeGlJsRenderTarget(target)

  /** Mirrors the size last committed to [target] by [rememberWebGLRenderTarget]. */
  var requestedSize: IntSize = IntSize.Zero

  override val painter: Painter = target.painter

  override fun render(
    extent: MapExtent,
    renderMap: (GlJsFrameTarget) -> Unit,
  ): GlJsFrameTarget {
    if (extent.isEmpty) return GlJsFrameTarget.NotReady
    // Layout can publish a new extent before composition commits the matching target size.
    // Wait before calling target.render so Compose does not replace the last painted texture.
    if (
      requestedSize.width != extent.physicalWidth || requestedSize.height != extent.physicalHeight
    ) {
      return GlJsFrameTarget.NotReady
    }
    val gl = mapTarget.gl
    val limit =
      minOf(
        gl.getParameter(gl.MAX_TEXTURE_SIZE).unsafeCast<Int>(),
        gl.getParameter(gl.MAX_RENDERBUFFER_SIZE).unsafeCast<Int>(),
      )
    if (extent.physicalWidth > limit || extent.physicalHeight > limit) {
      return GlJsFrameTarget.UnsupportedSize
    }
    val frameTarget = GlJsFrameTarget.Composited(mapTarget)
    var matchesExtent = false
    val rendered = target.render {
      matchesExtent =
        target.size.width == extent.physicalWidth && target.size.height == extent.physicalHeight
      if (matchesExtent) renderMap(frameTarget)
    }
    return if (rendered && matchesExtent) {
      frameTarget
    } else {
      GlJsFrameTarget.NotReady
    }
  }

  override fun close() {
    target.markGLStateStale()
  }
}

/** A compositor for a Compose surface without a GPU renderer. */
internal class DetachedGlJsCompositor : GlJsCompositor {
  override val painter: Painter? = null

  override fun render(
    extent: MapExtent,
    renderMap: (GlJsFrameTarget) -> Unit,
  ): GlJsFrameTarget {
    renderMap(GlJsFrameTarget.OwnCanvas)
    return GlJsFrameTarget.OwnCanvas
  }

  override fun close() = Unit
}
