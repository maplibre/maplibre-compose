package org.maplibre.compose.source

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.spatialk.geojson.Position

/** A map data source of an image placed at a given position. */
public class ImageSource : RasterSource {

  /** Create an ImageSource from coordinates and a prepared image. */
  public constructor(
    id: String,
    position: PositionQuad,
    image: PreparedImage,
  ) : super(
    id,
    SourceDefinition.Image(id, url = null, coordinates = position.toCorners(), image = image),
  )

  /** Create an ImageSource from coordinates and an image URI. */
  public constructor(
    id: String,
    position: PositionQuad,
    uri: String,
  ) : super(
    id,
    SourceDefinition.Image(id, url = uri, coordinates = position.toCorners(), image = null),
  )

  internal constructor(
    id: String,
    definition: JsonObject,
  ) : super(id, SourceDefinition.Json(id, definition))
}

/**
 * The style-spec definition of an image source that loads [url].
 *
 * @param coordinates The four corners in MapLibre's order: top left, top right, bottom right,
 *   bottom left.
 */
internal fun imageSourceJson(url: String?, coordinates: List<Position>): JsonObject =
  buildJsonObject {
    put("type", "image")
    url?.let { put("url", it) }
    putJsonArray("coordinates") { coordinates.forEach { add(it.toCoordinateJson()) } }
  }

/** The order MapLibre expects: top left, top right, bottom right, bottom left. */
private fun PositionQuad.toCorners(): List<Position> =
  listOf(topLeft, topRight, bottomRight, bottomLeft)

private fun Position.toCoordinateJson(): JsonArray = buildJsonArray {
  add(longitude)
  add(latitude)
}

/**
 * Remember a new [ImageSource] from the given [uri].
 *
 * Recomposition publishes a new immutable source definition when [position] or [uri] changes.
 */
@Composable
public fun rememberImageSource(position: PositionQuad, uri: String): ImageSource =
  rememberUserSource {
    ImageSource(id = it, position = position, uri = uri)
  }

/**
 * Remember a new [ImageSource] from the given [image].
 *
 * Recomposition publishes a new immutable source definition when [position] or [image] changes.
 */
@Composable
public fun rememberImageSource(position: PositionQuad, image: PreparedImage): ImageSource =
  rememberUserSource {
    ImageSource(id = it, position = position, image = image)
  }
