package org.maplibre.compose.mlnffi

import androidx.compose.runtime.Immutable
import kotlin.jvm.JvmInline
import org.maplibre.compose.map.MapExtent

/**
 * A borrowed pointer address or 64-bit Vulkan handle. The host owns the resource; MapLibre Compose
 * never frees, retains, or dereferences it.
 */
@Immutable
@JvmInline
public value class NativeHandle(public val address: Long) {
  public val isNull: Boolean
    get() = address == 0L

  override fun toString(): String = "NativeHandle(0x${address.toString(16)})"
}

/**
 * A render target the host has allocated for MapLibre Native to render into. These are *borrowed*:
 * the host allocates, recycles, and frees them.
 */
internal interface MlnFfiRenderTarget {
  /** The backend MapLibre must render with to use this target. */
  val backend: MapRenderBackend

  val extent: MapExtent

  /**
   * Identifies the underlying target allocation.
   *
   * Increment this when handles change allocation, including after resize, surface loss, or pool
   * rotation. Keep the retired allocation readable until asked to draw a different one.
   */
  val generation: Long
}
