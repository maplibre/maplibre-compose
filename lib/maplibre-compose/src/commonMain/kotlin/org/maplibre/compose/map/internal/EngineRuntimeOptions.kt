package org.maplibre.compose.map.internal

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.io.files.Path
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.internal.EngineResourceProvider
import org.maplibre.compose.network.internal.EngineResourceProviderFactory
import org.maplibre.compose.style.FontFace

/** Platform-resolved configuration for a MapLibre Native FFI runtime. */
@Immutable
internal data class EngineRuntimeOptions(
  val cacheFile: Path? = null,
  val maximumCacheSizeBytes: Long? = null,
  /** The runtime's default User-Agent, or null for MapLibre's own. */
  val userAgent: String? = null,
  val requestInterceptor: MapRequestInterceptor? = null,
  val resourceProvider: MapResourceProvider? = null,
  val mainDispatcher: CoroutineDispatcher? = null,
  val plugins: List<MapPlugin> = emptyList(),
  val fallbackFontFaces: List<FontFace> = emptyList(),
  val experimentalStyle: Boolean = false,
  internal val resourceProviderFactory: EngineResourceProviderFactory = ::EngineResourceProvider,
)
