@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.capture.shots

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import org.maplibre.compose.capture.Easing
import org.maplibre.compose.capture.OutputSpec
import org.maplibre.compose.capture.Reel
import org.maplibre.compose.capture.Shot
import org.maplibre.compose.capture.Still
import org.maplibre.compose.capture.cameraTrack
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.HillshadeLayer
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.Terrain

private const val OpenFreeMapLiberty = "https://tiles.openfreemap.org/styles/liberty"
private const val MapterhornDem = "https://tiles.mapterhorn.com/tilejson.json"

/** Every reel available to `mise run capture`. */
fun allReels(): List<Reel> = listOf(exampleReel(), releaseReel(), readmeReel(), readmeMobileReel())

/** A minimal example reel demonstrating declarative base-style + layer composition. */
fun exampleReel(): Reel =
  Reel(
    name = "example",
    description = "Example shot using declarative terrain, sky, and hillshade layers.",
    output = OutputSpec(size = DpSize(960.dp, 540.dp), density = 2f, fps = 30),
    shots = listOf(matterhornShot()),
  )

private fun matterhornShot(): Shot {
  val dem = RasterDemTileSource(id = "mapterhorn-dem", uri = MapterhornDem)
  return Shot(
    name = "matterhorn",
    description = "A pass up the Zermatt valley toward the Matterhorn with 3D terrain and sky.",
    baseStyle = BaseStyle.Uri(OpenFreeMapLiberty),
    duration = 4.seconds,
    camera =
      cameraTrack {
        at(0.0, "11.2/45.995/7.71/200/76")
        at(4.0, "11.45/45.99/7.70/228/74", Easing.Linear)
      },
    stills = listOf(Still(name = "matterhorn-hero", at = 2.0)),
    styleOptions = {
      StyleOptions {
        projection = Projection(ProjectionType.Globe)
        terrain = Terrain(dem) { exaggeration = 1.5f }
        sky = Sky {
          skyColor = const(Color(0xFF88C6FC))
          horizonColor = const(Color.White)
          fogColor = const(Color.White)
          atmosphereBlend =
            interpolate(linear(), zoom(), 0 to const(1f), 5 to const(1f), 7 to const(0f))
        }
      }
    },
  ) {
    Anchor.Below({ it.id == "building" || it.type == "symbol" }) {
      HillshadeLayer(id = "terrain-hillshade", source = dem) {
        exaggeration = const(0.35f)
        shadowColor = const(Color(0xFF473B24))
      }
    }
  }
}
