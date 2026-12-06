package org.maplibre.compose.map.internal.desktop.bridge

import org.maplibre.compose.mlnffi.MlnFfiRenderTarget

/** A producer's view of a shared texture. Access and disposal run on the renderer thread. */
internal interface ImportedMapTexture : AutoCloseable {
  fun target(generation: Long): MlnFfiRenderTarget
}
