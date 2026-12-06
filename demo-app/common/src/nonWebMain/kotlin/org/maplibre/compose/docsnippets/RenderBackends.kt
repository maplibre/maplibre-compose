@file:Suppress("unused")

package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.RenderOptions

@Composable
fun ChooseRenderBackend() {
  // #region render-backend
  MaplibreMap(renderOptions = RenderOptions { renderBackend = RenderBackend.OpenGl })
  // #endregion render-backend
}
