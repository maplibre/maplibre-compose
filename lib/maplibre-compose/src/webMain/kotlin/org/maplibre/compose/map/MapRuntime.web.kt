@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.FontFace

@Immutable
public actual data class MapRuntimeOptions
internal constructor(
  public actual val requestInterceptor: MapRequestInterceptor?,
  public actual val resourceProvider: MapResourceProvider?,
  public actual val mainDispatcher: CoroutineDispatcher,
  public actual val plugins: List<MapPlugin>,
  public actual val fallbackFontFaces: List<FontFace>,
  @ExperimentalMaplibreComposeApi public actual val experimentalStyle: Boolean,
) {
  public actual constructor(
    from: MapRuntimeOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(
    builder.requestInterceptor,
    builder.resourceProvider,
    builder.mainDispatcher,
    builder.plugins.toList(),
    builder.fallbackFontFaces.toList(),
    builder.experimentalStyle,
  )

  @MapOptionsDsl
  public actual class Builder internal constructor(from: MapRuntimeOptions) {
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
        requestInterceptor = null,
        resourceProvider = null,
        mainDispatcher = Dispatchers.Main,
        plugins = emptyList(),
        fallbackFontFaces = emptyList(),
        experimentalStyle = false,
      )
  }
}

public actual fun createMapRuntime(
  from: MapRuntimeOptions,
  block: MapRuntimeOptions.Builder.() -> Unit,
): MapRuntime {
  val options = MapRuntimeOptions(from, block)
  return createEngineMapRuntime(
    EngineRuntimeOptions(
      requestInterceptor = options.requestInterceptor,
      resourceProvider = options.resourceProvider,
      mainDispatcher = options.mainDispatcher.takeUnless { it === Dispatchers.Main },
      plugins = options.plugins,
      fallbackFontFaces = options.fallbackFontFaces,
      experimentalStyle = options.experimentalStyle,
    ),
  )
}
