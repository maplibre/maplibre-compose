package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.internal.redactUrl

/**
 * A MapLibre style document for the map to load, given by [Uri] or inline as [Json].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface BaseStyle {

  /**
   * A style document that the map loads from [uri].
   *
   * @property uri MapLibre fetches `http:` and `https:` URIs over the network and reads other URIs,
   *   such as `file:` URIs and the URIs that Compose Multiplatform's `Res.getUri` returns, as
   *   packaged resources (or fetches them in the browser). A runtime's
   *   [MapRequestInterceptor][org.maplibre.compose.network.MapRequestInterceptor] and
   *   [MapResourceProvider][org.maplibre.compose.network.MapResourceProvider] apply to this request
   *   as to any other.
   *
   * [toString] shortens [uri] to its scheme and host, because the rest can hold an access token.
   */
  @Immutable
  public data class Uri(public val uri: String) : BaseStyle {
    override fun toString(): String = formatToString("Uri", "uri" to redactUrl(uri))
  }

  /**
   * A style document given as JSON text, a [JsonObject], or a JSON builder.
   *
   * [toString] shows the length of [json] instead of the text, which can be long and can hold
   * source URLs with access tokens.
   */
  @Immutable
  public data class Json(public val json: String) : BaseStyle {

    /** Creates a style from a serialized [JsonObject]. */
    public constructor(json: JsonObject) : this(json.toString())

    /** Creates a style by building a [JsonObject] with [builderAction]. */
    public constructor(
      builderAction: JsonObjectBuilder.() -> Unit,
    ) : this(buildJsonObject(builderAction))

    override fun toString(): String = formatToString("Json", "length" to json.length)
  }

  public companion object {
    public val Demo: Uri = Uri("https://demotiles.maplibre.org/style.json")
    public val Empty: Json = Json {
      put("version", 8)
      put("name", "MapLibre Compose")
      putJsonObject("metadata") {}
      putJsonObject("sources") {}
      putJsonArray("layers") {}
    }
  }
}

/** Keeps [BaseStyle] open: callers' `when` needs an `else` branch. The library never creates it. */
internal data object UnspecifiedBaseStyle : BaseStyle
