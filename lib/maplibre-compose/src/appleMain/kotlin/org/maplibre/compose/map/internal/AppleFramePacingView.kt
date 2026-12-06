package org.maplibre.compose.map.internal

import org.maplibre.nativeffi.NativePointer
import platform.QuartzCore.CAMetalLayer

/**
 * The native `UIView*` or `NSView*` pointer for `FramePacingOptions.view`, resolving [view] or
 * [layer]'s delegate when it is a platform view that can supply a display (an iOS `UIView` in a
 * window, or a macOS `NSView`). Must run on the main thread.
 */
internal expect fun appleFramePacingView(layer: CAMetalLayer, view: Any?): NativePointer?
