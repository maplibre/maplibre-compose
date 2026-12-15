package org.maplibre.compose.map

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toLong
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.PluginEntryPointModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * Creates a plugin from the entry function of a plugin library that is statically linked into the
 * application.
 *
 * The plugin is [reusable][MapPlugin.isReusable], and equals another plugin created with an equal
 * [entryPoint].
 *
 * @param entryPoint The address of the plugin's entry function.
 */
@ExperimentalForeignApi
public fun MapPlugin(entryPoint: COpaquePointer): MapPlugin =
  EntryPointMapPlugin(entryPoint.toLong())

private data class EntryPointMapPlugin(val entryPoint: Long) : MapPlugin {
  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    builder.loadPlugin(
      PluginModule.EntryPoint(
        PluginEntryPointModule(
          entry = NativePointer.ofAddress(entryPoint),
          userData = NativePointer.NULL_POINTER,
        ),
      ),
    )
  }
}
