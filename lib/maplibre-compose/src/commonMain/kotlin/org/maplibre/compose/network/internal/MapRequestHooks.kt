package org.maplibre.compose.network.internal

import org.maplibre.compose.network.MapResourceKind
import org.maplibre.compose.network.MapResourceRequest
import org.maplibre.nativeffi.HttpHeader
import org.maplibre.nativeffi.ResourceKind
import org.maplibre.nativeffi.ResourceTransform
import org.maplibre.nativeffi.ResourceTransformResponse
import org.maplibre.nativeffi.RuntimeHandle

/**
 * Installs the URL and header transform for the interceptor in [config].
 *
 * A single native resource transform handles both URL rewriting and HTTP headers on every platform.
 */
internal fun RuntimeHandle.installRequestInterceptor(config: MapResourceConfig) {
  if (config.interceptor == null) return
  discarding.setResourceTransform(
    ResourceTransform { kind, url, request ->
      request.use {
        val response = config.transformResponse(kind, url)
        it.complete(response)
      }
    },
  )
}

/** Computes the native transform response for one request, or null when unchanged. */
internal fun MapResourceConfig.transformResponse(
  kind: ResourceKind,
  url: String,
): ResourceTransformResponse? {
  val transform =
    interceptor.interceptOrNull(MapResourceRequest(url, kind.toCommon())) ?: return null
  val rewrittenUrl = transform.url?.takeIf { it.isNotBlank() && it != url }.orEmpty()
  val headers = transform.headers.map { (name, value) -> HttpHeader(name, value) }
  if (rewrittenUrl.isEmpty() && headers.isEmpty()) return null
  return ResourceTransformResponse(url = rewrittenUrl, headers = headers)
}

/** The kind with the same name, or the native number as decimal text. */
internal fun ResourceKind.toCommon(): MapResourceKind =
  when (this) {
    ResourceKind.UNKNOWN -> MapResourceKind.Unknown
    ResourceKind.STYLE -> MapResourceKind.Style
    ResourceKind.SOURCE -> MapResourceKind.Source
    ResourceKind.TILE -> MapResourceKind.Tile
    ResourceKind.GLYPHS -> MapResourceKind.Glyphs
    ResourceKind.SPRITE_JSON -> MapResourceKind.SpriteJson
    ResourceKind.SPRITE_IMAGE -> MapResourceKind.SpriteImage
    ResourceKind.IMAGE -> MapResourceKind.Image
    else -> MapResourceKind(rawValue.toString())
  }
