package org.maplibre.compose.demoapp

import androidx.compose.runtime.Composable
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.demoapp.design.FpsCapRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.map.RenderOptions

@Composable
@OptIn(ExperimentalMaplibreComposeApi::class)
actual fun RenderSettingsItems(settings: DemoSettings) {
  val options = settings.renderOptions
  SectionHeader("Camera projection")
  SegmentedRow(
    options = listOf(false, true),
    selected = options.cameraProjection is CameraProjection.Axonometric,
    optionLabel = { if (it) "Axonometric" else "Perspective" },
    onSelect = { axonometric ->
      settings.renderOptions =
        RenderOptions(options) {
          cameraProjection =
            if (axonometric) CameraProjection.Axonometric() else CameraProjection.Perspective
        }
    },
  )

  SectionHeader("Renderer")
  PlatformRenderSettingsItems(settings)
  FpsCapRow(options.maximumFps) { fps ->
    settings.renderOptions = RenderOptions(options) { maximumFps = fps }
  }
}
