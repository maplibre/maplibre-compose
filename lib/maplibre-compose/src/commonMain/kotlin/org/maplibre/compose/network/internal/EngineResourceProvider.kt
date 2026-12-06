package org.maplibre.compose.network.internal

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import org.maplibre.compose.internal.redactUrl
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.internal.withRedactedUrls
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.EngineBackgroundDispatcher
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceLoadRequest
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.MapResourceRequest
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.ResourceErrorReason
import org.maplibre.nativeffi.ResourceLoadingMethod
import org.maplibre.nativeffi.ResourcePriority
import org.maplibre.nativeffi.ResourceRequestCancelHandler
import org.maplibre.nativeffi.ResourceRequestHandle
import org.maplibre.nativeffi.ResourceRequestInfo
import org.maplibre.nativeffi.ResourceResponse
import org.maplibre.nativeffi.ResourceResponseStatus
import org.maplibre.nativeffi.ResourceStoragePolicy
import org.maplibre.nativeffi.ResourceUsage
import org.maplibre.nativeffi.Status

/**
 * URI schemes MapLibre's own loader handles; everything else is ours. Its network stack rejects a
 * non-HTTP URI with `invalid authority`.
 */
private val NetworkSchemes = setOf("http", "https")

internal typealias EngineResourceProviderFactory =
  (config: MapResourceConfig) -> EngineResourceProvider

/**
 * Routes each request by its rewritten URL. Requests that the application provider accepts use that
 * provider. HTTP and HTTPS requests use MapLibre's loader. Remaining URLs use the packaged-resource
 * reader.
 *
 * Installed with the runtime. Provider-owned [ResourceRequestHandle] instances remain valid
 * independently of runtime teardown, so accepted reads can safely finish after [close].
 */
@OptIn(ExperimentalAtomicApi::class)
internal class EngineResourceProvider(
  private val config: MapResourceConfig = MapResourceConfig(),
  /** Turns a URL into a response. Test seam: a fake can hold a read open mid-shutdown. */
  private val read: suspend (url: String, requestedUrl: String) -> ResourceResponse =
    { url, requestedUrl ->
      readResource(url, requestedUrl)
    },
  /** Test seam: a cancelled scope reproduces a close that races [takeUser]. */
  userCoroutineScope: CoroutineScope? = null,
) : AutoCloseable {

  private val accepting = AtomicBoolean(true)
  private val userJob = SupervisorJob(userCoroutineScope?.coroutineContext?.get(Job))

  /**
   * Application [MapResourceProvider] loads, on the background dispatcher because they may block.
   */
  private val userScope =
    if (userCoroutineScope != null) {
      CoroutineScope(userCoroutineScope.coroutineContext + userJob)
    } else {
      CoroutineScope(
        userJob + EngineBackgroundDispatcher + CoroutineName("maplibre-compose-resource-provider"),
      )
    }

  /**
   * Packaged-resource reads. Never cancelled, so a read taken before [close] still answers; the
   * background dispatcher is shared, so there is nothing to shut down.
   */
  private val readScope =
    CoroutineScope(
      SupervisorJob() +
        EngineBackgroundDispatcher +
        CoroutineName("maplibre-compose-resource-reader"),
    )

  /** The runtime's resource provider callback. Runs on MapLibre's network threads. */
  fun handle(
    request: ResourceRequestInfo,
    handle: ResourceRequestHandle,
  ) {
    when (val route = config.resourceRoute(request)) {
      is ResourceRoute.Load -> {
        takeUser(FfiResourceRequest(handle), route.request, route.provider)
      }
      ResourceRoute.Fetch -> answerUnlessCancelled(handle::passThrough)
      is ResourceRoute.Read -> {
        take(FfiResourceRequest(handle), route.url, request.requestedUrl.ifEmpty { route.url })
      }
    }
  }

  internal fun takeUser(
    request: TakenResourceRequest,
    load: MapResourceLoadRequest,
    provider: MapResourceProvider,
  ) {
    val url = load.url
    val requestedUrl = load.requestedUrl
    if (!accepting.load()) {
      refuse(request, url, requestedUrl)
      return
    }
    var started = false
    userScope.launch(start = CoroutineStart.UNDISPATCHED) {
      started = true
      serveUser(request, provider, load)
    }
    if (!started) refuse(request, url, requestedUrl)
  }

  private suspend fun serveUser(
    request: TakenResourceRequest,
    provider: MapResourceProvider,
    load: MapResourceLoadRequest,
  ) {
    val url = load.url
    val requestedUrl = load.requestedUrl
    answer(request, url) { open ->
      try {
        loadWhileRequestOpen(open, provider, load)
      } catch (error: CancellationException) {
        if (open.isCancelled()) null
        else failure(url, requestedUrl, ResourceErrorReason.OTHER, "was cancelled", error)
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        failure(url, requestedUrl, ResourceErrorReason.OTHER, "failed to load", error)
      }
    }
  }

  /** Queues [request] for the reader, or refuses it if this provider is shutting down. */
  fun take(request: TakenResourceRequest, url: String, requestedUrl: String) {
    if (!accepting.load()) {
      refuse(request, url, requestedUrl)
      return
    }
    // Away from MapLibre's callback thread, because the read blocks.
    readScope.launch { answer(request, url) { read(url, requestedUrl) } }
  }

  /**
   * Answers [request] with what [produce] returns, and closes it. A request cancelled before or
   * during [produce], or a null response, is closed without an answer.
   */
  private inline fun answer(
    request: TakenResourceRequest,
    url: String,
    produce: (TakenResourceRequest) -> ResourceResponse?,
  ) {
    try {
      request.use { open ->
        // Checked here because a request may have been abandoned while it waited to start.
        if (open.isCancelled()) return
        val response = produce(open) ?: return
        if (open.isCancelled()) return
        open.complete(response)
      }
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      MapLog.w(error) { "Failed to answer the resource request for ${redactUrl(url)}" }
    }
  }

  /**
   * Answers a request received after [close] on MapLibre's thread. Producing this failure does not
   * block.
   */
  private fun refuse(request: TakenResourceRequest, url: String, requestedUrl: String) {
    try {
      request.use { open ->
        if (open.isCancelled()) return
        open.complete(
          failure(
            url,
            requestedUrl,
            ResourceErrorReason.OTHER,
            "was requested after the resource provider shut down",
            error = null,
          ),
        )
      }
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      MapLog.w(error) { "Failed to refuse the resource request for ${redactUrl(url)}" }
    }
  }

  /**
   * Stops taking new reads and cancels application [MapResourceProvider] loads. Packaged-resource
   * reads own their handles and finish independently.
   */
  override fun close() {
    accepting.store(false)
    userJob.cancel()
  }

  private suspend fun loadWhileRequestOpen(
    request: TakenResourceRequest,
    provider: MapResourceProvider,
    resource: MapResourceLoadRequest,
  ): ResourceResponse = coroutineScope {
    val load = async(start = CoroutineStart.LAZY) { provider.load(resource).toResourceResponse() }
    val cancelled = CompletableDeferred<Unit>()
    try {
      // Native callbacks only signal. Provider cancellation handlers run in our coroutine context.
      request.setCancelCallback { cancelled.complete(Unit) }
      select {
        cancelled.onAwait { throw CancellationException("MapLibre cancelled the resource request") }
        load.onAwait { it }
      }
    } finally {
      load.cancel()
    }
  }
}

/**
 * A resource request this provider has taken. Mirrors `ResourceRequestHandle`, which is final and
 * constructible only inside the binding, so that a test can supply one.
 */
internal interface TakenResourceRequest : AutoCloseable {
  fun isCancelled(): Boolean

  fun setCancelCallback(callback: () -> Unit)

  fun complete(response: ResourceResponse)
}

/**
 * Runs [answer], which ends the request whatever it returns. The library refuses an answer to a
 * request it cancelled with `Status.INVALID_STATE`; that request needs no answer, so the refusal is
 * dropped.
 */
private inline fun answerUnlessCancelled(answer: () -> Unit) {
  try {
    answer()
  } catch (error: MaplibreException) {
    if (error.status != Status.INVALID_STATE) throw error
  }
}

private class FfiResourceRequest(private val handle: ResourceRequestHandle) : TakenResourceRequest {
  override fun isCancelled(): Boolean = handle.isCancelled()

  override fun setCancelCallback(callback: () -> Unit) {
    // A request already cancelled keeps the handler and reports it instead of calling it.
    if (handle.setCancelCallback(ResourceRequestCancelHandler(callback))) callback()
  }

  override fun complete(response: ResourceResponse) = answerUnlessCancelled {
    handle.complete(response)
  }

  override fun close() = handle.close()
}

/**
 * Reads [url] into a response, reporting every failure as one rather than throwing. Blocks, so it
 * must run away from MapLibre's callback thread.
 */
internal suspend fun readResource(
  url: String,
  requestedUrl: String,
): ResourceResponse =
  try {
    // Packaged resources cannot change while the process runs, so they need no revalidation.
    ResourceResponse(
      ResourceResponseStatus.OK,
      bytes = readPlatformResourceBytes(url),
      mustRevalidate = false,
    )
  } catch (error: ResourceReadException) {
    failure(url, requestedUrl, error.failure.reason, error.failure.description, error.cause)
  }

/**
 * Reads a resource through the platform's packaged-resource and URL mechanisms. Every failure
 * arrives as an [ResourceReadException], so that each platform classifies its own read errors.
 */
internal expect suspend fun readPlatformResourceBytes(url: String): ByteArray

/** How a resource read failed, in the terms the caller reports it in. */
internal enum class ResourceReadFailure(
  val reason: ResourceErrorReason,
  /** Completes the sentence "Resource <url> …". */
  val description: String,
) {
  NotFound(ResourceErrorReason.NOT_FOUND, "not found"),
  InvalidUrl(ResourceErrorReason.OTHER, "is not a valid URI"),
  Unreadable(ResourceErrorReason.OTHER, "could not be read"),
}

/** The classified failure of one [readPlatformResourceBytes] call. */
internal class ResourceReadException(
  val failure: ResourceReadFailure,
  override val cause: Throwable,
) : Exception(cause)

private fun failure(
  url: String,
  requestedUrl: String,
  reason: ResourceErrorReason,
  what: String,
  error: Throwable?,
): ResourceResponse {
  // The style names one URL and the loader may resolve another, so both are reported. Each shows
  // only its scheme and host: the rest can hold access tokens and tile positions.
  val resolved = redactUrl(url)
  val requested = redactUrl(requestedUrl)
  val named = if (requested == resolved) resolved else "$resolved (requested as $requested)"
  val cause = error?.let { ": ${it.message?.withRedactedUrls() ?: it::class.simpleName}" }.orEmpty()
  if (error == null) MapLog.w { "Resource $named $what" }
  else MapLog.w(error) { "Resource $named $what" }
  return ResourceResponse(
    ResourceResponseStatus.ERROR,
    errorReason = reason,
    errorMessage = "$named $what$cause",
  )
}

/** The loader for one native request. */
internal sealed interface ResourceRoute {
  data class Load(val provider: MapResourceProvider, val request: MapResourceLoadRequest) :
    ResourceRoute

  data object Fetch : ResourceRoute

  data class Read(val url: String) : ResourceRoute
}

/**
 * Chooses the loader for [request] by its URL after [MapRequestInterceptor.rewriteUrl]: the
 * application provider when it accepts that URL, then MapLibre's loader for network URLs, then the
 * packaged-resource reader.
 */
internal fun MapResourceConfig.resourceRoute(request: ResourceRequestInfo): ResourceRoute {
  val kind = request.kind.toCommon()
  val url = interceptor.rewrittenUrl(MapResourceRequest(request.resolvedUrl.orEmpty(), kind))
  val provider = provider
  return when {
    provider != null && provider.acceptsOrDeclines(MapResourceRequest(url, kind)) ->
      ResourceRoute.Load(provider, request.toLoadRequest(url = url))
    isMapLibresToFetch(url) -> ResourceRoute.Fetch
    else -> ResourceRoute.Read(url)
  }
}

/**
 * Whether MapLibre's own loader should fetch [url] rather than this provider.
 *
 * [url] is the URL after MapLibre's tile-server normalization, which turns a `maplibre://` alias
 * into an https URL, and after [MapRequestInterceptor.rewriteUrl]. A scheme-less URL is MapLibre's
 * too.
 */
internal fun isMapLibresToFetch(url: String): Boolean =
  schemeOf(url).let { it == null || it in NetworkSchemes }

/**
 * The scheme of [url] in lowercase, or null when it has none or cannot be parsed.
 *
 * A scheme is a letter followed by letters, digits, `+`, `-`, or `.`, and then `:`, as RFC 3986
 * defines it. A URL holding whitespace or a backslash reports no scheme at all, because neither
 * character can appear in a URI; that keeps a Windows path such as `C:\dir\style.json` out of this
 * provider.
 */
internal fun schemeOf(url: String): String? {
  val end = url.indexOf(':')
  if (end < 1 || !url[0].isAsciiLetter()) return null
  for (index in 1 until end) {
    val char = url[index]
    if (!char.isAsciiLetter() && !char.isAsciiDigit() && char !in "+-.") return null
  }
  if (url.any { it.isWhitespace() || it == '\\' }) return null
  return url.substring(0, end).lowercase()
}

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

/** Copies the FFI request into the request a [MapResourceProvider] loads, field for field. */
internal fun ResourceRequestInfo.toLoadRequest(
  url: String = resolvedUrl.orEmpty(),
): MapResourceLoadRequest =
  MapResourceLoadRequest(
    url = url,
    kind = kind.toCommon(),
    requestedUrl = requestedUrl.ifEmpty { url },
    loadingMethod = loadingMethod.toCommon(),
    priority = priority.toCommon(),
    usage = usage.toCommon(),
    storagePolicy = storagePolicy.toCommon(),
    range = range?.let { it.start.toLong()..it.end.toLong() },
    priorEtag = priorEtag.takeIf { it.isNotEmpty() },
    priorModified = priorModifiedUnixMs?.let(Instant::fromEpochMilliseconds),
    priorExpires = priorExpiresUnixMs?.let(Instant::fromEpochMilliseconds),
    priorData = priorData.takeIf { it.isNotEmpty() },
  )

/** Copies a load result to the FFI response, field for field. */
internal fun MapResourceLoad.toResourceResponse(): ResourceResponse {
  val response =
    when (this) {
      is MapResourceLoad.Bytes ->
        ResourceResponse(
          ResourceResponseStatus.OK,
          bytes = bytes,
          etag = etag.orEmpty(),
          mustRevalidate = mustRevalidate,
        )
      is MapResourceLoad.NoContent -> ResourceResponse(ResourceResponseStatus.NO_CONTENT)
      is MapResourceLoad.NotModified -> ResourceResponse(ResourceResponseStatus.NOT_MODIFIED)
      is MapResourceLoad.Failed ->
        ResourceResponse(
          ResourceResponseStatus.ERROR,
          errorReason = reason.toFfi(),
          errorMessage = message,
          retryAfterUnixMs = retryAfter?.toEpochMilliseconds(),
        )
    }
  return response.copy(
    modifiedUnixMs = modified?.toEpochMilliseconds(),
    expiresUnixMs = expires?.toEpochMilliseconds(),
  )
}

internal fun MapResourceError.toFfi(): ResourceErrorReason =
  when (this) {
    MapResourceError.NotFound -> ResourceErrorReason.NOT_FOUND
    MapResourceError.Server -> ResourceErrorReason.SERVER
    MapResourceError.Connection -> ResourceErrorReason.CONNECTION
    MapResourceError.RateLimit -> ResourceErrorReason.RATE_LIMIT
    MapResourceError.Other -> ResourceErrorReason.OTHER
    // Only ResourceErrorReason.toCommon creates an unnamed reason, and it stores the FFI number.
    else -> value.toUIntOrNull()?.let(::ResourceErrorReason) ?: ResourceErrorReason.OTHER
  }

/** The reason with the same name in MapLibre Native, or the native number as decimal text. */
internal fun ResourceErrorReason.toCommon(): MapResourceError =
  when (this) {
    ResourceErrorReason.NOT_FOUND -> MapResourceError.NotFound
    ResourceErrorReason.SERVER -> MapResourceError.Server
    ResourceErrorReason.CONNECTION -> MapResourceError.Connection
    ResourceErrorReason.RATE_LIMIT -> MapResourceError.RateLimit
    ResourceErrorReason.OTHER -> MapResourceError.Other
    else -> MapResourceError(rawValue.toString())
  }

/** The method with the same name in MapLibre Native, or the native number as decimal text. */
internal fun ResourceLoadingMethod.toCommon(): MapResourceLoadRequest.LoadingMethod =
  when (this) {
    ResourceLoadingMethod.ALL -> MapResourceLoadRequest.LoadingMethod.All
    ResourceLoadingMethod.CACHE_ONLY -> MapResourceLoadRequest.LoadingMethod.CacheOnly
    ResourceLoadingMethod.NETWORK_ONLY -> MapResourceLoadRequest.LoadingMethod.NetworkOnly
    else -> MapResourceLoadRequest.LoadingMethod(rawValue.toString())
  }

/** The priority with the same name in MapLibre Native, or the native number as decimal text. */
internal fun ResourcePriority.toCommon(): MapResourceLoadRequest.Priority =
  when (this) {
    ResourcePriority.REGULAR -> MapResourceLoadRequest.Priority.Regular
    ResourcePriority.LOW -> MapResourceLoadRequest.Priority.Low
    else -> MapResourceLoadRequest.Priority(rawValue.toString())
  }

/** The usage with the same name in MapLibre Native, or the native number as decimal text. */
internal fun ResourceUsage.toCommon(): MapResourceLoadRequest.Usage =
  when (this) {
    ResourceUsage.ONLINE -> MapResourceLoadRequest.Usage.Online
    ResourceUsage.OFFLINE -> MapResourceLoadRequest.Usage.Offline
    else -> MapResourceLoadRequest.Usage(rawValue.toString())
  }

/** The policy with the same name in MapLibre Native, or the native number as decimal text. */
internal fun ResourceStoragePolicy.toCommon(): MapResourceLoadRequest.StoragePolicy =
  when (this) {
    ResourceStoragePolicy.PERMANENT -> MapResourceLoadRequest.StoragePolicy.Permanent
    ResourceStoragePolicy.VOLATILE -> MapResourceLoadRequest.StoragePolicy.Volatile
    else -> MapResourceLoadRequest.StoragePolicy(rawValue.toString())
  }
