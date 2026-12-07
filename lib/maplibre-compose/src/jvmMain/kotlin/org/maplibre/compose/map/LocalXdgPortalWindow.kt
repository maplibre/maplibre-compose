package org.maplibre.compose.map

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import org.maplibre.compose.ExperimentalMaplibreComposeApi

/**
 * The window that XDG portals use to parent system dialogs, such as the Linux location permission
 * prompt.
 *
 * [ProvideDesktopMapPresentationHost] installs the map host's window. Defaults to null, which asks
 * the portal to present its dialog without a parent.
 */
@ExperimentalMaplibreComposeApi
public val LocalXdgPortalWindow: ProvidableCompositionLocal<XdgPortalWindow?> =
  staticCompositionLocalOf {
    null
  }
