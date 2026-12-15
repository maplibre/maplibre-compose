package org.maplibre.compose.map

import dalvik.system.BaseDexClassLoader
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.nativeffi.PluginLibraryPathModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * Creates a plugin from a shared library that is packaged with the application's native libraries,
 * such as `lib/arm64-v8a/libexample.so`.
 *
 * The plugin is [reusable][MapPlugin.isReusable], and equals another plugin created with equal
 * arguments.
 *
 * @param libraryName The library's name without the `lib` prefix and `.so` extension. Must not be
 *   blank.
 * @param entrySymbol The exported symbol of the plugin's entry function. Must not be blank.
 * @throws IllegalArgumentException if [libraryName] or [entrySymbol] is blank.
 */
public fun MapPlugin(libraryName: String, entrySymbol: String): MapPlugin {
  require(libraryName.isNotBlank()) { "libraryName must not be blank" }
  require(entrySymbol.isNotBlank()) { "entrySymbol must not be blank" }
  return NativeLibraryMapPlugin(libraryName, entrySymbol)
}

private data class NativeLibraryMapPlugin(val libraryName: String, val entrySymbol: String) :
  MapPlugin {
  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    val libraryPath =
      (MapPlugin::class.java.classLoader as? BaseDexClassLoader)?.findLibrary(libraryName)
        ?: run {
          System.loadLibrary(libraryName)
          System.mapLibraryName(libraryName)
        }
    builder.loadPlugin(
      PluginModule.LibraryPath(PluginLibraryPathModule(path = libraryPath, symbol = entrySymbol)),
    )
  }
}
