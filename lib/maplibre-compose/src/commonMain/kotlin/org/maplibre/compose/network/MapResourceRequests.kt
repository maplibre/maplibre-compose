package org.maplibre.compose.network

import androidx.compose.runtime.Immutable
import kotlin.jvm.JvmInline
import kotlin.time.Instant
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyMutableCollection
import kotlinx.library.watchdog.IntentionallyOpen
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.internal.redactUrl

/**
 * The kind of resource MapLibre is about to fetch.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 *
 * @property value The engine's name for the kind, such as `SpriteJSON`. MapLibre reports a kind as
 *   a number, so a kind that has no name here holds that number as decimal text, such as `8`.
 */
@Immutable
@JvmInline
public value class MapResourceKind internal constructor(public val value: String) {
  public companion object {
    public val Style: MapResourceKind = MapResourceKind("Style")
    public val Source: MapResourceKind = MapResourceKind("Source")
    public val Tile: MapResourceKind = MapResourceKind("Tile")
    public val Glyphs: MapResourceKind = MapResourceKind("Glyphs")
    public val SpriteJson: MapResourceKind = MapResourceKind("SpriteJSON")
    public val SpriteImage: MapResourceKind = MapResourceKind("SpriteImage")
    public val Image: MapResourceKind = MapResourceKind("Image")

    /** A resource that the engine requests without saying which kind it is. */
    public val Unknown: MapResourceKind = MapResourceKind("Unknown")
  }
}

/**
 * One resource MapLibre is about to fetch.
 *
 * [toString] shortens [url] to its scheme and host, because the rest can hold an access token or a
 * tile's position.
 *
 * @property url The URL after the engine resolves tile-server aliases.
 */
public data class MapResourceRequest
internal constructor(
  public val url: String,
  public val kind: MapResourceKind,
) {
  override fun toString(): String =
    formatToString("MapResourceRequest", "url" to redactUrl(url), "kind" to kind)
}

/**
 * Rewrites the URL of a resource request, or adds HTTP headers to it. Override either function.
 *
 * On desktop and mobile, both functions run on background threads, and calls for different requests
 * can run at the same time. In the browser, [rewriteUrl] runs on the page's main thread, one call
 * at a time; dynamic per-request [headers] callbacks are not invoked in the browser (use
 * [MapRequestRules] to attach HTTP headers across all platforms).
 *
 * Callbacks must return quickly, be safe to call concurrently, and call no map API. They may be
 * called repeatedly; return the same result while the request and application state are unchanged.
 * Read changing credentials from a thread-safe store.
 *
 * If a function throws an exception, the library logs a warning and the request continues: with its
 * original URL when [rewriteUrl] throws, or with no added headers when [headers] throws.
 *
 * Use [MapRequestRules] to add fixed query parameters or headers without code that runs for each
 * request, and [MapResourceProvider] to supply resource data directly.
 */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Callback interface implemented by callers to rewrite requests or add headers.",
)
public interface MapRequestInterceptor {
  /**
   * Returns the URL to fetch instead of [MapResourceRequest.url].
   *
   * The [MapResourceProvider] loads a rewrite that it accepts. Otherwise the engine HTTP client
   * fetches an HTTP or HTTPS URL, including a rewrite of a custom-scheme URL. On desktop and
   * mobile, MapLibre also reads a `file:` URL as a local or packaged resource; in the browser,
   * rewritten URLs must be fetchable by the page.
   *
   * @return the URL to fetch. A null or blank result keeps [MapResourceRequest.url].
   */
  public fun rewriteUrl(request: MapResourceRequest): String? = null

  /**
   * Returns the HTTP headers for a request that the engine HTTP client fetches.
   *
   * @param request Its [MapResourceRequest.url] is the URL after [rewriteUrl].
   */
  public fun headers(request: MapResourceRequest): Map<String, String> = emptyMap()
}

/**
 * Returns an interceptor that calls [rewriteUrl] and [headers].
 *
 * [rewriteUrl] and [headers] run on the same threads as the [MapRequestInterceptor] functions with
 * the same names, and the library handles their exceptions the same way.
 */
public fun MapRequestInterceptor(
  rewriteUrl: (MapResourceRequest) -> String? = { null },
  headers: (MapResourceRequest) -> Map<String, String> = { emptyMap() },
): MapRequestInterceptor =
  object : MapRequestInterceptor {
    override fun rewriteUrl(request: MapResourceRequest): String? = rewriteUrl(request)

    override fun headers(request: MapResourceRequest): Map<String, String> = headers(request)
  }

/**
 * One resource that a [MapResourceProvider] loads.
 *
 * The prior fields are the validators and the body of the cached copy. A provider uses them to
 * revalidate.
 *
 * [toString] shows [kind] and shortens [url] to its scheme and host, because the rest can hold an
 * access token or a tile's position.
 *
 * @property url The URL after the engine resolves tile-server aliases and [MapRequestInterceptor]
 *   rewrites it.
 * @property requestedUrl The URL in the style.
 */
public class MapResourceLoadRequest
internal constructor(
  public val url: String,
  public val kind: MapResourceKind,
  public val requestedUrl: String = url,
  public val loadingMethod: LoadingMethod = LoadingMethod.All,
  public val priority: Priority = Priority.Regular,
  public val usage: Usage = Usage.Online,
  public val storagePolicy: StoragePolicy = StoragePolicy.Permanent,
  /** The inclusive byte range to load, or null for the whole resource. */
  public val range: LongRange? = null,
  public val priorEtag: String? = null,
  public val priorModified: Instant? = null,
  public val priorExpires: Instant? = null,
  /** The cached body, or null when the cache has no body for this resource. */
  @IntentionallyMutableCollection(
    reason = ExemptionReason.API_DESIGN,
    description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
  )
  public val priorData: ByteArray? = null,
) {
  /**
   * Limits the load to the cache or to the network. [All] allows both.
   *
   * Values may be added in minor releases; use an `else` branch when matching.
   *
   * @property value MapLibre's name for the method, such as `CacheOnly`. A method that has no name
   *   here holds the number that MapLibre reports, as decimal text.
   */
  @Immutable
  @JvmInline
  public value class LoadingMethod internal constructor(public val value: String) {
    public companion object {
      public val All: LoadingMethod = LoadingMethod("All")
      public val CacheOnly: LoadingMethod = LoadingMethod("CacheOnly")
      public val NetworkOnly: LoadingMethod = LoadingMethod("NetworkOnly")
    }
  }

  /**
   * The priority of the load.
   *
   * Values may be added in minor releases; use an `else` branch when matching.
   *
   * @property value MapLibre's name for the priority, such as `Low`. A priority that has no name
   *   here holds the number that MapLibre reports, as decimal text.
   */
  @Immutable
  @JvmInline
  public value class Priority internal constructor(public val value: String) {
    public companion object {
      public val Regular: Priority = Priority("Regular")
      public val Low: Priority = Priority("Low")
    }
  }

  /**
   * The consumer of the resource: a map, or an offline pack download.
   *
   * Values may be added in minor releases; use an `else` branch when matching.
   *
   * @property value MapLibre's name for the usage, such as `Offline`. A usage that has no name here
   *   holds the number that MapLibre reports, as decimal text.
   */
  @Immutable
  @JvmInline
  public value class Usage internal constructor(public val value: String) {
    public companion object {
      public val Online: Usage = Usage("Online")
      public val Offline: Usage = Usage("Offline")
    }
  }

  /**
   * The cache retention policy for the resource.
   *
   * Values may be added in minor releases; use an `else` branch when matching.
   *
   * @property value MapLibre's name for the policy, such as `Volatile`. A policy that has no name
   *   here holds the number that MapLibre reports, as decimal text.
   */
  @Immutable
  @JvmInline
  public value class StoragePolicy internal constructor(public val value: String) {
    public companion object {
      public val Permanent: StoragePolicy = StoragePolicy("Permanent")
      public val Volatile: StoragePolicy = StoragePolicy("Volatile")
    }
  }

  override fun toString(): String =
    formatToString("MapResourceLoadRequest", "url" to redactUrl(url), "kind" to kind)
}

/**
 * The cause of a failed resource load. Most reasons correspond to an HTTP status.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 *
 * @property value MapLibre's name for the reason, such as `NotFound`. MapLibre reports a reason as
 *   a number, so a reason that has no name here holds that number as decimal text, such as `6`.
 */
@Immutable
@JvmInline
public value class MapResourceError internal constructor(public val value: String) {
  public companion object {
    /** A 404. */
    public val NotFound: MapResourceError = MapResourceError("NotFound")

    /** A 5xx. */
    public val Server: MapResourceError = MapResourceError("Server")

    /** A transport failure. */
    public val Connection: MapResourceError = MapResourceError("Connection")

    /** A 429. */
    public val RateLimit: MapResourceError = MapResourceError("RateLimit")

    /** A failure that matches no other reason. */
    public val Other: MapResourceError = MapResourceError("Other")
  }
}

/**
 * The result of [MapResourceProvider.load].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 *
 * Each case corresponds to one HTTP response, and the engine handles the case as it handles that
 * response. [modified] and [expires] are cache metadata that every case can include.
 */
public sealed interface MapResourceLoad {
  public val modified: Instant?
  public val expires: Instant?

  /**
   * A 200: the body of the resource.
   *
   * [etag] and [mustRevalidate] are validators for the ambient cache.
   */
  public class Bytes(
    @IntentionallyMutableCollection(
      reason = ExemptionReason.API_DESIGN,
      description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
    )
    public val bytes: ByteArray,
    public val etag: String? = null,
    public val mustRevalidate: Boolean = false,
    override val modified: Instant? = null,
    override val expires: Instant? = null,
  ) : MapResourceLoad {
    override fun toString(): String =
      formatToString(
        "MapResourceLoad.Bytes",
        "size" to bytes.size,
        "etag" to etag,
        "mustRevalidate" to mustRevalidate,
        "modified" to modified,
        "expires" to expires,
      )
  }

  /**
   * A 204: the resource exists and is empty.
   *
   * Return this for a tile outside the data set. The engine renders an empty tile and reports no
   * error.
   */
  public class NoContent(
    override val modified: Instant? = null,
    override val expires: Instant? = null,
  ) : MapResourceLoad {
    override fun toString(): String =
      formatToString("MapResourceLoad.NoContent", "modified" to modified, "expires" to expires)
  }

  /**
   * A 304: the cached body in the request is current.
   *
   * Valid only when the request has a [MapResourceLoadRequest.priorEtag] or a
   * [MapResourceLoadRequest.priorModified].
   */
  public class NotModified(
    override val modified: Instant? = null,
    override val expires: Instant? = null,
  ) : MapResourceLoad {
    override fun toString(): String =
      formatToString("MapResourceLoad.NotModified", "modified" to modified, "expires" to expires)
  }

  /**
   * A failed load.
   *
   * MapLibre reports no error for a [MapResourceError.NotFound] tile and draws no data for it.
   * Return [NoContent] for a tile outside the data set.
   *
   * @property reason The HTTP status that the engine handles.
   */
  public class Failed(
    public val reason: MapResourceError,
    public val message: String,
    public val retryAfter: Instant? = null,
    override val modified: Instant? = null,
    override val expires: Instant? = null,
  ) : MapResourceLoad {
    override fun toString(): String =
      formatToString(
        "MapResourceLoad.Failed",
        "reason" to reason,
        "message" to message,
        "retryAfter" to retryAfter,
        "modified" to modified,
        "expires" to expires,
      )
  }
}

/**
 * Loads resources for the requests that the application accepts.
 *
 * A true [accepts] result replaces the engine HTTP client for that request. On desktop and mobile,
 * MapLibre stores the result in its ambient cache and, after the cached entry expires, requests the
 * resource again with the prior validators set on the request. The browser does not maintain an
 * ambient cache.
 */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Callback interface implemented by callers to supply custom map resources.",
)
public interface MapResourceProvider {
  /**
   * Returns whether this provider loads [request]. Return true only for requests that [load]
   * handles.
   *
   * This function runs on the same threads as [MapRequestInterceptor.rewriteUrl]. It must return
   * quickly, be safe to call concurrently, and call no map API.
   *
   * If it throws an exception, the library logs a warning and treats the result as false: the
   * request loads as if this provider had not accepted it.
   *
   * @param request Its [MapResourceRequest.url] is the URL after
   *   [MapRequestInterceptor.rewriteUrl].
   */
  public fun accepts(request: MapResourceRequest): Boolean

  /**
   * Loads the resource for a request that [accepts] returned true for.
   *
   * On Android, iOS, and desktop, calls run on background threads where blocking work, such as
   * reading a file or a database, is safe, and calls for different requests can run at the same
   * time. In the browser, calls run on the page's main thread and overlap only where they suspend.
   *
   * The library cancels a call when the engine no longer needs the resource or the map runtime
   * closes. Any other exception, including a cancellation that the provider causes itself, such as
   * its own timeout, fails the request the same way as a [MapResourceLoad.Failed] with reason
   * [MapResourceError.Other].
   */
  public suspend fun load(request: MapResourceLoadRequest): MapResourceLoad
}

/**
 * Returns a provider that calls [accepts] and [load].
 *
 * [accepts] and [load] run on the same threads as the [MapResourceProvider] functions with the same
 * names, and the library handles their exceptions the same way.
 */
public fun MapResourceProvider(
  accepts: (MapResourceRequest) -> Boolean,
  load: suspend (MapResourceLoadRequest) -> MapResourceLoad,
): MapResourceProvider =
  object : MapResourceProvider {
    override fun accepts(request: MapResourceRequest): Boolean = accepts(request)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = load(request)
  }

/**
 * Returns a provider that serves URLs whose scheme is [scheme].
 *
 * @param scheme The scheme name without a trailing colon, such as `app`.
 * @param load Runs as [MapResourceProvider.load] does, and an exception from it fails the request
 *   the same way.
 */
public fun MapResourceProvider(
  scheme: String,
  @IntentionallyMutableCollection(
    reason = ExemptionReason.API_DESIGN,
    description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
  )
  load: suspend (MapResourceLoadRequest) -> ByteArray,
): MapResourceProvider {
  val prefix = "${scheme.trimEnd(':')}:"
  return MapResourceProvider(
    accepts = { request -> request.url.startsWith(prefix, ignoreCase = true) },
    load = { request -> MapResourceLoad.Bytes(load(request)) },
  )
}
