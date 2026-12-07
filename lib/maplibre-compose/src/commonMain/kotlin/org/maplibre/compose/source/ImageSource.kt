package org.maplibre.compose.source

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.source.internal.attributionHtmlOrEmpty
import org.maplibre.compose.source.internal.styleSpecTypeOrNull
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.spatialk.geojson.Position

/** A map data source of an image placed at a given position. */
public class ImageSource : RasterSource {

  private val content: Content

  /** Create an ImageSource from coordinates and a prepared image. */
  public constructor(id: String, position: PositionQuad, image: PreparedImage) : super(id) {
    content = Declared(position, url = "", image = image)
  }

  /** Create an ImageSource from coordinates and an image URI. */
  public constructor(id: String, position: PositionQuad, uri: String) : super(id) {
    content = Declared(position, url = uri, image = null)
  }

  internal constructor(id: String, definition: JsonObject) : super(id) {
    content = FromStyle(definition)
  }

  /**
   * Adds the source with its pixels when it has them; source JSON can only name a URL, so a
   * pixel-backed source added from [toJson] would be added empty.
   */
  override fun definition(): SourceDefinition =
    when (val content = content) {
      is Declared ->
        SourceDefinition.Image(
          id,
          url = content.url.takeIf { content.image == null },
          coordinates = content.bounds.toCorners(),
          image = content.image,
        )
      is FromStyle -> super.definition()
    }

  /** The URL form of this source; a pixel-backed source reports an empty `url` here. */
  override fun toJson(): JsonObject =
    when (val content = content) {
      is Declared -> imageSourceJson(content.url, content.bounds.toCorners())
      is FromStyle -> content.json
    }

  override val styleSpecType: String?
    get() =
      when (val content = content) {
        is Declared -> "image"
        is FromStyle -> content.json.styleSpecTypeOrNull()
      }

  override val declaredAttributionHtml: String
    get() =
      when (val content = content) {
        is Declared -> ""
        is FromStyle -> content.json.attributionHtmlOrEmpty()
      }

  private sealed interface Content

  /** @param image The pixels this source draws, or null when [url] names them. */
  private class Declared(val bounds: PositionQuad, val url: String, val image: PreparedImage?) :
    Content

  /** What MapLibre reports about a base-style source; the composition never rebuilds it. */
  private class FromStyle(val json: JsonObject) : Content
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
