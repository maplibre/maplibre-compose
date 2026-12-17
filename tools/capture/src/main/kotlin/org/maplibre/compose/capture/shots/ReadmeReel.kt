@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.capture.shots

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import org.maplibre.compose.capture.Easing
import org.maplibre.compose.capture.OutputSpec
import org.maplibre.compose.capture.Reel
import org.maplibre.compose.capture.Shot
import org.maplibre.compose.capture.Still
import org.maplibre.compose.capture.Transition
import org.maplibre.compose.capture.cameraTrack
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.StyleOptions

/**
 * Pure-daylight, seamless-looping README hero animation (11.4s, retina 2x @ 24fps):
 * 1. Clean label-free Gouache globe -> smooth 3.0s orbital dive into Elliott Bay to track the 3D
 *    WSF ferry gliding into Colman Dock beneath 3D Downtown Seattle.
 * 2. Live LocationPuckLayer climbing the real OSM Hörnliweg trail toward Hörnlihütte & Matterhorn.
 * 3. Smooth orbital pull-out from the Alps straight back to the exact opening Gouache globe frame
 *    (zero dark/white strobe on either GitHub light or dark theme, smooth loop seam).
 */
fun readmeReel(): Reel =
  Reel(
    name = "readme",
    description =
      "Pure-daylight seamless-looping README hero: Gouache globe dive into Seattle 3D ferry, " +
        "Matterhorn OSM trail hike, and orbital pull-out back to the opening globe.",
    output = OutputSpec(size = DpSize(960.dp, 540.dp), density = 2f, fps = 24, crf = 20),
    shots =
      listOf(
        globeToSeattleFerryShot(
          name = "readme-globe-to-seattle",
          duration = 5.6.seconds,
          startLon = -106.0,
          diveEndTime = 3.0,
          attributionAlign = AttributionAlign.Center,
          stills = listOf(Still(name = "readme-poster", at = 4.4)),
        ),
        matterhornHikeShot(
          name = "readme-matterhorn-hike",
          duration = 3.6.seconds,
          transition = Transition.Dissolve(0.6.seconds),
          attributionAlign = AttributionAlign.Center,
          stills = emptyList(),
        ),
        Shot(
          name = "readme-return-globe",
          description =
            "Orbital pull-out from the Alps straight back to the exact opening Gouache globe.",
          baseStyle = BaseStyle.Uri(GouacheStyleUrl),
          prepareStyle = { loadFilteredStyle(GouacheStyleUrl, dropAllSymbols = true) },
          duration = 3.4.seconds,
          transition = Transition.Dissolve(0.6.seconds),
          camera =
            cameraTrack {
              at(0.0, "9.2/46.1/7.9/20/42")
              at(3.4, "1.70/34.0/-106.0/0/0", Easing.Fly)
            },
          styleOptions = { StyleOptions { projection = Projection(ProjectionType.Globe) } },
          overlay = { canvas, w, h, density, _ ->
            drawAttributionPill(
              canvas,
              w,
              h,
              density,
              "© OpenStreetMap, OpenFreeMap",
              dark = false,
              align = AttributionAlign.Center,
            )
          },
        ),
      ),
  )

/**
 * Portrait mobile companion feed for the multiplatform README hero, synchronized frame-for-frame
 * with [readmeReel] (11.4s @ 24fps, 360x740dp @ 1.5x).
 */
fun readmeMobileReel(): Reel =
  Reel(
    name = "readme-mobile",
    description = "Portrait mobile companion loop synchronized with readmeReel.",
    output = OutputSpec(size = DpSize(360.dp, 740.dp), density = 1.5f, fps = 24, crf = 20),
    shots =
      listOf(
        globeToSeattleFerryShot(
          name = "readme-mobile-globe-to-seattle",
          duration = 5.6.seconds,
          startZoom = 0.72,
          startLon = -106.0,
          diveEndTime = 3.0,
          portraitFraming = true,
          showAttribution = false,
          stills =
            listOf(
              Still(name = "mobile-globe", at = 0.0),
              Still(name = "mobile-seattle", at = 4.4),
            ),
        ),
        matterhornHikeShot(
          name = "readme-mobile-matterhorn",
          duration = 3.6.seconds,
          transition = Transition.Dissolve(0.6.seconds),
          showAttribution = false,
          stills = listOf(Still(name = "mobile-matterhorn", at = 1.8)),
        ),
        Shot(
          name = "readme-mobile-return-globe",
          description = "Portrait orbital pull-out back to the opening globe.",
          baseStyle = BaseStyle.Uri(GouacheStyleUrl),
          prepareStyle = { loadFilteredStyle(GouacheStyleUrl, dropAllSymbols = true) },
          duration = 3.4.seconds,
          transition = Transition.Dissolve(0.6.seconds),
          camera =
            cameraTrack {
              at(0.0, "8.6/46.1/7.9/20/42")
              at(3.4, "0.72/34.0/-106.0/0/0", Easing.Fly)
            },
          styleOptions = { StyleOptions { projection = Projection(ProjectionType.Globe) } },
        ),
      ),
  )
