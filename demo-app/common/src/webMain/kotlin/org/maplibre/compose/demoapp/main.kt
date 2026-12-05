package org.maplibre.compose.demoapp

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import org.jetbrains.skiko.wasm.onWasmReady

@OptIn(ExperimentalComposeUiApi::class)
internal fun startDemo() {
  // Reachable use so production DCE keeps @js-joda/timezone. See JsJodaTimeZone.kt.
  @Suppress("UNUSED_VARIABLE") val keepJsJodaTimeZone = jsJodaTz
  document.getElementById("ferry-root")?.remove()
  onWasmReady {
    val launch = DemoLaunch.parse(::launchParameter)
    // Compose leaves pinch zoom to the browser; here touches drive the map and the app instead.
    document.body!!.style.setProperty("touch-action", "none")
    ComposeViewport(document.body!!) { DemoApp(launch) }
  }
}

private fun launchParameter(name: String): String? =
  js("new URLSearchParams(window.location.search).get(name)")
