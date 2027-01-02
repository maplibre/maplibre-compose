@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.FontFace

@Immutable
public actual data class MapRuntimeOptions
internal constructor(
  /**
   * The ambient resource cache and offline-region database path. Null selects a `maplibre-cache.db`
   * file in the platform's cache directory for this application, resolved when the runtime is
   * created. When MapLibre can't open or create the file, the runtime logs a warning and keeps the
   * cache and offline packs in memory, so they last only until the runtime closes.
   */
  // Exposes kotlinx-io Path, which is not yet stable.
  @ExperimentalMaplibreComposeApi public val cacheFile: Path?,
  /**
   * Maximum ambient cache size in bytes. Offline packs don't count toward it. Null keeps MapLibre's
   * default of 50 MB.
   */
  public val maximumCacheSizeBytes: Long?,
  /**
   * The `User-Agent` header of the runtime's HTTP requests, unless a [MapRequestInterceptor] sets
   * its own. Null names the application, its version, and the platform, such as
   * `com.example.app/1.2 (12) MapLibreCompose Android/14 (arm64-v8a)` on Android and
   * `com.example.app/1.2 MapLibreCompose iOS/18.6` on iOS. Some tile servers require one that names
   * the application.
   *
   * @throws IllegalArgumentException if the value is empty or has characters other than printable
   *   ASCII and tab.
   */
  public val userAgent: String?,
  public actual val requestInterceptor: MapRequestInterceptor?,
  public actual val resourceProvider: MapResourceProvider?,
  public actual val mainDispatcher: CoroutineDispatcher,
  public actual val plugins: List<MapPlugin>,
  public actual val fallbackFontFaces: List<FontFace>,
  @ExperimentalMaplibreComposeApi public actual val experimentalStyle: Boolean,
) {
  init {
    userAgent?.let(::requireValidUserAgent)
  }

  public actual constructor(
    from: MapRuntimeOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(
    builder.cacheFile,
    builder.maximumCacheSizeBytes,
    builder.userAgent,
    builder.requestInterceptor,
    builder.resourceProvider,
    builder.mainDispatcher,
    builder.plugins.toList(),
    builder.fallbackFontFaces.toList(),
    builder.experimentalStyle,
  )

  @MapOptionsDsl
  public actual class Builder internal constructor(from: MapRuntimeOptions) {
    /** See [MapRuntimeOptions.cacheFile]. */
    // Exposes kotlinx-io Path, which is not yet stable.
    @ExperimentalMaplibreComposeApi public var cacheFile: Path? = from.cacheFile

    /** See [MapRuntimeOptions.maximumCacheSizeBytes]. */
    public var maximumCacheSizeBytes: Long? = from.maximumCacheSizeBytes

    /** See [MapRuntimeOptions.userAgent]. */
    public var userAgent: String? = from.userAgent

    public actual var requestInterceptor: MapRequestInterceptor? = from.requestInterceptor
    public actual var resourceProvider: MapResourceProvider? = from.resourceProvider
    public actual var mainDispatcher: CoroutineDispatcher = from.mainDispatcher
    public actual var plugins: List<MapPlugin> = from.plugins
    public actual var fallbackFontFaces: List<FontFace> = from.fallbackFontFaces

    @ExperimentalMaplibreComposeApi
    public actual var experimentalStyle: Boolean = from.experimentalStyle
  }

  public actual companion object {
    public actual val Standard: MapRuntimeOptions =
      MapRuntimeOptions(
        cacheFile = null,
        maximumCacheSizeBytes = null,
        userAgent = null,
        requestInterceptor = null,
        resourceProvider = null,
        mainDispatcher = Dispatchers.Main,
        plugins = emptyList(),
        fallbackFontFaces = emptyList(),
        experimentalStyle = false,
      )
  }
}

/** The cache file that a null [MapRuntimeOptions.cacheFile] selects. */
internal expect fun defaultCacheFile(): Path

/**
 * The User-Agent that a null [MapRuntimeOptions.userAgent] selects: the application's id and
 * version, then the library and the platform. Null when the platform can't name the application,
 * which keeps MapLibre's own default.
 */
internal expect fun defaultUserAgent(): String?

/** The product token that names this library in a default User-Agent. */
internal const val UserAgentProduct: String = "MapLibreCompose"

/** Checks that [value] is a valid User-Agent, as MapLibre requires. */
internal fun requireValidUserAgent(value: String) {
  require(value.isNotEmpty() && value.all { it == '\t' || it in ' '..'~' }) {
    "userAgent must be non-empty printable ASCII, was '$value'"
  }
}

/**
 * Joins the [parts] of a User-Agent with spaces, replacing characters other than printable ASCII,
 * which can come from an application's name or version.
 */
internal fun userAgentOf(vararg parts: String?): String =
  parts
    .filterNotNull()
    .filter { it.isNotBlank() }
    .joinToString(" ")
    .map { if (it in ' '..'~') it else '?' }
    .joinToString("")

/** Initializes the platform services that MapLibre Native requires, before the first runtime. */
internal expect fun initializeNativePlatform()

internal fun MapRuntimeOptions.toEngineRuntimeOptions(): EngineRuntimeOptions =
  EngineRuntimeOptions(
    cacheFile = cacheFile ?: defaultCacheFile(),
    maximumCacheSizeBytes = maximumCacheSizeBytes,
    userAgent = userAgent ?: defaultUserAgent(),
    requestInterceptor = requestInterceptor,
    resourceProvider = resourceProvider,
    mainDispatcher =
      if (
        mainDispatcher === MapRuntimeOptions.Standard.mainDispatcher ||
          mainDispatcher === Dispatchers.Main
      )
        platformMainDispatcher()
      else mainDispatcher,
    plugins = plugins,
    fallbackFontFaces = fallbackFontFaces,
    experimentalStyle = experimentalStyle,
  )

public actual fun createMapRuntime(
  from: MapRuntimeOptions,
  block: MapRuntimeOptions.Builder.() -> Unit,
): MapRuntime {
  val options = MapRuntimeOptions(from, block)
  initializeNativePlatform()
  return createEngineMapRuntime(options.toEngineRuntimeOptions())
}
