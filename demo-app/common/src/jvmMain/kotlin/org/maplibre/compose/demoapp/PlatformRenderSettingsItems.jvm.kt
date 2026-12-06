package org.maplibre.compose.demoapp

import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import org.maplibre.compose.map.LocalDesktopMapPresentationHost
import org.maplibre.nativeffi.RenderBackendFlag
import org.maplibre.nativeffi.loadNativeLibrary
import org.maplibre.nativeffi.supportedRenderBackendMask

@Composable
actual fun PlatformRenderSettingsItems(settings: DemoSettings) {
  val mapBackends = remember {
    runCatching {
        loadNativeLibrary()
        val supported = supportedRenderBackendMask()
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
      val backend = settings.renderOptions.renderBackend?.name ?: "default backend"
      Text("MapLibre $backend of $mapBackends → ${host?.description ?: "no GPU context"}")
    },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
  ) {
    Text("Rendering bridge")
  }
}
