package org.maplibre.compose.network.internal

import org.maplibre.compose.internal.redactUrl
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.MapResourceRequest

/** Construction-time interceptor and provider for one [org.maplibre.compose.map.MapRuntime]. */
internal class MapResourceConfig(
  val interceptor: MapRequestInterceptor? = null,
  val provider: MapResourceProvider? = null,
)

/**
 * The URL to fetch for [request]. A null interceptor, a null or blank rewrite, and a non-fatal
 * exception all keep the incoming URL. The exception is logged as a warning.
 */
internal fun MapRequestInterceptor?.rewrittenUrl(
  request: MapResourceRequest,
): String {
  val rewrite =
    try {
      this?.rewriteUrl(request)
    } catch (error: Exception) {
      MapLog.w(error) {
        "The request interceptor failed to rewrite the URL of ${redactUrl(request.url)}"
      }
      null
    }
  return if (rewrite.isNullOrBlank()) request.url else rewrite
}

/**
 * The headers for [request]. A null interceptor and a non-fatal exception add no headers. The
 * exception is logged as a warning.
 */
internal fun MapRequestInterceptor?.headersOrNone(
  request: MapResourceRequest,
): Map<String, String> =
  try {
    this?.headers(request) ?: emptyMap()
  } catch (error: Exception) {
    MapLog.w(error) {
      "The request interceptor failed to supply headers for ${redactUrl(request.url)}"
    }
    emptyMap()
  }

/**
 * Returns false when [MapResourceProvider.accepts] throws, so an engine callback can still decide.
 * The exception is logged as a warning.
 */
internal fun MapResourceProvider.acceptsOrDeclines(
  request: MapResourceRequest,
): Boolean =
  try {
    accepts(request)
  } catch (error: Exception) {
    MapLog.w(error) { "The resource provider failed to classify ${redactUrl(request.url)}" }
    false
  }
