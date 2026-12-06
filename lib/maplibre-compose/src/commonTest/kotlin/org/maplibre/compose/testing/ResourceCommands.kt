package org.maplibre.compose.testing

import androidx.compose.ui.graphics.ImageBitmap
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.MutableStyleImageHandle
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.ResolvedStyleImage

internal suspend fun MapStyleState.setImage(
  id: String,
  image: ImageBitmap,
): MutableStyleImageHandle {
  images.set(id, ResolvedStyleImage(PreparedImage.fromBitmap(image)))
  return checkNotNull(images[id]?.asMutable)
}
