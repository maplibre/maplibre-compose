package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.singleWindowApplication
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.DesktopMapPresentationHost
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.ProvideDesktopMapPresentationHost
import org.maplibre.compose.map.rememberDesktopAwtMapPresentationHost

// #region main
fun main() {
  singleWindowApplication {
    ProvideDesktopMapPresentationHost(host = rememberDesktopAwtMapPresentationHost(window)) {
      App()
    }
  }
}

// #endregion main

@Composable private fun App() = Unit

// #region custom-host
@OptIn(ExperimentalMaplibreComposeApi::class)
fun customMetalHost(
  gpuContext: () -> DesktopMetalGpuContext?,
  runOnGpuThread: (Runnable) -> Unit,
): DesktopMapPresentationHost =
  DesktopMapPresentationHost.macosMetal(
    description = "my Metal window",
    gpuContext = gpuContext,
    runOnGpuThread = runOnGpuThread,
  )
// #endregion custom-host
