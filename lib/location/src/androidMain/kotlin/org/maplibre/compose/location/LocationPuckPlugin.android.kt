package org.maplibre.compose.location

import dalvik.system.BaseDexClassLoader
import org.maplibre.nativeffi.PluginLibraryPathModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

internal actual suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle) {
  val libraryPath =
    (LocationPuckPlugin::class.java.classLoader as? BaseDexClassLoader)?.findLibrary(
      "mln_location_puck",
    )
      ?: run {
        System.loadLibrary("mln_location_puck")
        "libmln_location_puck.so"
      }
  builder.loadPlugin(
    PluginModule.LibraryPath(
      PluginLibraryPathModule(
        path = libraryPath,
        symbol = LocationPuckEntrySymbol,
      ),
    ),
  )
}
