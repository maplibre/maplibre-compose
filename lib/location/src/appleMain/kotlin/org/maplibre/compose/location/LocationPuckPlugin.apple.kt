package org.maplibre.compose.location

import kotlinx.cinterop.toKString
import org.maplibre.compose.location.internal.plugin.mln_location_puck_image_path
import org.maplibre.nativeffi.PluginLibraryPathModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

internal actual suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle) {
  val imagePath =
    checkNotNull(mln_location_puck_image_path()?.toKString()) {
      "Could not resolve Mach-O image path for statically linked mln_location_puck_entry."
    }
  builder.loadPlugin(
    PluginModule.LibraryPath(
      PluginLibraryPathModule(
        path = imagePath,
        symbol = LocationPuckEntrySymbol,
      ),
    ),
  )
}
