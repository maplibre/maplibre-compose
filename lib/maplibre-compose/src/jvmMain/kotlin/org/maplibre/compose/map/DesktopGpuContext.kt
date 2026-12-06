package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.jetbrains.skia.DirectContext
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.nativeffi.NativePointer

internal interface DesktopGpuContext {
  val skiaContext: DirectContext
}

/**
 * A Metal context, used by Compose on macOS.
 *
 * [skiaContext] and [device] are borrowed. The host must keep them valid until its context callback
 * reports a replacement, and serialize replacement and disposal with its GPU access callback.
 * MapLibre Compose does not close the Skia context or dispose the host's device.
 */
// Exposes Skiko GPU contexts, which are not yet stable.
@ExperimentalMaplibreComposeApi
@Immutable
public class DesktopMetalGpuContext(
  /** The Skia context Compose draws this scene with. */
  override val skiaContext: DirectContext,
  /** `id<MTLDevice>` Compose renders with. */
  public val device: NativePointer,
) : DesktopGpuContext {
  override fun toString(): String = "DesktopMetalGpuContext(device=$device)"
}

/**
 * An OpenGL context, used by Linux OpenGL and Windows ANGLE Compose hosts.
 *
 * [skiaContext] is borrowed. The host must keep it valid until its context callback reports a
 * replacement, and serialize replacement and disposal with its GPU access callback. MapLibre
 * Compose does not close the Skia context.
 */
// Exposes Skiko GPU contexts, which are not yet stable.
@ExperimentalMaplibreComposeApi
@Immutable
public class DesktopOpenGlGpuContext(
  /** The Skia context Compose draws this scene with. */
  override val skiaContext: DirectContext,
  /**
   * Runs [Runnable] with this context current on the calling thread, or skips it when the context
   * is unavailable during surface loss.
   *
   * Must run synchronously, be safe to nest, and release that access when the action returns or
   * throws. Called under the host's GPU access.
   */
  public val withContextCurrent: (Runnable) -> Unit,
) : DesktopGpuContext {
  override fun toString(): String = "DesktopOpenGlGpuContext()"
}

/**
 * A Direct3D 12 context, used by Compose on Windows.
 *
 * [skiaContext] and [device] are borrowed. The host must keep them valid until its context callback
 * reports a replacement, and serialize replacement and disposal with its GPU access callback.
 * MapLibre Compose does not close the Skia context or dispose the host's device.
 */
// Exposes Skiko GPU contexts, which are not yet stable.
@ExperimentalMaplibreComposeApi
@Immutable
public class DesktopDirect3d12GpuContext(
  /** The Skia context Compose draws this scene with. */
  override val skiaContext: DirectContext,
  /** `ID3D12Device` Compose renders with. */
  public val device: NativePointer,
) : DesktopGpuContext {
  override fun toString(): String = "DesktopDirect3d12GpuContext(device=$device)"
}
