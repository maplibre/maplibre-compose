package org.maplibre.compose.map

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import kotlinx.cinterop.useContents
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyWithoutToString
import org.maplibre.nativeffi.NativePointer
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectMake
import platform.Metal.MTLPixelFormatBGRA8Unorm
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta

/**
 * A UIKit map surface backed by [presentation]. Add it to your view hierarchy and size it with
 * UIKit layout. Its window supplies the display scale and frame pacing, including on a CarPlay
 * display.
 *
 * The view attaches its Metal layer while it has a window and a positive size, and detaches when
 * removed or given an empty size. Rendering pauses while the window's scene is inactive. The host
 * can also pause rendering through [AppleMapPresentation.isActive] and must close the presentation
 * when finished. One view or layer can attach to a presentation at a time.
 *
 * This view only renders. It installs no gesture recognizers; forward host gestures through
 * [AppleMapPresentation.state]. Compose's [MaplibreMap] supplies its own input handling. Create and
 * use this view on the main thread.
 */
@IntentionallyWithoutToString(
  reason = ExemptionReason.INTEROP,
  description = "UIView inherits from NSObject, where Kotlin/Native forbids overriding toString().",
)
public class MaplibreMapView(
  public val presentation: AppleMapPresentation,
  frame: CValue<CGRect> = CGRectMake(0.0, 0.0, 0.0, 0.0),
) : UIView(frame) {
  private var binding: AppleMapPresentation.LayerBinding? = null
  private var attachedScreen: NativePointer? = null

  private val metalLayer: CAMetalLayer
    get() = layer as CAMetalLayer

  init {
    presentation.checkOpen()
    opaque = false
    metalLayer.opaque = false
    metalLayer.pixelFormat = MTLPixelFormatBGRA8Unorm
  }

  override fun didMoveToWindow() {
    super.didMoveToWindow()
    // A different window can belong to another scene on the same screen.
    detach()
    updateLayer()
  }

  override fun layoutSubviews() {
    super.layoutSubviews()
    updateLayer()
  }

  override fun description(): String = "MaplibreMapView(presentation=$presentation)"

  @OptIn(BetaInteropApi::class)
  private fun updateLayer() {
    val screen = window?.screen
    val width = bounds.useContents { size.width }
    val height = bounds.useContents { size.height }
    if (screen == null || width <= 0.0 || height <= 0.0) {
      detach()
      return
    }
    // A closed state or failed presenter leaves an inert view until the host removes it.
    if (presentation.isClosed || presentation.state.isClosed) return
    val scale = screen.scale
    contentScaleFactor = scale
    metalLayer.contentsScale = scale
    val physicalWidth = (width * scale).toInt().coerceAtLeast(1)
    val physicalHeight = (height * scale).toInt().coerceAtLeast(1)
    val screenPointer = NativePointer.ofAddress(screen.objcPtr().toLong())
    if (binding != null && attachedScreen != screenPointer) detach()
    val current = binding
    if (current == null) {
      attachedScreen = screenPointer
      binding = presentation.attachLayer(metalLayer, physicalWidth, physicalHeight, scale.toFloat())
    } else {
      current.update(physicalWidth, physicalHeight, scale.toFloat())
    }
  }

  internal fun detach() {
    attachedScreen = null
    binding?.close()
    binding = null
  }

  public companion object : UIViewMeta() {
    @OptIn(BetaInteropApi::class) override fun layerClass(): ObjCClass = CAMetalLayer
  }
}
