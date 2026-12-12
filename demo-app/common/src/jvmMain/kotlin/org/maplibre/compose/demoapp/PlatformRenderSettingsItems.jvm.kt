package org.maplibre.compose.demoapp

import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import org.maplibre.compose.map.LocalDesktopMapPresentationHost
import org.maplibre.compose.map.RenderBackend
import org.maplibre.nativeffi.RenderBackendFlag
import org.maplibre.nativeffi.getLibraryCapabilities
import org.maplibre.nativeffi.loadNativeLibrary

@Composable
actual fun PlatformRenderSettingsItems(settings: DemoSettings) {
  val mapBackends = remember {
    runCatching {
        loadNativeLibrary()
        val supported = getLibraryCapabilities().renderBackends
        listOf(
            RenderBackendFlag.METAL to "Metal",
            RenderBackendFlag.VULKAN to "Vulkan",
            RenderBackendFlag.OPEN_GL to "OpenGL",
            RenderBackendFlag.WEB_GPU to "WebGPU",
          )
          .filter { (flag, _) -> flag in supported }
          .joinToString(" / ") { (_, name) -> name }
      }
      .getOrDefault("unavailable")
  }
  val host = LocalDesktopMapPresentationHost.current
  ListItem(
    supportingContent = {
      val backend =
        when (settings.renderOptions.renderBackend) {
          RenderBackend.Metal -> "Metal"
          RenderBackend.Vulkan -> "Vulkan"
          RenderBackend.OpenGl -> "OpenGL"
          null -> "default"
        }
      Text("MapLibre $backend ($mapBackends) → ${host?.description ?: "no GPU context"}")
    },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
  ) {
    Text("Rendering bridge")
  }
}
