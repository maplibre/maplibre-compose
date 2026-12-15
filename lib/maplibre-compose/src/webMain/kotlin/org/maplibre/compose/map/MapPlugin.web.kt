package org.maplibre.compose.map

import kotlin.js.JsAny
import kotlin.js.Promise
import kotlinx.coroutines.await
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.PluginWebModule
import org.maplibre.nativeffi.RegistryBuilderHandle
import org.maplibre.nativeffi.WebObject

/**
 * Creates a plugin from a WebAssembly plugin module. The module is compiled when a runtime first
 * installs the plugin, and later runtimes reuse the compiled module.
 *
 * The plugin is [reusable][MapPlugin.isReusable], and equals another plugin created with an equal
 * [wasmBase64].
 *
 * @param wasmBase64 The bytes of the `.wasm` module in Base64. Must not be blank.
 * @throws IllegalArgumentException if [wasmBase64] is blank.
 */
public fun MapPlugin(wasmBase64: String): MapPlugin {
  require(wasmBase64.isNotBlank()) { "wasmBase64 must not be blank" }
  return WasmMapPlugin(wasmBase64)
}

private data class WasmMapPlugin(val wasmBase64: String) : MapPlugin {
  private var compiledModule: JsAny? = null

  override val isReusable: Boolean
    get() = true

  @DelicateMaplibreComposeApi
  override suspend fun install(builder: RegistryBuilderHandle) {
    val module =
      compiledModule
        ?: compileWasmFromBase64(wasmBase64).await<JsAny>().also { compiledModule = it }
    WebObject.of(module).use { handle ->
      builder.loadPlugin(PluginModule.WebModule(PluginWebModule(module = handle.handle)))
    }
  }

  override fun toString(): String = "WasmMapPlugin(${wasmBase64.length} Base64 characters)"
}

private fun compileWasmFromBase64(base64: String): Promise<JsAny> =
  js(
    "WebAssembly.compile(Uint8Array.from(atob(base64), function(c) { return c.charCodeAt(0); }))",
  )
