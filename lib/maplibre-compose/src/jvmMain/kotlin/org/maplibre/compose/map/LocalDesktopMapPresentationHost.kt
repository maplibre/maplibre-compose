package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import java.awt.Window
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.internal.desktop.skiko.AwtMapPresentationHost

/**
 * The [DesktopMapPresentationHost] maps in this composition render against, or `null` while the
 * window has no GPU context.
 *
 * Install one with [ProvideDesktopMapPresentationHost]. An AWT-backed Compose window can obtain its
 * host from [rememberDesktopAwtMapPresentationHost]. Prefer [ProvideDesktopMapPresentationHost]
 * over setting this directly.
 *
 * Reading this outside [ProvideDesktopMapPresentationHost] throws [IllegalStateException].
 * Providing `null` keeps the composition mounted and waits for a host without creating a map
 * surface. Replacing the host recreates the map's GPU resources, even when the two host objects
 * compare equal.
 */
public val LocalDesktopMapPresentationHost:
  ProvidableCompositionLocal<DesktopMapPresentationHost?> =
  compositionLocalOf(referentialEqualityPolicy()) {
    error(
      "No DesktopMapPresentationHost is installed. Wrap this window's content in " +
        "ProvideDesktopMapPresentationHost(...).",
    )
  }

/**
 * Remembers a [DesktopMapPresentationHost] for an AWT-backed Compose [window], such as the window
 * of `singleWindowApplication` or `Window`.
 *
 * On Linux, the host also gives XDG portals the window as the parent of system dialogs, such as the
 * location permission prompt.
 *
 * @param window The window whose content shows the maps: each AWT window has its own GPU context.
 * @throws IllegalStateException if the current operating system isn't macOS, Windows, or Linux.
 */
@Composable
public fun rememberDesktopAwtMapPresentationHost(window: Window): DesktopMapPresentationHost =
  remember(window) { AwtMapPresentationHost(window).presentationHost }

/**
 * Renders maps in [content] against [host].
 *
 * Pass `null` while the window has no GPU context yet; [content] stays mounted and maps wait to
 * create their surface until a non-null host is provided.
 *
 * ```kotlin
 * ProvideDesktopMapPresentationHost(
 *   host = rememberMyDesktopMapPresentationHost(),
 * ) {
 *   MaplibreMap()
 * }
 * ```
 */
@Composable
@NonSkippableComposable
public fun ProvideDesktopMapPresentationHost(
  host: DesktopMapPresentationHost?,
  content: @Composable () -> Unit,
) {
  @OptIn(ExperimentalMaplibreComposeApi::class)
  CompositionLocalProvider(
    LocalDesktopMapPresentationHost provides host,
    LocalXdgPortalWindow provides host?.xdgPortalWindow,
    content = content,
  )
}
