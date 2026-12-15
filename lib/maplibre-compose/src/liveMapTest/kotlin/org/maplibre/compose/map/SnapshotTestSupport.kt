package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceLoadRequest
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.withTestMapRuntime

/**
 * Runs [block] with a snapshotter of [baseStyle] and [content] on a real runtime that loads
 * accepted resources from [provider], and closes both afterward.
 */
internal suspend fun withTestSnapshotter(
  baseStyle: BaseStyle,
  provider: MapResourceProvider? = null,
  fallbackFontFaces: List<org.maplibre.compose.style.FontFace> = emptyList(),
  content: @Composable @MaplibreComposable () -> Unit = {},
  block: suspend (runtime: MapRuntime, snapshotter: MapSnapshotter) -> Unit,
) {
  withTestMapRuntime(provider, fallbackFontFaces = fallbackFontFaces) { runtime ->
    val snapshotter = runtime.createSnapshotter(baseStyle, content = content)
    try {
      block(runtime, snapshotter)
    } finally {
      withContext(NonCancellable) {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }
}

internal fun ImageBitmap.pixelAt(x: Int, y: Int): RgbaPixel {
  val pixel = IntArray(1)
  readPixels(buffer = pixel, startX = x, startY = y, width = 1, height = 1)
  val argb = pixel.single()
  return RgbaPixel(
    red = argb ushr 16 and 0xff,
    green = argb ushr 8 and 0xff,
    blue = argb and 0xff,
    alpha = argb ushr 24 and 0xff,
  )
}

/** A style whose only layer is a background of [color], a `#rrggbb` string. */
internal fun backgroundStyle(color: String, id: String = "base"): BaseStyle.Json =
  BaseStyle.Json(
    """{"version":8,"sources":{},"layers":[""" +
      """{"id":"$id","type":"background","paint":{"background-color":"$color"}}]}""",
  )

/**
 * A style whose vector tiles come from [SnapshotTileHost]: tile `z/x/y` is
 * `$SnapshotTileHost/z/x/y.pbf`. Its background is [color], a `#rrggbb` string.
 */
internal fun snapshotTileStyle(color: String = "#336699"): BaseStyle.Json =
  BaseStyle.Json(
    """
    {
      "version": 8,
      "sources": {"tiles": {"type": "vector", "tiles": ["$SnapshotTileHost/{z}/{x}/{y}.pbf"], "maxzoom": 4}},
      "layers": [
        {"id": "base", "type": "background", "paint": {"background-color": "$color"}},
        {"id": "points", "type": "circle", "source": "tiles", "source-layer": "points"}
      ]
    }
    """
      .trimIndent(),
  )

internal const val SnapshotTileHost = "https://tiles.example.test"

/**
 * Serves [SnapshotTileHost] tiles as missing, which does not fail a capture. A request that [hold]
 * matches signals [held] and waits for [release], so a test can keep a capture rendering. [respond]
 * answers held requests after release.
 */
internal class HeldTiles(
  private val hold: (MapResourceLoadRequest) -> Boolean,
  private val respond: (MapResourceLoadRequest) -> MapResourceLoad = { Missing },
) {
  val held = CompletableDeferred<MapResourceLoadRequest>()
  val release = CompletableDeferred<Unit>()

  /**
   * Waits until a held tile request arrives, failing immediately with [capture]'s error if
   * [capture] ends before requesting one.
   */
  suspend fun awaitHeld(capture: Deferred<*>, timeout: Duration = 30.seconds) {
    withTimeout(timeout) {
      select<Unit> {
        held.onAwait {}
        capture.onJoin {
          val outcome = runCatching { capture.await() }
          val cause =
            outcome.exceptionOrNull() ?: (outcome.getOrNull() as? Result<*>)?.exceptionOrNull()
          throw AssertionError(
            "Capture ended before requesting a held tile (outcome=${outcome.getOrNull()})",
            cause,
          )
        }
      }
    }
  }

  val provider =
    MapResourceProvider(
      accepts = { it.url.startsWith(SnapshotTileHost) },
      load = { request ->
        if (hold(request)) {
          held.complete(request)
          release.await()
          respond(request)
        } else Missing
      },
    )

  private companion object {
    val Missing = MapResourceLoad.Failed(MapResourceError.NotFound, "no tile")
  }
}
