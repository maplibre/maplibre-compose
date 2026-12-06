@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package org.maplibre.compose.map.internal

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import org.maplibre.nativeffi.NativePointer
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIView

internal actual fun appleFramePacingView(layer: CAMetalLayer, view: Any?): NativePointer? {
  val uiView = (view as? UIView) ?: (layer.delegate as? UIView) ?: return null
  return if (uiView.window != null) NativePointer.ofAddress(uiView.objcPtr().toLong()) else null
}
