package org.maplibre.compose.demoapp.demos.landmarks

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.MultiPolygon
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position

internal const val OpenLandmarksOrigin = "https://open-landmarks.benmaps.fr"
internal const val DefaultLandmarkAttribution = "Open Landmarks; © OpenStreetMap contributors"

// Outward buffer applied to clip footprints so z14 vector-tile quantization differences along
// curved building outlines don't leave thin extrusion slivers behind.
private const val ClipMarginMeters = 1.5

internal enum class LandmarkChannel(val id: String, val label: String) {
  Latest("latest", "Approved"),
  Preview("preview", "Preview"),
}

internal data class LandmarkInfo(
  val id: String,
  val name: String,
  val city: String,
  val position: Position,
  val minZoom: Double,
  val detailZoom: Double,
  val heightMeters: Int,
  val approved: Boolean,
  val attribution: String,
)

internal data class LoadedLandmarkChannel(
  val attribution: String,
  val landmarks: List<LandmarkInfo>,
  val models: FeatureCollection<Point, JsonObject>,
  val clips: FeatureCollection<Geometry, JsonObject>,
)

@Serializable
private data class ReleasePointer(val release: String? = null, val catalogue: String? = null)

@Serializable private data class CatalogueResponse(val assets: String, val attribution: String = "")

@Serializable private data class AssetsResponse(val assets: List<RawAsset>)

@Serializable
private data class RawAsset(
  val id: String,
  val name: String,
  val anchor: List<Double>,
  @SerialName("minZoom") val minZoom: Double = 15.0,
  @SerialName("detailZoom") val detailZoom: Double = 17.0,
  val approved: Boolean = false,
  @SerialName("boundsBlenderM") val boundsBlenderM: List<List<Double>>? = null,
  val lods: RawLods,
  val attribution: String? = null,
  @SerialName("replacementFootprint") val replacementFootprint: JsonObject? = null,
  @SerialName("bridgeReplacement") val bridgeReplacement: RawBridgeReplacement? = null,
)

@Serializable private data class RawLods(val low: RawLod, val detail: RawLod)

@Serializable private data class RawLod(val url: String)

@Serializable
private data class RawBridgeReplacement(
  @SerialName("buildingFootprint") val buildingFootprint: JsonObject? = null,
)

private val apiJson = Json { ignoreUnknownKeys = true }

internal suspend fun fetchLandmarkChannel(channel: LandmarkChannel): LoadedLandmarkChannel =
  withContext(Dispatchers.Default) {
    HttpClient { expectSuccess = true }
      .use { client ->
        val pointerBody = client.get("$OpenLandmarksOrigin/api/v1/${channel.id}.json").bodyAsText()
        val pointer = apiJson.decodeFromString<ReleasePointer>(pointerBody)
        val cataloguePath =
          pointer.catalogue?.takeIf { pointer.release != null }
            ?: error("channel has no published release")

        val catalogueBody = client.get(resolveUrl(cataloguePath)).bodyAsText()
        val catalogue = apiJson.decodeFromString<CatalogueResponse>(catalogueBody)

        val assetsBody = client.get(resolveUrl(catalogue.assets)).bodyAsText()
        val assetsResponse = apiJson.decodeFromString<AssetsResponse>(assetsBody)
        parseLoadedChannel(assetsResponse.assets, catalogue.attribution)
      }
  }

private fun parseLoadedChannel(
  rawAssets: List<RawAsset>,
  catalogueAttribution: String,
): LoadedLandmarkChannel {
  val attribution = catalogueAttribution.ifBlank { DefaultLandmarkAttribution }
  val landmarks = mutableListOf<LandmarkInfo>()
  val modelFeatures = mutableListOf<Feature<Point, JsonObject>>()
  val clipFeatures = mutableListOf<Feature<Geometry, JsonObject>>()

  for (raw in rawAssets) {
    val lon = raw.anchor.getOrNull(0) ?: continue
    val lat = raw.anchor.getOrNull(1) ?: continue
    if (!lon.isFinite() || !lat.isFinite()) continue

    val heightMeters =
      raw.boundsBlenderM
        ?.takeIf { it.size >= 2 && it[0].size >= 3 && it[1].size >= 3 }
        ?.let { (it[1][2] - it[0][2]).coerceAtLeast(0.0).roundToInt() } ?: 0
    val city = classifyCity(lon, lat)
    val tier = if (raw.minZoom < 14.5) "major" else "standard"
    val credit = raw.attribution?.ifBlank { null } ?: attribution
    val position = Position(longitude = lon, latitude = lat)

    landmarks +=
      LandmarkInfo(
        id = raw.id,
        name = raw.name,
        city = city,
        position = position,
        minZoom = raw.minZoom,
        detailZoom = raw.detailZoom,
        heightMeters = heightMeters,
        approved = raw.approved,
        attribution = credit,
      )

    modelFeatures +=
      Feature(
        geometry = Point(position),
        properties =
          buildJsonObject {
            put("id", raw.id)
            put("name", raw.name)
            put("city", city)
            put("tier", tier)
            put("min_zoom", raw.minZoom)
            put("detail_zoom", raw.detailZoom)
            put("height_m", heightMeters)
            put("approved", raw.approved)
            put("low_url", resolveUrl(raw.lods.low.url))
            put("detail_url", resolveUrl(raw.lods.detail.url))
            put("attribution", credit)
          },
      )

    val footprintJson = raw.bridgeReplacement?.buildingFootprint ?: raw.replacementFootprint
    val footprints = footprintJson?.let(::cleanFootprintPolygons).orEmpty()
    if (footprints.isNotEmpty()) {
      val geometry: Geometry =
        if (footprints.size == 1) Polygon(footprints[0]) else MultiPolygon(footprints)
      clipFeatures +=
        Feature(
          geometry = geometry,
          properties =
            buildJsonObject {
              put("id", raw.id)
              put("tier", tier)
            },
        )
    }
  }

  return LoadedLandmarkChannel(
    attribution = attribution,
    landmarks = landmarks,
    models = FeatureCollection(modelFeatures),
    clips = FeatureCollection(clipFeatures),
  )
}

private fun resolveUrl(path: String): String =
  when {
    path.startsWith("http://") || path.startsWith("https://") -> path
    path.startsWith("/") -> "$OpenLandmarksOrigin$path"
    else -> "$OpenLandmarksOrigin/$path"
  }

private fun classifyCity(lon: Double, lat: Double): String =
  when {
    lon in -123.0..-122.0 && lat in 37.5..38.0 -> "San Francisco"
    lon in -0.5..0.3 && lat in 51.3..51.7 -> "London"
    lon in 2.0..2.6 && lat in 48.7..49.0 -> "Paris"
    else -> "Landmark"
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

  val out = mutableListOf<List<List<Position>>>()
  for (poly in rawPolys) {
    val rings = poly.mapNotNull { it as? JsonArray }
    val exterior = rings.firstOrNull()?.let(::cleanRing) ?: continue
    val cleaned = mutableListOf<List<Position>>()
    cleaned += offsetRing(exterior, ClipMarginMeters)
    for (holeRaw in rings.drop(1)) {
      val hole = cleanRing(holeRaw) ?: continue
      cleaned += offsetRing(hole, -ClipMarginMeters)
    }
    out += cleaned
  }
  return out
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
  val closed: List<Position> = if (pts.first() == pts.last()) pts else pts + listOf(pts.first())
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
    val prev = pts[(i + n - 1) % n]
    val curr = pts[i]
    val next = pts[(i + 1) % n]
    val n0 = edgeNormal(prev, curr)
    val n1 = edgeNormal(curr, next)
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
        longitude = refLon + (curr.first + offset.first) / mPerLon,
        latitude = refLat + (curr.second + offset.second) / mPerLat,
      )
  }
  shifted += shifted.first()
  return shifted
}
