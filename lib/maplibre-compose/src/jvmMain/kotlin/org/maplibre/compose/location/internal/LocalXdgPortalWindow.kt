package org.maplibre.compose.location.internal

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import org.maplibre.compose.location.XdgPortalWindow

/**
 * The window that XDG portals use to parent system dialogs, such as the Linux location permission
 * prompt.
 *
 * [ProvideDesktopMapPresentationHost][org.maplibre.compose.map.ProvideDesktopMapPresentationHost]
 * installs the map host's window. Defaults to null, which asks the portal to present its dialog
 * without a parent.
 */
internal val LocalXdgPortalWindow: ProvidableCompositionLocal<XdgPortalWindow?> =
  staticCompositionLocalOf {
    null
  }
