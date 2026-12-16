@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package org.maplibre.compose.extraplugins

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

@JsName("Promise") external class ExtraPluginsJsPromise : JsAny

actual typealias ExtraPluginsMapTestResult = ExtraPluginsJsPromise

@OptIn(InternalComposeUiApi::class)
internal actual fun runExtraPluginsMapTest(
  block: suspend CoroutineScope.() -> Unit,
): ExtraPluginsMapTestResult =
  MainScope()
    .async<JsAny?> {
      Promise<JsAny?> { resolve, _ -> onWasmReady { resolve(null) } }.await()
      registerSkikoComposeImplementation()
      block()
      null
    }
    .asPromise()
    .unsafeCast<ExtraPluginsJsPromise>()

internal actual suspend fun withExtraPluginsTestRuntime(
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
