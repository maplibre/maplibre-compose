package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.intl.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.map.internal.EngineRuntime
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.MainThreadGuard
import org.maplibre.compose.map.internal.UnconfinedMain
import org.maplibre.compose.map.internal.createEngineOfflineStorage
import org.maplibre.compose.network.MapRequestInterceptor
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.FontFace
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

/**
 * Configuration for one [MapRuntime].
 *
 * Every platform accepts a request interceptor and a resource provider, fixed for the lifetime of
 * the runtime. They apply to its maps, snapshotters, and, outside the browser, offline operations.
 * Outside the browser, the options also include a cache file, a cache size limit, and a user agent.
 */
@Immutable
public expect class MapRuntimeOptions {
  /** Edits [from]; omitted settings inherit. */
  public constructor(from: MapRuntimeOptions = Standard, block: Builder.() -> Unit)

  /** Rewrites URLs and headers for this runtime, or null for no interceptor. */
  public val requestInterceptor: MapRequestInterceptor?

  /** Serves bytes for accepted resource URLs, or null for no provider. */
  public val resourceProvider: MapResourceProvider?

  /**
   * The dispatcher whose thread owns this runtime's map states and receives engine callbacks.
   * Defaults to [Dispatchers.Main]. A [Dispatchers.Main] value uses its immediate dispatcher when
   * the runtime is created. Runtime creation fails if no main dispatcher is installed. Pass another
   * single-threaded dispatcher. [Dispatchers.Unconfined] is rejected.
   */
  public val mainDispatcher: CoroutineDispatcher

  /** Plugins loaded into this runtime's registry before it opens, in order. */
  public val plugins: List<MapPlugin>

  /**
   * Font files loaded on demand, in order before device fonts, to shape scripts a style's fonts
   * cannot shape (such as Arabic, Devanagari, or Myanmar) and to draw missing glyphs.
   *
   * Empty by default. Desktop, iOS, macOS, and Android API 29+ fall back to device fonts; the
   * browser and Android below API 29 have no device font files, so supply fallback font faces for
   * complex scripts there.
   */
  public val fallbackFontFaces: List<FontFace>

  /**
   * Whether this runtime's styles can use the engine's experimental `org.maplibre.mlnrs:` members,
   * such as offscreen render targets. They can change or disappear in any release. Without this, a
   * style's experimental members have no effect. False by default.
   */
  @ExperimentalMaplibreComposeApi public val experimentalStyle: Boolean

  override fun equals(other: Any?): Boolean

  override fun hashCode(): Int

  /** Mutable settings for a runtime configuration. */
  @MapOptionsDsl
  public class Builder {
    /** See [MapRuntimeOptions.requestInterceptor]. */
    public var requestInterceptor: MapRequestInterceptor?

    /** See [MapRuntimeOptions.resourceProvider]. */
    public var resourceProvider: MapResourceProvider?

    /** See [MapRuntimeOptions.mainDispatcher]. */
    public var mainDispatcher: CoroutineDispatcher

    /** See [MapRuntimeOptions.plugins]. */
    public var plugins: List<MapPlugin>

    /** See [MapRuntimeOptions.fallbackFontFaces]. */
    public var fallbackFontFaces: List<FontFace>

    /** See [MapRuntimeOptions.experimentalStyle]. */
    @ExperimentalMaplibreComposeApi public var experimentalStyle: Boolean
  }

  public companion object {
    /** No request hooks and the platform main dispatcher, with the default cache. */
    public val Standard: MapRuntimeOptions
  }
}

/** Creates a runtime by editing [from] with [block]. The caller must close the result. */
public expect fun createMapRuntime(
  from: MapRuntimeOptions = MapRuntimeOptions.Standard,
  block: MapRuntimeOptions.Builder.() -> Unit = {},
): MapRuntime

/**
 * Starts a [MapRuntime] backed by one [EngineRuntime], with the platform's offline storage where it
 * has one. A null [EngineRuntimeOptions.mainDispatcher] means the platform's main dispatcher.
 */
internal fun createEngineMapRuntime(options: EngineRuntimeOptions): MapRuntime {
  val resourceConfig = MapResourceConfig(options.requestInterceptor, options.resourceProvider)
  val mainDispatcher = options.mainDispatcher ?: platformMainDispatcher()
  val engine = EngineRuntime(options.copy(mainDispatcher = mainDispatcher), resourceConfig)
  val runtime =
    MapRuntime(
      engineRuntime = engine,
      closeResources = {
        engine.close()
        engine.awaitClosed()
      },
      createOfflineStorage = { requireOpen -> createEngineOfflineStorage(engine, requireOpen) },
      mainDispatcher = mainDispatcher,
      resourceConfig = resourceConfig,
    )
  engine.onFailure = { runtime.close() }
  engine.start()
  return runtime
}

/**
 * The main dispatcher, so engine callbacks reach map state on the thread that reads it. A platform
 * without one is a configuration error: the caller sets a single-threaded dispatcher in
 * [MapRuntimeOptions] instead.
 */
internal fun platformMainDispatcher(): CoroutineDispatcher =
  try {
    Dispatchers.Main.immediate.also { it.isDispatchNeeded(EmptyCoroutineContext) }
  } catch (error: IllegalStateException) {
    throw IllegalStateException(
      "MapLibre Compose needs a main dispatcher to deliver engine callbacks. None is installed. " +
        "Add the platform's kotlinx-coroutines main dispatcher, or pass mainDispatcher in " +
        "MapRuntimeOptions.",
      error,
    )
  }

/**
 * Creates maps and snapshotters that share configuration and resources.
 *
 * Closing a map or snapshotter leaves this runtime and its other children open.
 *
 * A long operation can delay other work on this runtime. A fatal runtime failure closes all its
 * maps and snapshotters. Use separate runtimes when their work must run independently.
 */
@Stable
public class MapRuntime
internal constructor(
  /**
   * The engine runtime that this runtime's maps and snapshotters use, or null where MapLibre cannot
   * load, such as in an IDE preview or a unit test.
   */
  engineRuntime: EngineRuntime?,
  private val closeResources: suspend () -> Unit,
  /**
   * Creates the offline storage from the runtime's open check, or null where the platform has none.
   * The non-browser platforms' `offlineStorage` extension exposes the result.
   */
  createOfflineStorage: ((requireRuntimeOpen: () -> Unit) -> AutoCloseable?)? = null,
  internal val physicalScope: CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.Default),
  /** The one thread that uses map states. Engine callbacks are posted to it. */
  internal val mainDispatcher: CoroutineDispatcher = platformMainDispatcher(),
  /** Runs map-state work that resumes after an engine read. */
  internal val mainScope: CoroutineScope = CoroutineScope(SupervisorJob() + mainDispatcher),
  /** Pins map state to the main dispatcher's thread. */
  internal val mainThread: MainThreadGuard = MainThreadGuard(mainDispatcher),
  internal val resourceConfig: MapResourceConfig = MapResourceConfig(),
) {
  private val lock = reentrantLock()
  private val children = linkedSetOf<MapState>()
  private val snapshotters = linkedSetOf<MapSnapshotterImplementation>()
  private val closure = CompletableDeferred<Result<Unit>>()
  private var closed = false
  private var closedState: Boolean by mutableStateOf(false)
  /** The engine runtime, or null where this runtime has none, as in an IDE preview. */
  internal val engineRuntimeOrNull: EngineRuntime? = engineRuntime

  /** @throws IllegalStateException if this runtime has no engine runtime, as in an IDE preview. */
  internal val engineRuntime: EngineRuntime
    get() = checkNotNull(engineRuntimeOrNull) { "This MapRuntime has no MapLibre runtime" }

  /** The storage from `createOfflineStorage`, or null where the runtime has none. */
  internal val boundOfflineStorage: AutoCloseable? = createOfflineStorage?.invoke(::requireOpen)

  /**
   * Creates a logical map with [baseStyle], [styleOptions], and the sources, layers, and images
   * that [content] declares. The caller must close the result.
   *
   * @param styleOptions Declarative overrides for style-root properties (projection, terrain, sky,
   *   light, transition, and global state).
   * @param textLocale Locale used for language-specific glyph forms (such as Serbian Cyrillic or
   *   Traditional Chinese) when shaping text from font files (a style's font faces,
   *   [MapRuntimeOptions.fallbackFontFaces], and the device's system fonts). Null uses each font's
   *   default forms. Fixed when the map is created.
   * @param content Declares the map's sources, layers, and images. It reads the returned state
   *   through [LocalMapState] and its viewport through [LocalViewport]. It composes from the start
   *   for each style the map loads, so values it remembers reset when the base style changes.
   */
  public fun createMapState(
    baseStyle: BaseStyle,
    styleOptions: StyleOptions = StyleOptions(),
    cameraPosition: CameraPosition = CameraPosition(),
    textLocale: Locale? = null,
    content: @Composable @MaplibreComposable () -> Unit = {},
  ): MapState = lock.withLock {
    requireOpenLocked()
    MapState(this, cameraPosition, baseStyle, styleOptions, textLocale, content).also(children::add)
  }

  /**
   * Creates an independent non-UI map with [baseStyle], [styleOptions], and the sources, layers,
   * and images that [content] declares, for image capture. The caller must close the result.
   *
   * @param styleOptions Declarative overrides for style-root properties (projection, terrain, sky,
   *   light, transition, and global state).
   * @param content Declares the snapshotter's sources, layers, and images. It reads the viewport of
   *   each capture request through [LocalViewport]. It has no [MapState], so [LocalMapState] is
   *   null. It composes from the start for each capture, so values it remembers do not carry over
   *   between captures. A capture does not wait for effects in [content], such as one that loads
   *   data; pass data that the image needs into [content].
   */
  public fun createSnapshotter(
    baseStyle: BaseStyle,
    styleOptions: StyleOptions = StyleOptions(),
    content: @Composable @MaplibreComposable () -> Unit = {},
  ): MapSnapshotter = lock.withLock {
    requireOpenLocked()
    MapSnapshotterImplementation(this, baseStyle, styleOptions, content).also(snapshotters::add)
  }

  private fun requireOpen() {
    lock.withLock { requireOpenLocked() }
  }

  private fun requireOpenLocked() {
    if (closed) {
      val failure = engineRuntimeOrNull?.failure
      if (failure != null) {
        throw IllegalStateException("The map runtime failed to open", failure)
      }
      throw IllegalStateException("The map runtime is closed")
    }
  }

  /** Marks this runtime as closed and starts child and shared-resource cleanup. */
  public fun close() {
    val closingChildren = lock.withLock {
      if (closed) return
      closed = true
      Snapshot.withMutableSnapshot { closedState = true }
      children.toList() to snapshotters.toList()
    }
    val (closingStates, closingSnapshotters) = closingChildren
    engineRuntimeOrNull?.cancelOpening()
    val offlineCloseFailure = runCatching { boundOfflineStorage?.close() }.exceptionOrNull()
    closingStates.forEach(MapState::close)
    closingSnapshotters.forEach(MapSnapshotterImplementation::close)
    physicalScope.launch(start = CoroutineStart.UNDISPATCHED) {
      val failures = mutableListOf<Throwable>()
      offlineCloseFailure?.let(failures::addCleanupFailure)
      closingStates.forEach { child ->
        runCatching { child.awaitClosed() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      }
      closingSnapshotters.forEach { child ->
        runCatching { child.awaitClosed() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      }
      runCatching { closeResources() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      mainScope.cancel()
      closure.complete(failures.cleanupResult("Map runtime"))
    }
  }

  /** Returns true after [close] marks this runtime as closed. */
  public val isClosed: Boolean
    get() = closedState

  /**
   * Waits until every child and shared resource has finished cleanup.
   *
   * @throws MapCleanupException if cleanup fails.
   */
  public suspend fun awaitClosed() {
    closure.await().getOrThrow()
  }

  internal fun childClosed(child: MapState) {
    lock.withLock { children.remove(child) }
  }

  internal fun childClosed(child: MapSnapshotterImplementation) {
    lock.withLock { snapshotters.remove(child) }
  }

  override fun toString(): String = lock.withLock {
    formatToString(
      "MapRuntime",
      "closed" to closed,
      "maps" to children.size,
      "snapshotters" to snapshotters.size,
    )
  }
}

// rememberMapState stays in this file so its JVM facade class, MapRuntimeKt, is unchanged.

/**
 * Remembers a logical map and closes it when this call leaves composition. Restoration creates a
 * new map with the saved camera position and the current [baseStyle] and [styleOptions].
 *
 * @param runtime The runtime that owns the map. Defaults to [DefaultMapRuntime.instance]. In
 *   [LocalInspectionMode], such as an IDE `@Preview`, the default is instead a runtime that never
 *   starts MapLibre, so the map state works but no map renders.
 * @param baseStyle The map's base style, updated on recomposition. Its [MapStyleState.asMutable] is
 *   null.
 * @param styleOptions Declarative overrides for style-root properties (projection, terrain, sky,
 *   light, transition, and global state), updated on recomposition.
 * @param initialCameraPosition Only seeds the camera; use [MapState.moveCamera] to move it.
 * @param textLocale Locale used for language-specific glyph forms (such as Serbian Cyrillic or
 *   Traditional Chinese) when shaping text from font files. Defaults to [LocalLocale]; pass null to
 *   use each font's default forms. Applied when the map is created; changing it after creation has
 *   no effect on an existing map.
 * @param content Declares the map's sources, layers, and images. Changes to it update the declared
 *   resources. It reads the returned state through [LocalMapState] and its viewport through
 *   [LocalViewport]. It composes from the start for each style the map loads, so values it
 *   remembers reset when [baseStyle] changes.
 */
@Composable
public fun rememberMapState(
  runtime: MapRuntime = defaultMapRuntime(),
  baseStyle: BaseStyle = BaseStyle.Demo,
  styleOptions: StyleOptions = StyleOptions(),
  initialCameraPosition: CameraPosition = CameraPosition(),
  textLocale: Locale? = LocalLocale.current,
  content: @Composable @MaplibreComposable () -> Unit = {},
): MapState {
  val currentContent by rememberUpdatedState(content)
  val stableContent = remember<@Composable @MaplibreComposable () -> Unit> { { currentContent() } }
  val state =
    rememberSaveable(
      runtime,
      saver = mapStateSaver(runtime, baseStyle, styleOptions, textLocale, stableContent),
    ) {
      runtime
        .createMapState(
          baseStyle = baseStyle,
          styleOptions = styleOptions,
          cameraPosition = initialCameraPosition,
          textLocale = textLocale,
          content = stableContent,
        )
        .also { it.style.styleDeclared = true }
    }
  SideEffect {
    if (!state.isClosed) {
      state.style.updateBaseStyle(baseStyle)
      state.style.updateStyleOptions(styleOptions)
    }
  }
  DisposableEffect(state) { onDispose { state.close() } }
  return state
}

/** Keeps IDE previews from starting MapLibre, which cannot load in the preview renderer. */
@Composable
private fun defaultMapRuntime(): MapRuntime {
  if (!LocalInspectionMode.current) return DefaultMapRuntime.instance
  val runtime = remember {
    MapRuntime(
      engineRuntime = null,
      closeResources = {},
      mainDispatcher = UnconfinedMain,
    )
  }
  DisposableEffect(runtime) { onDispose { runtime.close() } }
  return runtime
}

private fun mapStateSaver(
  runtime: MapRuntime,
  baseStyle: BaseStyle,
  styleOptions: StyleOptions,
  textLocale: Locale?,
  content: @Composable @MaplibreComposable () -> Unit,
): Saver<MapState, List<Double>> =
  Saver(
    save = { state ->
      with(state.cameraPosition) {
        listOf(
          bearing,
          center.longitude,
          center.latitude,
          pitch,
          zoom,
          focus.pivotFractionX.toDouble(),
          focus.pivotFractionY.toDouble(),
        )
      }
    },
    restore = { values ->
      require(values.size == 7) { "Invalid saved camera position" }
      runtime
        .createMapState(
          baseStyle = baseStyle,
          styleOptions = styleOptions,
          cameraPosition =
            CameraPosition(
              bearing = values[0],
              center = Position(longitude = values[1], latitude = values[2]),
              pitch = values[3],
              zoom = values[4],
              focus = TransformOrigin(values[5].toFloat(), values[6].toFloat()),
            ),
          textLocale = textLocale,
          content = content,
        )
        .also { it.style.styleDeclared = true }
    },
  )
