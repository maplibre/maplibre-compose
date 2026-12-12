package org.maplibre.compose.network.internal

import org.maplibre.compose.internal.redactUrl
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapRequestTransform
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.MapResourceRequest

/** Construction-time interceptor and provider for one [org.maplibre.compose.map.MapRuntime]. */
internal class MapResourceConfig(
  val interceptor: MapRequestInterceptor? = null,
  val provider: MapResourceProvider? = null,
)

/**
 * The transform for [request], or null when there is no interceptor, it leaves [request] unchanged,
 * or it throws a non-fatal exception. The exception is logged as a warning.
 */
internal fun MapRequestInterceptor?.interceptOrNull(
  request: MapResourceRequest,
): MapRequestTransform? =
  try {
    this?.intercept(request)
  } catch (error: Exception) {
    MapLog.w(error) { "The request interceptor failed to transform ${redactUrl(request.url)}" }
    null
  }

/** The URL to fetch for [request], keeping [MapResourceRequest.url] on null or blank rewrites. */
internal fun MapRequestInterceptor?.rewrittenUrl(request: MapResourceRequest): String =
  interceptOrNull(request)?.url?.takeIf { it.isNotBlank() } ?: request.url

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
