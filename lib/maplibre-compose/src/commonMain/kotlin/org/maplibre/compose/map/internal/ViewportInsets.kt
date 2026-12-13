package org.maplibre.compose.map.internal

import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.DpPadding
import org.maplibre.nativeffi.EdgeInsets

/** Layers layout-owned insets outside app-owned camera padding. Main only. */
internal class ViewportInsets {
  private var requested = EdgeInsets()
  var applied = EdgeInsets()
    private set

  private var pendingCameraPadding: DpPadding? = null

  fun set(insets: DpPadding): Boolean {
    val next = insets.toEdgeInsets()
    if (requested == next) return false
    requested = next
    return true
  }

  /** A new engine cannot apply camera framing before it has a real viewport. */
  fun prepareCamera(requested: CameraPosition?): CameraPosition? {
    applied = EdgeInsets()
    pendingCameraPadding = requested?.padding?.takeUnless { it == DpPadding.Zero }
    return requested?.copy(padding = DpPadding.Zero)
  }

  fun cameraForAssignment(position: CameraPosition, hasViewport: Boolean): CameraPosition {
    if (hasViewport) return position
    pendingCameraPadding = position.padding.takeUnless { it == DpPadding.Zero }
    return position.copy(padding = DpPadding.Zero)
  }

  /** Returns effective engine padding only when an inset or deferred camera padding changed. */
  fun apply(beforeChange: () -> Unit, currentCamera: () -> CameraPosition): EdgeInsets? {
    if (requested == applied && pendingCameraPadding == null) return null
    beforeChange()
    val effective = requested + (pendingCameraPadding ?: currentCamera().padding)
    applied = requested
    pendingCameraPadding = null
    return effective
  }
}

private operator fun EdgeInsets.plus(padding: DpPadding): EdgeInsets =
  EdgeInsets(
    top = top + padding.top.value,
    left = left + padding.left.value,
    bottom = bottom + padding.bottom.value,
    right = right + padding.right.value,
  )
