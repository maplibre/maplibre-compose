package org.maplibre.compose.location

import org.maplibre.compose.location.internal.plugin.mln_location_puck_entry_address
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.PluginEntryPointModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

internal actual suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle) {
  val address = mln_location_puck_entry_address().toLong()
  check(address != 0L) {
    "Could not resolve statically linked mln_location_puck_entry address."
  }
  builder.loadPlugin(
    PluginModule.EntryPoint(
      PluginEntryPointModule(
        entry = NativePointer.ofAddress(address),
        userData = NativePointer.NULL_POINTER,
      ),
    ),
  )
}
