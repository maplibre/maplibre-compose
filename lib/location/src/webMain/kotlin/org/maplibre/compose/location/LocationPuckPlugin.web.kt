package org.maplibre.compose.location

import kotlin.js.JsAny
import kotlin.js.Promise
import kotlinx.coroutines.await
import org.maplibre.compose.location.internal.LocationPuckWasmBase64
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.PluginWebModule
import org.maplibre.nativeffi.RegistryBuilderHandle
import org.maplibre.nativeffi.WebObject

private var cachedWasmModule: JsAny? = null

internal actual suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle) {
  val wasmModule =
    cachedWasmModule
      ?: compileWasmFromBase64(LocationPuckWasmBase64).await<JsAny>().also {
        cachedWasmModule = it
      }
  WebObject.of(wasmModule).use { handle ->
    builder.loadPlugin(PluginModule.WebModule(PluginWebModule(module = handle.handle)))
  }
}

private fun compileWasmFromBase64(base64: String): Promise<JsAny> =
  js(
    "WebAssembly.compile(Uint8Array.from(atob(base64), function(c) { return c.charCodeAt(0); }))",
  )
