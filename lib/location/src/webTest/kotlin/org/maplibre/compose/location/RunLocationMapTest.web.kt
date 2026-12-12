@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.maplibre.compose.location

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import kotlin.js.JsAny
import kotlin.js.JsName
import kotlin.js.Promise
import kotlin.js.unsafeCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asPromise
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.wasm.onWasmReady
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.createMapRuntime

@JsName("Promise") external class LocationJsPromise : JsAny

actual typealias LocationMapTestResult = LocationJsPromise

@OptIn(InternalComposeUiApi::class)
internal actual fun runLocationMapTest(
  block: suspend CoroutineScope.() -> Unit,
): LocationMapTestResult =
  MainScope()
    .async<JsAny?> {
      Promise<JsAny?> { resolve, _ -> onWasmReady { resolve(null) } }.await()
      registerSkikoComposeImplementation()
      block()
      null
    }
    .asPromise()
    .unsafeCast<LocationJsPromise>()

internal actual suspend fun withLocationTestRuntime(
  plugins: List<MapPlugin>,
  block: suspend (MapRuntime) -> Unit,
) {
  val runtime = createMapRuntime { this.plugins = plugins }
  try {
    block(runtime)
  } finally {
    withContext(NonCancellable) {
      runtime.close()
      runtime.awaitClosed()
    }
  }
}
