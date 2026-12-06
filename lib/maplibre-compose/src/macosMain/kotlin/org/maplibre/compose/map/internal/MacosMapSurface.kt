package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import kotlinx.cinterop.BetaInteropApi
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.AppKitMapEntry
import org.maplibre.compose.map.LocalAppKitMapHost
import platform.AppKit.NSView
import platform.Foundation.NSMakeRect
import platform.Metal.MTLPixelFormatBGRA8Unorm
import platform.QuartzCore.CAMetalLayer

@OptIn(BetaInteropApi::class)
@Composable
internal fun MacosMapSurface(
  renderer: MapRenderer,
  unavailable: String?,
  maximumFps: Int?,
  presentWindow: Boolean,
  modifier: Modifier = Modifier,
) {
  if (unavailable != null) {
    DisposableEffect(unavailable) {
      MapLog.e { "macOS MapLibre Compose cannot present a map\n$unavailable" }
      onDispose {}
    }
    Box(modifier)
  } else {
    val host = LocalAppKitMapHost.current
    val controller =
      remember(renderer, host) {
        AppleSurfaceController(renderer, maximumFps) {
          runCatching { renderer.close() }
            .onFailure { MapLog.e(it) { "Failed to close the macOS map renderer" } }
        }
      }
    DisposableEffect(controller) { onDispose { controller.close() } }
    SideEffect { controller.setMaximumFps(maximumFps) }
    ObserveLifecycleStarted(controller, controller::setActive)
    if (!presentWindow) {
      Box(modifier)
    } else {
      val entry =
        remember(controller) {
          val layer =
            CAMetalLayer().apply {
              opaque = false
              pixelFormat = MTLPixelFormatBGRA8Unorm
            }
          val view =
            NSView(NSMakeRect(0.0, 0.0, 0.0, 0.0)).apply {
              wantsLayer = true
              this.layer = layer
            }
          AppKitMapEntry(
            view,
            resized = { bounds, scale, visible ->
              layer.contentsScale = scale.toDouble()
              if (visible && !bounds.isEmpty) {
                controller.surfaceLayoutChanged(
                  layer,
                  MapExtent.fromPhysical(
                    bounds.width.toInt(),
                    bounds.height.toInt(),
                    scale.toDouble(),
                  ),
                  view,
                )
              } else {
                controller.surfaceDestroyed(layer)
              }
            },
            detach = { controller.surfaceDestroyed(layer) },
          )
        }
      DisposableEffect(host, entry) {
        host.add(entry)
        onDispose { host.remove(entry) }
      }
      val scale = LocalDensity.current.density
      Box(
        modifier
          .onGloballyPositioned { coordinates ->
            val position = coordinates.positionInRoot()
            val bounds =
              Rect(
                position.x,
                position.y,
                position.x + coordinates.size.width,
                position.y + coordinates.size.height,
              )
            host.layout(entry, bounds, coordinates.boundsInRoot(), scale)
          }
          .drawBehind { drawRect(Color.Transparent, blendMode = BlendMode.Clear) },
      )
    }
  }
}
