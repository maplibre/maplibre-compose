@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.capture.shots

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.capture.Easing
import org.maplibre.compose.capture.OutputSpec
import org.maplibre.compose.capture.Reel
import org.maplibre.compose.capture.Shot
import org.maplibre.compose.capture.Still
import org.maplibre.compose.capture.Transition
import org.maplibre.compose.capture.cameraTrack
import org.maplibre.compose.capture.numberTrack
import org.maplibre.compose.capture.plugin.GlobeAtmosphereLayer
import org.maplibre.compose.capture.plugin.IridescentSurfaceLayer
import org.maplibre.compose.expression.dsl.asNumber
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.dsl.heatmapDensity
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.neq
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.expression.value.LineCap
import org.maplibre.compose.expression.value.LineJoin
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.expression.value.SymbolAnchor
import org.maplibre.compose.extraplugins.BackdropGradient
import org.maplibre.compose.extraplugins.BackdropLayer
import org.maplibre.compose.extraplugins.GltfLayer
import org.maplibre.compose.extraplugins.ParticleOverlayLayer
import org.maplibre.compose.extraplugins.ParticleOverlayLayerBlend
import org.maplibre.compose.extraplugins.StarfieldDistribution
import org.maplibre.compose.extraplugins.StarfieldLayer
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.layer.FillExtrusionLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.layer.HeatmapLayer
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.LineLayer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.location.LocationPuckLayer
import org.maplibre.compose.location.LocationPuckStyle
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.compose.source.getBaseSource
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.source.rememberVectorTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.MultiPolygon
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

internal const val GouacheStyleUrl = "https://code.sargunv.dev/gouache/style.json"
private const val FiordStyleUrl = "https://tiles.openfreemap.org/styles/fiord"
private const val PositronStyleUrl = "https://tiles.openfreemap.org/styles/positron"
private const val ProtomapsLightStyleUrl =
  "https://api.protomaps.com/styles/v5/light/en.json?key=73c45a97eddd43fb"
private const val OpenFreeMapPlanetUrl = "https://tiles.openfreemap.org/planet"
private const val OpenLandmarksOrigin = "https://open-landmarks.benmaps.fr"
private const val UsgsEarthquakeFeedUrl =
  "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/2.5_month.geojson"

private val GouacheGlobeDroppedLayers =
  setOf("label-country", "label-water-ocean", "label-state", "label-capital")

/**
 * Seamless-looping Slack release announcement reel (33.0s, 1080p 30fps, BT.709):
 * 1. Sunlit Gouache 3D Earth in deep space -> atmospheric dive into Elliott Bay -> low-poly 3D glTF
 *    Washington State Ferry cruising along a shrinking WSF-green route into Colman Dock.
 * 2. 3D alpine terrain (Matterhorn) with live vermilion LocationPuckLayer continuously climbing the
 *    OSM Hörnliweg trail toward Hörnlihütte.
 * 3. Subject-locked continuous Eiffel Tower glTF orbit with clipped base buildings and shadow.
 * 4. Label-free twilight Chicago River glide toward Marina City in volumetric snow -> orbital
 *    pull-out straight into the sunlit-atmosphere Fiord night globe in a luminous starfield.
 * 5. Six-style continuously rotating globe morph in deep space: Fiord night -> VersaTiles Satellite
 *    -> Custom Rust iridescent shader -> Protomaps Light -> Positron + live USGS Ring of Fire
 *    earthquake heatmap -> Gouache sunlit Earth settling back to the opening frame.
 */
fun releaseReel(): Reel =
  Reel(
    name = "release",
    description =
      "Release announcement video: continuous globe dive into 3D WSF ferry, Matterhorn OSM trail " +
        "hike, Eiffel Tower glTF orbit, twilight Chicago snow pull-out, and 6-style globe morph " +
        "with live earthquake heatmap.",
    output = OutputSpec(size = DpSize(960.dp, 540.dp), density = 2f, fps = 30, crf = 16),
    shots =
      listOf(
        globeToSeattleFerryShot(
          startZoom = GlobeMorphZoom,
          startLat = GlobeMorphLat,
          startLon = ReleaseLoopLon,
          spaceOpening = true,
        ),
        matterhornHikeShot(),
        parisEiffelShot(),
        chicagoToGlobeShot(),
        globeMorphSatelliteShot(),
        globeMorphIridescentShot(),
        globeMorphProtomapsLightShot(),
        globeMorphPositronEarthquakesShot(),
        globeMorphGouacheShot(),
      ),
  )

/**
 * Shot 1 (8.4s, unbroken Gouache take): Begins diving immediately from the clean Gouache globe into
 * Elliott Bay; the 3D WSF ferry is already cruising at steady linear speed as the dive lands and
 * keeps moving smoothly through the outgoing dissolve.
 */
internal fun globeToSeattleFerryShot(
  name: String = "globe-to-seattle-ferry",
  duration: Duration = 8.4.seconds,
  startZoom: Double = 1.70,
  startLat: Double = 34.0,
  startLon: Double = -104.0,
  diveEndTime: Double = 3.4,
  spaceOpening: Boolean = false,
  portraitFraming: Boolean = false,
  showAttribution: Boolean = true,
  attributionAlign: AttributionAlign = AttributionAlign.Right,
  stills: List<Still> =
    listOf(
      Still(name = "01-globe", at = 0.0),
      Still(name = "02-seattle-ferry", at = 5.6),
    ),
): Shot {
  val totalSec = duration.inWholeMilliseconds / 1000.0
  val fadeStart = (diveEndTime - 0.8).coerceAtLeast(0.0)
  val fadeEnd = diveEndTime

  val overlayAlpha = numberTrack {
    at(0.0, 0.0)
    at(fadeStart, 0.0, Easing.Linear)
    at(fadeEnd, 1.0, Easing.EaseInOut)
    at(totalSec, 1.0, Easing.Linear)
  }
  val spaceStarsAlpha = numberTrack {
    at(0.0, if (spaceOpening) 1.0 else 0.0)
    at(0.55, if (spaceOpening) 1.0 else 0.0, Easing.Linear)
    at(1.85, 0.0, Easing.EaseInOut)
    at(totalSec, 0.0, Easing.Linear)
  }
  // Ferry is already cruising smoothly before the camera finishes its dive and clears bottom edge.
  val ferryProgress = numberTrack {
    at(0.0, 0.922)
    at(fadeStart, 0.922, Easing.Linear)
    at(totalSec, 0.992, Easing.Linear)
  }

  val activeRoute = BainbridgeToSeattleRoute
  val segmentLengths = activeRoute.zipWithNext(::approximateDistanceMeters)
  val totalLength = segmentLengths.sum()

  val colmanDockFeature =
    FeatureCollection(
      listOf(
        Feature(
          geometry = Point(activeRoute.last()),
          properties = buildJsonObject { put("name", "Colman Dock") },
        ),
      ),
    )

  var ferryGlbUrl: String? = null

  return Shot(
    name = name,
    description =
      "Clean Gouache globe diving into Elliott Bay to track a continuously moving 3D glTF WSF ferry.",
    baseStyle = BaseStyle.Uri(GouacheStyleUrl),
    prepareStyle = { loadFilteredStyle(GouacheStyleUrl, dropIds = GouacheGlobeDroppedLayers) },
    duration = duration,
    camera =
      cameraTrack {
        at(0.0, "$startZoom/$startLat/$startLon/0/0")
        if (portraitFraming) {
          at(diveEndTime, "14.55/47.6030/-122.3438/58/59", Easing.Fly)
          at(totalSec, "15.05/47.6034/-122.3394/48/61", Easing.Linear)
        } else {
          at(diveEndTime, "14.90/47.6042/-122.3452/64/61", Easing.Fly)
          at(totalSec, "15.48/47.6044/-122.3396/50/63", Easing.Linear)
        }
      },
    stills = stills,
    prepare = { ferryGlbUrl = resolveWsfFerryGlbUri() },
    styleOptions = { t ->
      StyleOptions {
        projection = Projection(ProjectionType.Globe)
        if (spaceOpening && t < 1.55) {
          light = Light {
            anchor = const(IlluminationAnchor.Viewport)
            color = const(Color(0xFFFFFBF4))
            intensity = const(0.55f)
            position = const(listOf(1.5f, 300f, 66f))
          }
        } else {
          light = Light {
            anchor = const(IlluminationAnchor.Map)
            color = const(Color(0xFFFFFBF4))
            intensity = const(0.40f)
            position = const(listOf(1.15f, 215f, 52f))
            shadowIntensity = const(0.55f)
          }
        }
        if (spaceOpening) {
          sky = Sky {
            skyColor = const(Color(0xFF183663))
            horizonColor = const(Color(0xFF8CD0FF))
            atmosphereBlend =
              interpolate(linear(), zoom(), 0 to const(0.52f), 4 to const(0.32f), 6 to const(0f))
          }
        }
      }
    },
    overlay =
      if (showAttribution) {
        { canvas, w, h, density, t ->
          drawAttributionPill(
            canvas,
            w,
            h,
            density,
            "© OpenStreetMap, OpenFreeMap",
            darkWeight = spaceStarsAlpha(t).toFloat(),
            align = attributionAlign,
          )
        }
      } else null,
  ) { t ->
    val glbUrl = checkNotNull(ferryGlbUrl) { "WSF ferry glb was not prepared before capture" }
    val alpha = overlayAlpha(t).toFloat()
    val starsAlpha = spaceStarsAlpha(t).toFloat()
    val density = LocalDensity.current.density

    if (starsAlpha > 0.005f) {
      SharedSpaceStars(opacityScale = starsAlpha)
      SharedSpaceBackdrop()
    }

    val terminalSource = rememberGeoJsonSource(GeoJsonData.Features(colmanDockFeature))
    val calloutBadge =
      cachedMaterialCallout(
        title = "Colman Dock",
        subtitle = "Bainbridge Ferry",
        icon = CalloutIcon.Ferry,
        containerArgb = 0xFFD2F0E2.toInt(),
        onContainerArgb = 0xFF005236.toInt(),
        density = density,
      )

    val distance = ferryProgress(t) * totalLength
    val sample = sampleRoute(activeRoute, segmentLengths, distance)

    val completedSource =
      rememberGeoJsonSource(
        GeoJsonData.Features(
          Feature(geometry = LineString(sample.completed), properties = JsonObject(emptyMap())),
        ),
      )
    val remainingSource =
      rememberGeoJsonSource(
        GeoJsonData.Features(
          Feature(geometry = LineString(sample.remaining), properties = JsonObject(emptyMap())),
        ),
      )
    val ferryModelSource =
      rememberGeoJsonSource(
        GeoJsonData.Features(
          Feature(geometry = Point(sample.position), properties = JsonObject(emptyMap())),
        ),
      )

    if (alpha > 0.005f) {
      Anchor.Below({ it.type == "symbol" }) {
        LineLayer(id = "ferry-completed-wake", source = completedSource) {
          color = const(Color(0xFF64748B))
          width = const(3.dp)
          dasharray = const(listOf(2.2f, 2.2f))
          opacity = const(0.65f * alpha)
        }
        LineLayer(id = "ferry-route-casing", source = remainingSource) {
          color = const(Color.White)
          width = const(7.dp)
          cap = const(LineCap.Round)
          join = const(LineJoin.Round)
          opacity = const(0.95f * alpha)
        }
        LineLayer(id = "ferry-route-active", source = remainingSource) {
          color = const(Color(0xFF006E4A))
          width = const(4.2.dp)
          cap = const(LineCap.Round)
          join = const(LineJoin.Round)
          opacity = const(alpha)
        }
        CircleLayer(id = "colman-dock-dot", source = terminalSource) {
          radius = const(4.5.dp)
          color = const(Color.White)
          opacity = const(alpha)
          strokeWidth = const(2.5.dp)
          strokeColor = const(Color(0xFF006E4A))
          strokeOpacity = const(alpha)
        }
      }
      Anchor.Above({ it.id == "building-3d" }) {
        GltfLayer(id = "wsf-ferry-model", source = ferryModelSource) {
          url = const(glbUrl)
          heading = const(sample.bearingDegrees.toFloat())
          scale = const(1.15f)
          opacity = const(alpha)
        }
      }
      SymbolLayer(id = "colman-dock-callout", source = terminalSource) {
        iconImage = image(calloutBadge)
        iconSize = const(1f)
        iconAnchor = const(SymbolAnchor.Bottom)
        iconAllowOverlap = const(true)
        iconOpacity = const(alpha)
      }
    }
  }
}

/**
 * Shot 2 (4.8s, Dissolve): Pure Gouache 3D terrain with outdoor navigation context — both the
 * camera and the vermilion LocationPuckLayer move at constant linear velocity through both
 * transitions so the hiker is already climbing on entry and never stalls.
 */
internal fun matterhornHikeShot(
  name: String = "matterhorn-hike",
  duration: Duration = 4.8.seconds,
  transition: Transition = Transition.Dissolve(0.6.seconds),
  showAttribution: Boolean = true,
  attributionAlign: AttributionAlign = AttributionAlign.Right,
  stills: List<Still> = listOf(Still(name = "03-matterhorn-hike", at = 2.4)),
): Shot {
  val totalSec = duration.inWholeMilliseconds / 1000.0
  val hikeProgress = numberTrack {
    at(0.0, 0.14)
    at(totalSec, 0.88, Easing.Linear)
  }

  val trail = HornliwegOsmTrail
  val segmentLengths = trail.zipWithNext(::approximateDistanceMeters)
  val totalLength = segmentLengths.sum()

  val trailheadFeature =
    FeatureCollection(
      listOf(
        Feature(
          geometry = Point(trail.first()),
          properties = buildJsonObject { put("name", "Schwarzsee") },
        ),
      ),
    )
  val hutFeature =
    FeatureCollection(
      listOf(
        Feature(
          geometry = Point(trail.last()),
          properties = buildJsonObject { put("name", "Hörnlihütte") },
        ),
      ),
    )

  return Shot(
    name = name,
    description =
      "Live LocationPuckLayer continuously climbing the OSM Hörnliweg trail on 3D Matterhorn terrain.",
    baseStyle = BaseStyle.Uri(GouacheStyleUrl),
    duration = duration,
    transition = transition,
    camera =
      cameraTrack {
        at(0.0, "12.66/45.9888/7.6945/232/73")
        at(totalSec, "12.92/45.9852/7.6855/235/73", Easing.Linear)
      },
    stills = stills,
    overlay =
      if (showAttribution) {
        { canvas, w, h, density, _ ->
          drawAttributionPill(
            canvas,
            w,
            h,
            density,
            "© OpenStreetMap, OpenFreeMap",
            dark = false,
            align = attributionAlign,
          )
        }
      } else null,
  ) { t ->
    val density = LocalDensity.current.density
    val distance = hikeProgress(t) * totalLength
    val sample = sampleRoute(trail, segmentLengths, distance)

    val completedSource =
      rememberGeoJsonSource(
        GeoJsonData.Features(
          Feature(geometry = LineString(sample.completed), properties = JsonObject(emptyMap())),
        ),
      )
    val remainingSource =
      rememberGeoJsonSource(
        GeoJsonData.Features(
          Feature(geometry = LineString(sample.remaining), properties = JsonObject(emptyMap())),
        ),
      )
    val trailheadSource = rememberGeoJsonSource(GeoJsonData.Features(trailheadFeature))
    val hutSource = rememberGeoJsonSource(GeoJsonData.Features(hutFeature))
    val hutBadge =
      cachedMaterialCallout(
        title = "Hörnlihütte",
        subtitle = "3260 m",
        icon = CalloutIcon.Mountain,
        containerArgb = 0xFFFFDFD0.toInt(),
        onContainerArgb = 0xFF9A2E05.toInt(),
        density = density,
      )

    Anchor.Below({ it.type == "symbol" }) {
      LineLayer(id = "hike-completed", source = completedSource) {
        color = const(Color(0xFF475569))
        width = const(3.dp)
        dasharray = const(listOf(2.0f, 2.0f))
        opacity = const(0.75f)
      }
      LineLayer(id = "hike-remaining-casing", source = remainingSource) {
        color = const(Color.White)
        width = const(6.5.dp)
        cap = const(LineCap.Round)
        join = const(LineJoin.Round)
        opacity = const(0.95f)
      }
      LineLayer(id = "hike-remaining", source = remainingSource) {
        color = const(Color(0xFFD9480F))
        width = const(3.8.dp)
        cap = const(LineCap.Round)
        join = const(LineJoin.Round)
      }
      CircleLayer(id = "hike-trailhead-dot", source = trailheadSource) {
        radius = const(4.dp)
        color = const(Color.White)
        strokeWidth = const(2.dp)
        strokeColor = const(Color(0xFF334155))
      }
      CircleLayer(id = "hike-hut-dot", source = hutSource) {
        radius = const(4.5.dp)
        color = const(Color.White)
        strokeWidth = const(2.5.dp)
        strokeColor = const(Color(0xFFD9480F))
      }
    }
    SymbolLayer(id = "hike-hut-callout", source = hutSource) {
      iconImage = image(hutBadge)
      iconSize = const(1f)
      iconAnchor = const(SymbolAnchor.Bottom)
      iconAllowOverlap = const(true)
    }
    LocationPuckLayer(
      id = "hiker-puck",
      location = sample.position,
      bearing = sample.bearing,
      accuracyRadius = (48.0 + 10.0 * sin(t * 2.6)).meters,
      bearingAccuracy = 24.degrees,
    ) {
      style =
        LocationPuckStyle(
          radius = 12.dp,
          color = Color(0xFFD9480F),
          borderWidth = 3.dp,
          shadowRadius = 18.dp,
          bearingRadius = 24.dp,
          bearingAccuracyColor = Color(0x4DD9480F),
          accuracyColor = Color(0x28D9480F),
          perspectiveCompensation = 1.0f,
          tiltDisplacement = 4.dp,
        )
      val instant = TransitionOptions(duration = Duration.ZERO)
      locationTransition = instant
      bearingTransition = instant
      accuracyRadiusTransition = instant
      bearingAccuracyTransition = instant
    }
  }
}

/**
 * Shot 3 (4.6s, Dissolve): First-party GltfLayer & clip plugin — constant-velocity subject-locked
 * orbit centered dead-on the Eiffel Tower with all symbols stripped so nothing crosses the tower.
 */
private fun parisEiffelShot(): Shot {
  val duration = 4.6.seconds
  var landmarks: LoadedLandmarks? = null
  val totalSec = duration.inWholeMilliseconds / 1000.0
  val azimuth = numberTrack {
    at(0.0, 198.0)
    at(totalSec, 254.0, Easing.Linear)
  }
  val gouacheBuildingLayers =
    JsonArray(
      listOf(
        JsonPrimitive("building"),
        JsonPrimitive("building-outline"),
        JsonPrimitive("building-3d"),
      ),
    )
  return Shot(
    name = "paris-eiffel",
    description =
      "Constant-velocity orbit centered directly on the Eiffel Tower glTF landmark with clipped buildings.",
    baseStyle = BaseStyle.Uri(GouacheStyleUrl),
    prepareStyle = { loadFilteredStyle(GouacheStyleUrl, dropAllSymbols = true) },
    duration = duration,
    transition = Transition.Dissolve(0.6.seconds),
    camera =
      cameraTrack {
        at(0.0, "15.20/48.85837/2.29448/-36/56")
        at(totalSec, "15.20/48.85837/2.29448/24/56", Easing.Linear)
      },
    stills = listOf(Still(name = "04-paris-eiffel", at = 2.4)),
    prepare = { landmarks = fetchOpenLandmarks() },
    styleOptions = { t ->
      StyleOptions {
        light = Light {
          anchor = const(IlluminationAnchor.Map)
          color = const(Color.White)
          intensity = const(0.45f)
          position = const(listOf(1.5f, azimuth(t).toFloat(), 52f))
          shadowIntensity = const(0.62f)
        }
      }
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(
        canvas,
        w,
        h,
        density,
        "© OpenStreetMap, OpenFreeMap, Open Landmarks",
        dark = false,
      )
    },
  ) { _ ->
    val data = checkNotNull(landmarks) { "Open Landmarks were not fetched before capture" }
    val modelSource = rememberGeoJsonSource(GeoJsonData.Features(data.models))
    val clipSource = rememberGeoJsonSource(GeoJsonData.Features(data.clips)) { tolerance = 0f }

    Anchor.Above({ it.id == "building-3d" }) {
      GltfLayer(id = "landmarks-detail", source = modelSource) {
        minZoom = 13f
        url = feature["detail_url"].asString()
        heading = const(180f)
      }
    }
    Layer(id = "landmarks-clip", type = "org.maplibre.mlnrs.plugin.clip", source = clipSource) {
      root("minzoom", JsonPrimitive(13f))
      root("org.maplibre.mlnrs.plugin:clip-layers", gouacheBuildingLayers)
      root("org.maplibre.mlnrs.plugin:clip-mode", JsonPrimitive("exclude"))
    }
  }
}

// --- Mirrored Bookend & 6-Style Continuously Rotating Globe Morph ---
// All six finale globes share ONE bright deep-space starfield & backdrop and ONE continuous
// angular speed (22 deg/s) with matched longitudes so every style shows rich continents and
// resolves full-circle on sunlit Gouache Earth.

private const val GlobeMorphZoom = 1.48
private const val GlobeMorphLat = 22.0
private const val GlobeMorphDegPerSec = 30.0
private const val GlobeMorphOverlapSec = 0.65

private const val ChicagoGlideEndSec = 3.6
private const val ChicagoPulloutEndSec = 6.0
private const val ChicagoTotalSec = 7.2
private const val FiordSpinStartLon = -65.0
private const val FiordSpinEndLon =
  FiordSpinStartLon + GlobeMorphDegPerSec * (ChicagoTotalSec - ChicagoPulloutEndSec) // -29.0

private const val SatelliteMorphDurationSec = 2.2
private const val SatelliteMorphStartLon =
  FiordSpinStartLon +
    GlobeMorphDegPerSec * ((ChicagoTotalSec - ChicagoPulloutEndSec) - GlobeMorphOverlapSec) // -48.5
private const val SatelliteMorphEndLon =
  SatelliteMorphStartLon + GlobeMorphDegPerSec * SatelliteMorphDurationSec // +17.5

private const val IridescentMorphDurationSec = 2.2
private const val IridescentMorphStartLon =
  SatelliteMorphStartLon +
    GlobeMorphDegPerSec * (SatelliteMorphDurationSec - GlobeMorphOverlapSec) // -2.0
private const val IridescentMorphEndLon =
  IridescentMorphStartLon + GlobeMorphDegPerSec * IridescentMorphDurationSec // +64.0

private const val ProtomapsMorphDurationSec = 2.2
private const val ProtomapsMorphStartLon =
  IridescentMorphStartLon +
    GlobeMorphDegPerSec * (IridescentMorphDurationSec - GlobeMorphOverlapSec) // +44.5
private const val ProtomapsMorphEndLon =
  ProtomapsMorphStartLon + GlobeMorphDegPerSec * ProtomapsMorphDurationSec // +110.5

private const val PositronMorphDurationSec = 2.8
private const val PositronMorphStartLon =
  ProtomapsMorphStartLon +
    GlobeMorphDegPerSec * (ProtomapsMorphDurationSec - GlobeMorphOverlapSec) // +91.0
private const val PositronMorphEndLon =
  PositronMorphStartLon + GlobeMorphDegPerSec * PositronMorphDurationSec // +175.0

private const val GouacheMorphLinearSec = 2.9
private const val GouacheMorphEaseOutSec = 1.0
private const val GouacheMorphDurationSec = GouacheMorphLinearSec + GouacheMorphEaseOutSec // 3.9s
private const val GouacheMorphStartLon =
  PositronMorphStartLon +
    GlobeMorphDegPerSec * (PositronMorphDurationSec - GlobeMorphOverlapSec) // +155.5
private const val GouacheMorphLinearEndLon =
  GouacheMorphStartLon + GlobeMorphDegPerSec * GouacheMorphLinearSec // +242.5
// Cubic EaseOut has initial derivative 3 * delta / dt; delta = 10 deg over 1.0s matches 30 deg/s
// with C1 continuity and settles to 0 deg/s at +252.5 deg == -107.5 deg (exact opening frame!).
private const val GouacheMorphEndLon = GouacheMorphLinearEndLon + 10.0 // +252.5
private const val ReleaseLoopLon = GouacheMorphEndLon - 360.0 // -107.5

/**
 * Shot 4 (7.2s, Dissolve): First-party ParticleOverlayLayer -> mirrored orbital pull-out. Glides
 * continuously down the label-free Chicago River toward Marina City in volumetric snow, then pulls
 * smoothly out into the Fiord dark globe illuminated by style-spec Sky atmosphere inside a luminous
 * starfield.
 */
private fun chicagoToGlobeShot(): Shot {
  val snowAlpha = numberTrack {
    at(0.0, 0.88)
    at(ChicagoGlideEndSec, 0.88, Easing.Linear)
    at(ChicagoGlideEndSec + 0.9, 0.0, Easing.EaseInOut)
  }
  val spaceStarsAlpha = numberTrack {
    at(0.0, 0.0)
    at(ChicagoGlideEndSec + 0.3, 0.0, Easing.Linear)
    at(ChicagoPulloutEndSec, 1.0, Easing.EaseInOut)
    at(ChicagoTotalSec, 1.0, Easing.Linear)
  }
  return Shot(
    name = "chicago-to-globe",
    description =
      "Continuous twilight glide down the Chicago River toward Marina City in volumetric snow, " +
        "pulling smoothly out into the Fiord night globe with style-spec atmospheric light.",
    baseStyle = BaseStyle.Uri(FiordStyleUrl),
    prepareStyle = {
      loadFilteredStyle(
        FiordStyleUrl,
        dropAllSymbols = true,
        waterColorHex = "#285580",
      )
    },
    duration = ChicagoTotalSec.seconds,
    transition = Transition.Dissolve(0.8.seconds),
    camera =
      cameraTrack {
        at(0.0, "14.95/41.8866/-87.6365/76/62")
        at(ChicagoGlideEndSec, "15.55/41.8881/-87.6284/76/60", Easing.Linear)
        at(
          ChicagoPulloutEndSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$FiordSpinStartLon/0/0",
          Easing.Fly,
        )
        at(ChicagoTotalSec, "$GlobeMorphZoom/$GlobeMorphLat/$FiordSpinEndLon/0/0", Easing.Linear)
      },
    stills =
      listOf(
        Still(name = "05-chicago-snow", at = 2.4),
        Still(name = "06-globe-dark", at = 6.5),
      ),
    styleOptions = {
      StyleOptions {
        projection = Projection(ProjectionType.Globe)
        light = Light {
          anchor = const(IlluminationAnchor.Viewport)
          color = const(Color(0xFFDCEBFF))
          intensity = const(0.55f)
          position = const(listOf(1.5f, 300f, 66f))
          shadowIntensity = const(0.55f)
        }
        sky = Sky {
          skyColor = const(Color(0xFF0E2242))
          horizonColor = const(Color(0xFF5CAEFF))
          fogColor = const(Color(0xFF203552))
          skyHorizonBlend = const(0.55f)
          horizonFogBlend = const(0.7f)
          fogGroundBlend = const(0.85f)
          atmosphereBlend =
            interpolate(linear(), zoom(), 0 to const(0.48f), 5 to const(0.42f), 7 to const(0f))
        }
      }
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© OpenStreetMap, OpenFreeMap", dark = true)
    },
  ) { t ->
    val tiles = getBaseSource<VectorTileSource>(id = "openmaptiles")
    val starsOpacity = spaceStarsAlpha(t).toFloat()
    val snowOpacity = snowAlpha(t).toFloat()

    if (starsOpacity > 0.005f) {
      SharedSpaceStars(opacityScale = starsOpacity)
    }
    SharedSpaceBackdrop()

    if (tiles != null) {
      Anchor.Below({ it.type == "symbol" }) {
        FillExtrusionLayer(id = "fiord-building-3d", source = tiles, sourceLayer = "building") {
          minZoom = 14f
          filter = feature["hide_3d"] neq const(true)
          roundedCornerDistance = const(4f)
          color = const(Color(0xFF394D6A))
          roofColor = const(Color(0xFF536C8F))
          height = feature["render_height"].asNumber(const(0f))
          base = feature["render_min_height"].asNumber(const(0f))
          verticalGradient = const(true)
          ambientOcclusionWallIntensity = const(0.45f)
          ambientOcclusionWallRadius = const(3.5f)
          ambientOcclusionGroundIntensity = const(0.45f)
          ambientOcclusionGroundRadius = const(3.5f)
        }
      }
    }
    if (snowOpacity > 0.005f) {
      ParticleOverlayLayer(id = "chicago-snow") {
        density = const(8.5f)
        color = const(Color(0xE8EEF6FF))
        opacity = const(snowOpacity)
        layerBlend = const(ParticleOverlayLayerBlend.Normal)
        size = const(4.4.dp)
        blur = const(0.62f)
        direction = const(140f)
        elevation = const(-66f)
        spread = const(22f)
        speed = const(82f)
        turbulence = const(32f)
        spin = const(70f)
        time = const(t.toFloat())
      }
    }
  }
}

/**
 * Shot 5 (2.2s, Dissolve): VersaTiles photographic satellite Earth with physical style-spec
 * atmosphere crescent in deep space.
 */
private fun globeMorphSatelliteShot(): Shot {
  val satelliteStyle = BaseStyle.Json {
    put("version", 8)
    put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
    putJsonObject("sources") {
      putJsonObject("satellite") {
        put("type", "raster")
        putJsonArray("tiles") {
          add(JsonPrimitive("https://tiles.versatiles.org/tiles/satellite-raster/{z}/{x}/{y}"))
        }
        put("maxzoom", 19)
      }
    }
    putJsonArray("layers") {
      add(
        buildJsonObject {
          put("id", "background")
          put("type", "background")
          putJsonObject("paint") { put("background-color", "#081224") }
        },
      )
      add(
        buildJsonObject {
          put("id", "satellite")
          put("type", "raster")
          put("source", "satellite")
        },
      )
    }
  }
  return Shot(
    name = "globe-morph-satellite",
    description = "Matched-rotation photographic satellite Earth with style-spec atmosphere.",
    baseStyle = satelliteStyle,
    duration = SatelliteMorphDurationSec.seconds,
    transition = Transition.Dissolve(GlobeMorphOverlapSec.seconds),
    camera =
      cameraTrack {
        at(0.0, "$GlobeMorphZoom/$GlobeMorphLat/$SatelliteMorphStartLon/0/0")
        at(
          SatelliteMorphDurationSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$SatelliteMorphEndLon/0/0",
          Easing.Linear,
        )
      },
    stills = listOf(Still(name = "07-globe-satellite", at = 1.1)),
    styleOptions = {
      spaceGlobeStyleOptions(
        skyColor = Color(0xFF142E57),
        horizonColor = Color(0xFF7CC6FF),
        atmosphereBlend = 0.52f,
      )
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© VersaTiles", dark = true)
    },
  ) {
    SharedSpaceStars(opacityScale = 1f)
    SharedSpaceBackdrop()
  }
}

/**
 * Shot 6 (2.2s, Dissolve): Custom Rust GPU iridescent globe shader placed in the middle of the
 * style morph (not the closing frame) inside the shared luminous starfield.
 */
private fun globeMorphIridescentShot(): Shot {
  val emptySpaceStyle = BaseStyle.Json {
    put("version", 8)
    put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
    putJsonObject("sources") {}
    putJsonArray("layers") {}
  }
  return Shot(
    name = "globe-morph-iridescent",
    description =
      "Matched-rotation dissolve into the custom Rust iridescent globe shader mid-sequence.",
    baseStyle = emptySpaceStyle,
    duration = IridescentMorphDurationSec.seconds,
    transition = Transition.Dissolve(GlobeMorphOverlapSec.seconds),
    camera =
      cameraTrack {
        at(0.0, "$GlobeMorphZoom/$GlobeMorphLat/$IridescentMorphStartLon/0/0")
        at(
          IridescentMorphDurationSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$IridescentMorphEndLon/0/0",
          Easing.Linear,
        )
      },
    stills = listOf(Still(name = "08-globe-iridescent", at = 1.1)),
    styleOptions = {
      StyleOptions {
        projection = Projection(ProjectionType.Globe)
        sky = Sky.None
      }
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© OpenStreetMap, OpenFreeMap", dark = true)
    },
  ) { t ->
    val tiles = rememberVectorTileSource(OpenFreeMapPlanetUrl)

    SharedSpaceStars(opacityScale = 1f)
    SharedSpaceBackdrop()
    BackgroundLayer("globe-ground") { color = const(Color(0xFF141224)) }

    IridescentSurfaceLayer("globe-surface") {
      scale = const(1.05f)
      sheen = const(1.1f)
      speed = const(1.0f)
      time = const(t.toFloat())
    }
    FillLayer("globe-oceans", tiles, "water") {
      color = const(Color(0xFF020311))
      opacity = const(0.94f)
    }
    LineLayer("globe-borders", tiles, "boundary") {
      filter = feature["admin_level"] eq const(2)
      color = const(Color(0x669EEDFF))
      width = const(0.6.dp)
    }
    GlobeAtmosphereLayer("globe-atmosphere") {
      thickness = const(1.05f)
      reflection = const(1.0f)
      color = const(Color(0xFF1FBDFF))
      speed = const(1.0f)
      time = const(t.toFloat())
    }
  }
}

/**
 * Shot 7 (2.2s, Dissolve): Protomaps Light globe with turquoise oceans, warm cream deserts, and
 * mint forests floating in the shared starfield.
 */
private fun globeMorphProtomapsLightShot(): Shot =
  Shot(
    name = "globe-morph-protomaps-light",
    description = "Matched-rotation Protomaps Light globe with style-spec atmospheric light.",
    baseStyle = BaseStyle.Uri(ProtomapsLightStyleUrl),
    prepareStyle = { loadFilteredStyle(ProtomapsLightStyleUrl, dropAllSymbols = true) },
    duration = ProtomapsMorphDurationSec.seconds,
    transition = Transition.Dissolve(GlobeMorphOverlapSec.seconds),
    camera =
      cameraTrack {
        at(0.0, "$GlobeMorphZoom/$GlobeMorphLat/$ProtomapsMorphStartLon/0/0")
        at(
          ProtomapsMorphDurationSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$ProtomapsMorphEndLon/0/0",
          Easing.Linear,
        )
      },
    stills = listOf(Still(name = "09-globe-protomaps-light", at = 1.1)),
    styleOptions = {
      spaceGlobeStyleOptions(
        skyColor = Color(0xFF16355E),
        horizonColor = Color(0xFF7FD0FF),
        atmosphereBlend = 0.26f,
        lightColor = Color.White,
        lightIntensity = 0.50f,
      )
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© OpenStreetMap, Protomaps", dark = true)
    },
  ) {
    SharedSpaceStars(opacityScale = 1f)
    SharedSpaceBackdrop()
  }

/**
 * Shot 8 (2.6s, Dissolve): Clean white monochrome Positron globe showcasing live USGS 30-day
 * earthquake HeatmapLayer data visualization across the Himalayas, Indonesia, and Ring of Fire.
 */
private fun globeMorphPositronEarthquakesShot(): Shot {
  var earthquakeGeoJson: String? = null
  return Shot(
    name = "globe-morph-positron-earthquakes",
    description =
      "Matched-rotation monochrome Positron globe lit by a live USGS earthquake HeatmapLayer.",
    baseStyle = BaseStyle.Uri(PositronStyleUrl),
    prepareStyle = { loadFilteredStyle(PositronStyleUrl, dropAllSymbols = true) },
    prepare = {
      earthquakeGeoJson = withContext(Dispatchers.IO) { fetchTextSync(UsgsEarthquakeFeedUrl) }
    },
    duration = PositronMorphDurationSec.seconds,
    transition = Transition.Dissolve(GlobeMorphOverlapSec.seconds),
    camera =
      cameraTrack {
        at(0.0, "$GlobeMorphZoom/$GlobeMorphLat/$PositronMorphStartLon/0/0")
        at(
          PositronMorphDurationSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$PositronMorphEndLon/0/0",
          Easing.Linear,
        )
      },
    stills = listOf(Still(name = "10-globe-positron-earthquakes", at = 1.5)),
    styleOptions = {
      spaceGlobeStyleOptions(
        skyColor = Color(0xFF12284A),
        horizonColor = Color(0xFF7EC4FF),
        atmosphereBlend = 0.22f,
        lightColor = Color.White,
        lightIntensity = 0.50f,
      )
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© OpenStreetMap, OpenFreeMap, USGS", dark = true)
    },
  ) {
    val usgs = checkNotNull(earthquakeGeoJson) { "USGS feed was not fetched before capture" }
    val source = rememberGeoJsonSource(GeoJsonData.JsonString(usgs))
    val magnitude = feature["mag"].asNumber()

    SharedSpaceStars(opacityScale = 1f)
    SharedSpaceBackdrop()

    HeatmapLayer(id = "positron-usgs-heatmap", source = source) {
      weight = interpolate(linear(), magnitude, 2.5 to const(0.20f), 7.0 to const(1f))
      intensity = const(1.35f)
      radius = const(20.dp)
      opacity = const(0.92f)
      color =
        interpolate(
          linear(),
          heatmapDensity(),
          0.0 to const(Color(0x00F59E0B)),
          0.22 to const(Color(0xAAFB923C)),
          0.52 to const(Color(0xE0EA580C)),
          0.82 to const(Color(0xF5DC2626)),
          1.0 to const(Color(0xFF7F1D1D)),
        )
    }
  }
}

/**
 * Shot 9 (2.6s, Dissolve): Full-circle closing frame on sunlit Gouache Earth with style-spec
 * atmospheric glow rotating smoothly inside the shared luminous starfield.
 */
private fun globeMorphGouacheShot(): Shot =
  Shot(
    name = "globe-morph-gouache",
    description =
      "Full-circle closing sunlit Gouache Earth with style-spec atmosphere in deep space.",
    baseStyle = BaseStyle.Uri(GouacheStyleUrl),
    prepareStyle = { loadFilteredStyle(GouacheStyleUrl, dropAllSymbols = true) },
    duration = GouacheMorphDurationSec.seconds,
    transition = Transition.Dissolve(GlobeMorphOverlapSec.seconds),
    camera =
      cameraTrack {
        at(0.0, "$GlobeMorphZoom/$GlobeMorphLat/$GouacheMorphStartLon/0/0")
        at(
          GouacheMorphLinearSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$GouacheMorphLinearEndLon/0/0",
          Easing.Linear,
        )
        at(
          GouacheMorphDurationSec,
          "$GlobeMorphZoom/$GlobeMorphLat/$GouacheMorphEndLon/0/0",
          Easing.EaseOut,
        )
      },
    stills = listOf(Still(name = "11-globe-gouache-space", at = GouacheMorphDurationSec)),
    styleOptions = {
      spaceGlobeStyleOptions(
        skyColor = Color(0xFF183663),
        horizonColor = Color(0xFF8CD0FF),
        atmosphereBlend = 0.52f,
      )
    },
    overlay = { canvas, w, h, density, _ ->
      drawAttributionPill(canvas, w, h, density, "© OpenStreetMap, OpenFreeMap", dark = true)
    },
  ) {
    SharedSpaceStars(opacityScale = 1f)
    SharedSpaceBackdrop()
  }

private fun spaceGlobeStyleOptions(
  skyColor: Color,
  horizonColor: Color,
  atmosphereBlend: Float,
  lightColor: Color = Color(0xFFFFFBF4),
  lightIntensity: Float = 0.55f,
): StyleOptions = StyleOptions {
  projection = Projection(ProjectionType.Globe)
  light = Light {
    anchor = const(IlluminationAnchor.Viewport)
    color = const(lightColor)
    intensity = const(lightIntensity)
    position = const(listOf(1.5f, 300f, 66f))
  }
  sky = Sky {
    this.skyColor = const(skyColor)
    this.horizonColor = const(horizonColor)
    this.atmosphereBlend = const(atmosphereBlend)
  }
}

@Composable
@MaplibreComposable
private fun SharedSpaceStars(opacityScale: Float) {
  // Space layers use DestinationOver blending, so stars come first and the backdrop fills behind.
  // Sized to survive H.264 4:2:0 compression crisply at 1080p and inline player widths.
  StarfieldLayer("shared-space-stars") {
    density = const(8500f)
    color = const(Color(0xFFF5F8FF))
    opacity = const(opacityScale)
    size = const(2.6.dp)
    sizeVariation = const(0.72f)
    brightnessVariation = const(0.75f)
    twinkle = const(0f)
  }
  StarfieldLayer("shared-space-milky-way") {
    distribution = const(StarfieldDistribution.Band)
    bandPole = Position(longitude = -68.0, latitude = 28.0)
    bandWidth = const(18f)
    density = const(14000f)
    color = const(Color(0xFFDCEBFF))
    opacity = const(0.92f * opacityScale)
    size = const(2.1.dp)
    sizeVariation = const(0.75f)
    brightnessVariation = const(0.80f)
    seed = const(42f)
  }
}

@Composable
@MaplibreComposable
private fun SharedSpaceBackdrop() {
  BackdropLayer("shared-space-backdrop") {
    color = const(Color(0xFF0A0B1E))
    gradient = const(BackdropGradient.Radial)
    gradientColor = const(Color(0xFF03030B))
    gradientStops = const(Offset(0.05f, 0.95f))
  }
}

// --- Route geometry & helpers ---

/** Bainbridge Island -> Seattle Colman Dock crossing, traced from OpenStreetMap (ODbL). */
private val BainbridgeToSeattleRoute =
  listOf(
    Position(longitude = -122.50951, latitude = 47.62214),
    Position(longitude = -122.50833, latitude = 47.62199),
    Position(longitude = -122.50700, latitude = 47.62174),
    Position(longitude = -122.50123, latitude = 47.62089),
    Position(longitude = -122.49904, latitude = 47.62034),
    Position(longitude = -122.49737, latitude = 47.61944),
    Position(longitude = -122.49591, latitude = 47.61765),
    Position(longitude = -122.49496, latitude = 47.61609),
    Position(longitude = -122.49340, latitude = 47.61316),
    Position(longitude = -122.49200, latitude = 47.61066),
    Position(longitude = -122.49082, latitude = 47.60945),
    Position(longitude = -122.48910, latitude = 47.60839),
    Position(longitude = -122.48640, latitude = 47.60768),
    Position(longitude = -122.48353, latitude = 47.60733),
    Position(longitude = -122.47185, latitude = 47.60687),
    Position(longitude = -122.43808, latitude = 47.60495),
    Position(longitude = -122.39216, latitude = 47.60333),
    Position(longitude = -122.36675, latitude = 47.60249),
    Position(longitude = -122.35677, latitude = 47.60275),
    Position(longitude = -122.34171, latitude = 47.60287),
    Position(longitude = -122.34120, latitude = 47.60285),
    Position(longitude = -122.34082, latitude = 47.60286),
    Position(longitude = -122.33984, latitude = 47.60290),
  )

/**
 * Simplified 37-point Schwarzsee -> Hirli -> Hörnlihütte trail (~3.1 km) from OpenStreetMap (ODbL).
 */
private val HornliwegOsmTrail =
  listOf(
    Position(longitude = 7.70983, latitude = 45.99118),
    Position(longitude = 7.70828, latitude = 45.99048),
    Position(longitude = 7.70706, latitude = 45.98989),
    Position(longitude = 7.70511, latitude = 45.98986),
    Position(longitude = 7.70453, latitude = 45.98989),
    Position(longitude = 7.70256, latitude = 45.98922),
    Position(longitude = 7.70164, latitude = 45.99005),
    Position(longitude = 7.70090, latitude = 45.98978),
    Position(longitude = 7.70032, latitude = 45.98946),
    Position(longitude = 7.69884, latitude = 45.98959),
    Position(longitude = 7.69503, latitude = 45.98838),
    Position(longitude = 7.69319, latitude = 45.98813),
    Position(longitude = 7.69335, latitude = 45.98832),
    Position(longitude = 7.69355, latitude = 45.98848),
    Position(longitude = 7.69236, latitude = 45.98853),
    Position(longitude = 7.69041, latitude = 45.98844),
    Position(longitude = 7.68661, latitude = 45.98674),
    Position(longitude = 7.68478, latitude = 45.98565),
    Position(longitude = 7.68283, latitude = 45.98462),
    Position(longitude = 7.68242, latitude = 45.98408),
    Position(longitude = 7.68203, latitude = 45.98368),
    Position(longitude = 7.68180, latitude = 45.98368),
    Position(longitude = 7.68156, latitude = 45.98358),
    Position(longitude = 7.68099, latitude = 45.98333),
    Position(longitude = 7.68022, latitude = 45.98310),
    Position(longitude = 7.67979, latitude = 45.98303),
    Position(longitude = 7.67963, latitude = 45.98293),
    Position(longitude = 7.67962, latitude = 45.98286),
    Position(longitude = 7.67957, latitude = 45.98255),
    Position(longitude = 7.67929, latitude = 45.98242),
    Position(longitude = 7.67893, latitude = 45.98235),
    Position(longitude = 7.67849, latitude = 45.98228),
    Position(longitude = 7.67819, latitude = 45.98246),
    Position(longitude = 7.67768, latitude = 45.98214),
    Position(longitude = 7.67750, latitude = 45.98231),
    Position(longitude = 7.67731, latitude = 45.98226),
    Position(longitude = 7.67704, latitude = 45.98209),
  )

private data class RouteSample(
  val position: Position,
  val bearing: Bearing,
  val bearingDegrees: Double,
  val completed: List<Position>,
  val remaining: List<Position>,
)

private fun sampleRoute(
  route: List<Position>,
  segmentLengths: List<Double>,
  distance: Double,
): RouteSample {
  var rem = distance.coerceIn(0.0, segmentLengths.sum())
  var segIndex = segmentLengths.lastIndex
  var frac = 1.0
  for ((i, len) in segmentLengths.withIndex()) {
    if (rem <= len) {
      segIndex = i
      frac = if (len == 0.0) 0.0 else rem / len
      break
    }
    rem -= len
  }
  val a = route[segIndex]
  val b = route[segIndex + 1]
  val pos =
    Position(
      longitude = a.longitude + (b.longitude - a.longitude) * frac,
      latitude = a.latitude + (b.latitude - a.latitude) * frac,
    )
  val dx = (b.longitude - a.longitude) * cos((a.latitude + b.latitude) / 2.0 * (PI / 180.0))
  val dy = b.latitude - a.latitude
  val bearingDeg = ((atan2(dx, dy) * 180.0 / PI) + 360.0) % 360.0
  val completed = buildList {
    for (i in 0..segIndex) add(route[i])
    add(pos)
  }
  val remaining = buildList {
    add(pos)
    for (i in (segIndex + 1)..route.lastIndex) add(route[i])
  }
  return RouteSample(pos, Bearing.North + bearingDeg.degrees, bearingDeg, completed, remaining)
}

private fun approximateDistanceMeters(a: Position, b: Position): Double {
  val metersPerDegree = 111_320.0
  val dLat = (b.latitude - a.latitude) * metersPerDegree
  val dLon =
    (b.longitude - a.longitude) * metersPerDegree * cos((a.latitude + b.latitude) / 2 * (PI / 180))
  return sqrt(dLat * dLat + dLon * dLon)
}

/** Resolves the demo app's WSF ferry `.glb` to a `file://` URI that `GltfLayer` can load. */
private fun resolveWsfFerryGlbUri(): String {
  val candidates =
    listOf(
      Path.of("demo-app/common/src/commonMain/composeResources/files/wsf-ferry.glb"),
      Path.of("../../demo-app/common/src/commonMain/composeResources/files/wsf-ferry.glb"),
    )
  candidates
    .firstOrNull { it.exists() }
    ?.let {
      return it.toAbsolutePath().normalize().toUri().toString()
    }
  val stream =
    checkNotNull(object {}.javaClass.getResourceAsStream("/wsf-ferry.glb")) {
      "wsf-ferry.glb resource not found"
    }
  val tempFile = Files.createTempFile("wsf-ferry-", ".glb").apply { toFile().deleteOnExit() }
  stream.use { Files.copy(it, tempFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
  return tempFile.toAbsolutePath().normalize().toUri().toString()
}

// --- Style JSON customization & network fetchers ---

private val SharedHttpClient: HttpClient by lazy {
  HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
}

private val RawStyleCache = ConcurrentHashMap<String, String>()

internal suspend fun loadFilteredStyle(
  url: String,
  dropIds: Set<String> = emptySet(),
  dropAllSymbols: Boolean = false,
  waterColorHex: String? = null,
): BaseStyle.Json =
  withContext(Dispatchers.IO) {
    val raw = RawStyleCache.computeIfAbsent(url) { fetchTextSync(it) }
    val root = Json.parseToJsonElement(raw).jsonObject
    val layers =
      root["layers"]?.jsonArray?.mapNotNull { elem ->
        val obj = elem.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull
        val type = obj["type"]?.jsonPrimitive?.contentOrNull
        if (dropAllSymbols && type == "symbol") return@mapNotNull null
        if (id != null && id in dropIds) return@mapNotNull null
        if (waterColorHex != null && (id == "water" || id == "waterway")) {
          val paint = obj["paint"]?.jsonObject ?: JsonObject(emptyMap())
          val paintKey = if (type == "line") "line-color" else "fill-color"
          val newPaint = JsonObject(paint + (paintKey to JsonPrimitive(waterColorHex)))
          JsonObject(obj + ("paint" to newPaint))
        } else {
          obj
        }
      } ?: emptyList()
    BaseStyle.Json(JsonObject(root + ("layers" to JsonArray(layers))).toString())
  }

private fun fetchTextSync(url: String): String {
  val response =
    SharedHttpClient.send(
      HttpRequest.newBuilder(URI.create(url)).GET().build(),
      HttpResponse.BodyHandlers.ofString(),
    )
  check(response.statusCode() in 200..299) { "HTTP ${response.statusCode()} for $url" }
  return response.body()
}

// --- Open Landmarks fetcher ---

private data class LoadedLandmarks(
  val models: FeatureCollection<Point, JsonObject>,
  val clips: FeatureCollection<Geometry, JsonObject>,
)

private suspend fun fetchOpenLandmarks(): LoadedLandmarks =
  withContext(Dispatchers.IO) {
    fun getJson(url: String): JsonObject = Json.parseToJsonElement(fetchTextSync(url)).jsonObject
    fun resolve(path: String): String =
      when {
        path.startsWith("http://") || path.startsWith("https://") -> path
        path.startsWith("/") -> "$OpenLandmarksOrigin$path"
        else -> "$OpenLandmarksOrigin/$path"
      }

    val pointer = getJson("$OpenLandmarksOrigin/api/v1/latest.json")
    val cataloguePath =
      pointer["catalogue"]?.jsonPrimitive?.contentOrNull?.takeIf {
        pointer["release"]?.jsonPrimitive?.contentOrNull != null
      } ?: error("Open Landmarks latest channel has no published release")
    val catalogue = getJson(resolve(cataloguePath))
    val assetsPath =
      catalogue["assets"]?.jsonPrimitive?.contentOrNull
        ?: error("Open Landmarks catalogue missing assets URL")
    val assets = getJson(resolve(assetsPath))["assets"]?.jsonArray.orEmpty()

    val models = mutableListOf<Feature<Point, JsonObject>>()
    val clips = mutableListOf<Feature<Geometry, JsonObject>>()
    for (element in assets) {
      val raw = element as? JsonObject ?: continue
      val id = raw["id"]?.jsonPrimitive?.contentOrNull ?: continue
      val anchor = raw["anchor"] as? JsonArray ?: continue
      val lon = anchor.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: continue
      val lat = anchor.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue
      if (!lon.isFinite() || !lat.isFinite()) continue
      val lods = raw["lods"] as? JsonObject ?: continue
      val lowUrl =
        (lods["low"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull ?: continue
      val detailUrl =
        (lods["detail"] as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull ?: continue
      models +=
        Feature(
          geometry = Point(Position(longitude = lon, latitude = lat)),
          properties =
            buildJsonObject {
              put("id", id)
              put("low_url", resolve(lowUrl))
              put("detail_url", resolve(detailUrl))
            },
        )
      val bridgeFootprint =
        (raw["bridgeReplacement"] as? JsonObject)?.get("buildingFootprint") as? JsonObject
      val footprintJson = bridgeFootprint ?: raw["replacementFootprint"] as? JsonObject
      val polygons = footprintJson?.let(::cleanFootprintPolygons).orEmpty()
      if (polygons.isNotEmpty()) {
        val geometry: Geometry =
          if (polygons.size == 1) Polygon(polygons[0]) else MultiPolygon(polygons)
        clips +=
          Feature(
            geometry = geometry,
            properties = buildJsonObject { put("id", id) },
          )
      }
    }
    LoadedLandmarks(FeatureCollection(models), FeatureCollection(clips))
  }

private fun cleanFootprintPolygons(raw: JsonObject): List<List<List<Position>>> {
  val type = raw["type"]?.jsonPrimitive?.content ?: return emptyList()
  val coords = raw["coordinates"]?.jsonArray ?: return emptyList()
  val rawPolys: List<JsonArray> =
    when (type) {
      "Polygon" -> listOf(coords)
      "MultiPolygon" -> coords.mapNotNull { it as? JsonArray }
      else -> return emptyList()
    }
  return rawPolys.mapNotNull { poly ->
    val rings = poly.mapNotNull { it as? JsonArray }
    val exterior = rings.firstOrNull()?.let(::cleanRing) ?: return@mapNotNull null
    buildList {
      add(offsetRing(exterior, 1.5))
      for (holeRaw in rings.drop(1)) {
        cleanRing(holeRaw)?.let { add(offsetRing(it, -1.5)) }
      }
    }
  }
}

private fun cleanRing(ring: JsonArray): List<Position>? {
  val pts = ring.mapNotNull { elem ->
    val pair = elem as? JsonArray ?: return@mapNotNull null
    val lon = pair.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
    val lat = pair.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
    if (!lon.isFinite() || !lat.isFinite()) return@mapNotNull null
    Position(longitude = lon, latitude = lat)
  }
  if (pts.size < 3) return null
  val closed = if (pts.first() == pts.last()) pts else pts + listOf(pts.first())
  return closed.takeIf { it.size >= 4 }
}

private fun offsetRing(ring: List<Position>, marginMeters: Double): List<Position> {
  if (marginMeters == 0.0 || ring.size < 4) return ring
  val open = mutableListOf<Position>()
  for (p in ring.dropLast(1)) {
    if (open.lastOrNull() != p) open += p
  }
  if (open.size < 3) return ring

  val refLon = open.sumOf { it.longitude } / open.size
  val refLat = open.sumOf { it.latitude } / open.size
  val mPerLat = 111_320.0
  val mPerLon = (111_320.0 * cos(refLat * PI / 180.0)).coerceAtLeast(1.0)
  val pts = open.map { p -> (p.longitude - refLon) * mPerLon to (p.latitude - refLat) * mPerLat }
  val n = pts.size
  var area2 = 0.0
  for (i in 0 until n) {
    val a = pts[i]
    val b = pts[(i + 1) % n]
    area2 += a.first * b.second - b.first * a.second
  }
  if (abs(area2) < 1e-6) return ring
  val sign = if (area2 > 0.0) 1.0 else -1.0

  fun edgeNormal(a: Pair<Double, Double>, b: Pair<Double, Double>): Pair<Double, Double>? {
    val dx = b.first - a.first
    val dy = b.second - a.second
    val len = hypot(dx, dy)
    if (len < 1e-6) return null
    return (sign * dy / len) to (-sign * dx / len)
  }

  val shifted = ArrayList<Position>(n + 1)
  for (i in 0 until n) {
    val n0 = edgeNormal(pts[(i + n - 1) % n], pts[i])
    val n1 = edgeNormal(pts[i], pts[(i + 1) % n])
    val offset =
      when {
        n0 != null && n1 != null -> {
          val bx = n0.first + n1.first
          val by = n0.second + n1.second
          val blen = hypot(bx, by)
          if (blen < 1e-6) (n0.first * marginMeters) to (n0.second * marginMeters)
          else {
            val ux = bx / blen
            val uy = by / blen
            val cosHalf = (ux * n0.first + uy * n0.second).coerceAtLeast(0.5)
            val scale = marginMeters / cosHalf
            (ux * scale) to (uy * scale)
          }
        }
        n0 != null -> (n0.first * marginMeters) to (n0.second * marginMeters)
        n1 != null -> (n1.first * marginMeters) to (n1.second * marginMeters)
        else -> 0.0 to 0.0
      }
    shifted +=
      Position(
        longitude = refLon + (pts[i].first + offset.first) / mPerLon,
        latitude = refLat + (pts[i].second + offset.second) / mPerLat,
      )
  }
  shifted += shifted.first()
  return shifted
}
