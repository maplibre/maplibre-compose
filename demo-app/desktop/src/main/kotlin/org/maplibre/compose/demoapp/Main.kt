package org.maplibre.compose.demoapp

import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.singleWindowApplication
import org.maplibre.compose.map.ProvideDesktopMapPresentationHost
import org.maplibre.compose.map.rememberDesktopAwtMapPresentationHost

// #region main
fun main(args: Array<String>) {
  val launch = DemoLaunch.parse(args.toList())
  val windowState = launch.windowSize?.let { WindowState(size = it) } ?: WindowState()
  singleWindowApplication(state = windowState, title = "MapLibre Compose") {
    val host = rememberDesktopAwtMapPresentationHost(window)
    ProvideDesktopMapPresentationHost(host = host) { DemoApp(launch) }
  }
}

// #endregion main
