package org.maplibre.compose.map

import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.map.internal.resolvePluginLibrary
import org.maplibre.nativeffi.PluginLibraryPathModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

/**
 * Creates a plugin from a shared library that is packaged as a classpath resource.
 *
 * The library for the running platform is the resource `<resourceDirectory>/<platform>/<file>`. The
 * platform is `macos-arm64`, `linux-x64`, `linux-arm64`, `windows-x64`, or `windows-arm64`, and the
 * file is [libraryName] as [System.mapLibraryName] spells it, such as `libexample.dylib`. A library
 * inside a JAR is copied to a per-user cache directory before it loads.
 *
 * The plugin is [reusable][MapPlugin.isReusable], and equals another plugin created with equal
 * arguments.
 *
 * @param libraryName The library's name without its platform prefix and extension.
 * @param entrySymbol The exported symbol of the plugin's entry function.
 * @param resourceDirectory The resource directory that holds one directory for each platform.
 * @param classLoader The class loader that reads the resource.
 */
public fun MapPlugin(
  libraryName: String,
  entrySymbol: String,
  resourceDirectory: String,
  classLoader: ClassLoader,
): MapPlugin = ResourceLibraryMapPlugin(libraryName, entrySymbol, resourceDirectory, classLoader)

private data class ResourceLibraryMapPlugin(
  val libraryName: String,
  val entrySymbol: String,
  val resourceDirectory: String,
  val classLoader: ClassLoader,
) : MapPlugin {
  private val libraryPath: String by lazy {
    resolvePluginLibrary(libraryName, resourceDirectory, classLoader)
  }

  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    builder.loadPlugin(
      PluginModule.LibraryPath(PluginLibraryPathModule(path = libraryPath, symbol = entrySymbol)),
    )
  }
}
