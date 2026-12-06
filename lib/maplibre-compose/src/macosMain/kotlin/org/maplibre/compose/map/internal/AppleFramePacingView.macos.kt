@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package org.maplibre.compose.map.internal

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import org.maplibre.nativeffi.NativePointer
import platform.AppKit.NSView
import platform.QuartzCore.CAMetalLayer

internal actual fun appleFramePacingView(layer: CAMetalLayer, view: Any?): NativePointer? {
  val nsView = (view as? NSView) ?: (layer.delegate as? NSView) ?: return null
  return NativePointer.ofAddress(nsView.objcPtr().toLong())
}
