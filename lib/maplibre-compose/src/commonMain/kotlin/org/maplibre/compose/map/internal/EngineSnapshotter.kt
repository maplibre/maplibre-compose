package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.map.MapSnapshotException
import org.maplibre.compose.map.MapSnapshotRequest
import org.maplibre.compose.map.MapSnapshotter
import org.maplibre.compose.map.asProviderFailure
import org.maplibre.compose.map.cleanupResult
import org.maplibre.compose.map.extent
import org.maplibre.compose.map.snapshotterClosedCancellation
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.UnspecifiedBaseStyle
import org.maplibre.compose.style.internal.LoadedStyleContents
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleReconciler
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.toImageBitmap
import org.maplibre.compose.style.internal.unpremultiplyChannel
import org.maplibre.nativeffi.CameraUpdate
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.JsonDocument
import org.maplibre.nativeffi.MapCreateOptions
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapMode
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.OffscreenTarget
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventFlag
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.TextureReadbackResult
import org.maplibre.nativeffi.ViewLocationInfoField

/**
 * Creates the engine side of a snapshotter on [owner].
 *
 * @throws MapSnapshotException if there is no engine runtime, as in an IDE preview, or the platform
 *   offers no offscreen render backend.
 */
internal fun createEngineSnapshotter(owner: EngineRuntime?): EngineSnapshotter {
  if (owner == null) unsupportedSnapshots()
  checkSnapshotterRuntimeAvailable()
  return EngineSnapshotter(owner)
}

internal fun unsupportedSnapshots(): Nothing =
  throw MapSnapshotException("This map runtime does not render snapshots")

/**
 * One private static map, an offscreen render session that renders on its native core worker, and a
 * retained reconciler for one [MapSnapshotter]. The snapshotter runs one step at a time.
 */
internal class EngineSnapshotter(private val owner: EngineRuntime) {
  @Volatile private var open = true
  @Volatile private var engine: SnapshotEngine? = null
  @Volatile private var styleBinding: StyleBinding? = null
  @Volatile private var loadedBaseStyleRevision: Long? = null
  @Volatile private var currentDensity = 1f

  /** The first custom source provider exception during the current capture. */
  @Volatile private var providerFailure: Throwable? = null
  private val reconciler = StyleReconciler()

  /**
   * Applies the size and camera of [request] to the engine map and loads [baseStyle] unless the
   * style of [baseStyleRevision] is still loaded. Returns the loaded style.
   */
  suspend fun prepare(
    baseStyle: BaseStyle,
    baseStyleRevision: Long,
    request: MapSnapshotRequest,
  ): StyleBinding {
    val current = ensureEngine(request)
    currentDensity = request.density.density
    configureRequest(current, request)
    val binding = styleBinding
    if (baseStyleRevision == loadedBaseStyleRevision && binding?.isLoaded == true) return binding

    binding?.invalidate()
    styleBinding = null
    loadedBaseStyleRevision = null
    try {
      loadStyle(current, baseStyle)
    } catch (error: Throwable) {
      // A cancelled load can still report its style, which must not satisfy the next load, and a
      // static map without a loaded style holds back the resize that a later request may need.
      current.replace = true
      throw error
    }
    loadedBaseStyleRevision = baseStyleRevision
    return checkNotNull(styleBinding) { "MapLibre reported a loaded style without a binding" }
  }

  /** Applies [projection] (or restores the base style's projection when null) to the style. */
  fun applyProjection(projection: JsonObject?) {
    val binding = checkNotNull(styleBinding) { "A snapshot style has not loaded" }
    reconciler.applyProjection(binding, projection)
  }

  /** Re-applies [request]'s camera and reads the resulting viewport. */
  suspend fun viewport(request: MapSnapshotRequest): Viewport {
    val current = checkNotNull(engine) { "The snapshotter engine map is closed" }
    checkNotNull(styleBinding) { "A snapshot style has not loaded" }
    configureRequest(current, request)
    return readViewport(current, request)
  }

  /**
   * Applies [revision] to the loaded style and waits for the outcome of its writes. Resource
   * commands wait meanwhile, as on a map.
   *
   * @return true if the engine rejected a source, layer, or move, so [revision] should be applied
   *   again.
   */
  suspend fun apply(revision: StyleSnapshot): Boolean {
    val binding = checkNotNull(styleBinding) { "A snapshot style has not loaded" }
    val prepared = reconciler.prepare(binding, revision)
    providerFailure = null
    binding.commandGroup { reconciler.apply(binding, prepared) }
    return reconciler.settle(binding)
  }

  /** Renders the loaded style with the revision that [apply] applied. */
  suspend fun capture(request: MapSnapshotRequest): ImageBitmap {
    checkNotNull(styleBinding) { "A snapshot style has not loaded" }.awaitGeoJsonUpdates()
    val current = checkNotNull(engine) { "The snapshotter engine map is closed" }
    configureRequest(current, request)
    try {
      current.map.requestStillImage().await()
      current.map.drainFrameResults()
      providerFailure?.let { throw it }
      val pixels = current.map.readTexture().await()
      // Conversion visits every pixel, so it stays off main.
      return withContext(Dispatchers.Default) { readImage(pixels, request) }
    } catch (error: Throwable) {
      // A cancelled capture leaves its still image pending, so the next capture needs a new engine.
      if (error is CancellationException) {
        current.replace = true
        throw error
      }
      // Each still image requests failed tiles and glyphs again, but a failed sprite or source
      // keeps
      // failing captures until the style loads again.
      loadedBaseStyleRevision = null
      // A provider's failure is reported before the tile error it causes, so it explains a still
      // image that failed on that tile.
      throw providerFailure ?: error
    }
  }

  /**
   * Called after the active capture was cancelled. A cancelled step leaves a still image pending,
   * so this releases the private map; the next capture creates another.
   */
  suspend fun cancelActiveCapture() {
    val current = engine ?: return
    if (!current.replace) return
    val failures = mutableListOf<Throwable>()
    styleBinding?.invalidate()
    styleBinding = null
    loadedBaseStyleRevision = null
    releaseEngine(failures)
    failures.cleanupResult("Native snapshotter").getOrThrow()
  }

  suspend fun close() {
    if (!open) return
    open = false
    val failures = mutableListOf<Throwable>()
    runCatching { styleBinding?.invalidate() }.exceptionOrNull()?.let(failures::add)
    styleBinding = null
    loadedBaseStyleRevision = null
    releaseEngine(failures)
    failures.cleanupResult("Native snapshotter").getOrThrow()
  }

  private suspend fun releaseEngine(failures: MutableList<Throwable>) {
    val current = engine ?: return
    engine = null
    runCatching { current.close() }.exceptionOrNull()?.let(failures::add)
  }

  private suspend fun ensureEngine(request: MapSnapshotRequest): SnapshotEngine {
    engine?.let { if (!it.replace) return it }
    if (engine != null) {
      val failures = mutableListOf<Throwable>()
      runCatching { styleBinding?.invalidate() }.exceptionOrNull()?.let(failures::add)
      styleBinding = null
      loadedBaseStyleRevision = null
      releaseEngine(failures)
      failures.cleanupResult("Native snapshotter").getOrThrow()
    }
    return SnapshotEngine.create(owner, request.extent()).also { engine = it }
  }

  /**
   * Applies the request's size and scale factor, then its camera, and waits until the map has both.
   */
  private suspend fun configureRequest(current: SnapshotEngine, request: MapSnapshotRequest) {
    val extent = request.extent()
    // The session's resize completes only once the map publishes an update at the new extent,
    // which a static map does only for a loaded style, and a detach waits behind it. So resize
    // only for a new extent. The resize submits the map's resize at once, so the camera command
    // after it observes the new size when it completes.
    if (current.extent != extent) {
      current.extent = extent
      current.map.discarding.resize(extent.toLogicalExtent())
    }
    current.map
      .updateCamera(CameraUpdate(camera = request.cameraPosition.toCameraOptions(EdgeInsets())))
      .await()
  }

  /** The load completes once the style document parses, and fails when it doesn't. */
  private suspend fun loadStyle(current: SnapshotEngine, baseStyle: BaseStyle) {
    try {
      when (baseStyle) {
        is BaseStyle.Uri -> current.map.setStyle(JsonDocument.Url(baseStyle.uri))
        is BaseStyle.Json -> current.map.setStyle(JsonDocument.Text(baseStyle.json))
        UnspecifiedBaseStyle -> error("UnspecifiedBaseStyle is never created")
      }.await()
    } catch (error: MaplibreException) {
      // Only the snapshotter's own close releases the map during a load.
      if (error.status == Status.CANCELLED) throw snapshotterClosedCancellation()
      throw IllegalStateException(
        error.diagnostic.ifBlank { "MapLibre snapshot capture failed" },
        error,
      )
    }
    val contents = LoadedStyleContents.read(current.map)
    styleBinding?.invalidate()
    styleBinding = createStyleBinding(current, contents)
  }

  private suspend fun readViewport(
    current: SnapshotEngine,
    request: MapSnapshotRequest,
  ): Viewport {
    val extent = request.extent()
    // A snapshot is read once and never republished, so its extents are read with its camera.
    val snapshot = current.map.getSnapshot()
    val geometry = snapshot.viewportGeometry(EdgeInsets())
    val (extents, metersPerDpAtCenter) =
      current.map.viewConverterCreate(snapshot.view).use { converter ->
        val info =
          converter.getLocationInfo(
            coordinate = geometry.camera.center.toLatLng(),
            fields = ViewLocationInfoField.METERS_PER_PIXEL,
          )
        MapViewportExtents(unprojectedCorners(converter, geometry.size)) to
          (info.metersPerPixel ?: 0.0)
      }
    check(
      geometry.size.width.value.toInt() == extent.width &&
        geometry.size.height.value.toInt() == extent.height,
    ) {
      "The snapshot map reported a ${geometry.size} viewport, expected " +
        "${extent.width}x${extent.height} logical pixels"
    }
    return Viewport(
        cameraPosition = geometry.camera,
        size = geometry.size,
        visibleBounds = extents.bounds,
        visibleRegion = extents.region,
        metersPerDpAtCenter = metersPerDpAtCenter,
        northDirection = geometry.northDirection,
      )
      .withProjection(MapViewProjection(current.map, snapshot.view))
  }

  private fun createStyleBinding(
    current: SnapshotEngine,
    contents: LoadedStyleContents,
  ): StyleBinding =
    StyleBinding(
      map = current.map,
      owner = owner,
      contents = contents,
      sessionOpen = { open && engine === current },
      isRenderReady = { true },
      getScale = { currentDensity },
      customTileFailed = { error ->
        if (providerFailure == null) providerFailure = error.asProviderFailure()
      },
    )

  private fun readImage(
    readback: TextureReadbackResult,
    request: MapSnapshotRequest,
  ): ImageBitmap {
    val expected = request.extent()
    val info = readback.info
    val width = info.width.toInt()
    val height = info.height.toInt()
    val stride = info.stride.toInt()
    val bytes = readback.data
    check(width == expected.physicalWidth && height == expected.physicalHeight) {
      "Snapshot readback was ${width}x$height, expected " +
        "${expected.physicalWidth}x${expected.physicalHeight}"
    }
    val transparent = request.transparent
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
      for (x in 0 until width) {
        val source = y * stride + x * 4
        val alpha = bytes[source + 3].toInt() and 0xff
        val red = unpremultiplyChannel(bytes[source].toInt() and 0xff, alpha)
        val green = unpremultiplyChannel(bytes[source + 1].toInt() and 0xff, alpha)
        val blue = unpremultiplyChannel(bytes[source + 2].toInt() and 0xff, alpha)
        pixels[y * width + x] =
          if (transparent) {
            (alpha shl 24) or (red shl 16) or (green shl 8) or blue
          } else {
            val inverse = 255 - alpha
            (0xff shl 24) or
              ((red * alpha / 255 + inverse) shl 16) or
              ((green * alpha / 255 + inverse) shl 8) or
              (blue * alpha / 255 + inverse)
          }
      }
    }
    return pixels.toImageBitmap(width, height)
  }
}

/** A static map and the offscreen render target it renders into. */
private class SnapshotEngine
private constructor(
  private val owner: EngineRuntime,
  val map: MapHandle,
  /** The extent the target last sized to. */
  @Volatile var extent: MapExtent,
) : EngineRuntime.MapChild {
  @Volatile private var targetAttached = false

  /**
   * Whether a style load failed or a step was cancelled, so the next capture needs a new engine.
   */
  @Volatile var replace = false

  /** The map reports no events: its style loads report through their completions. */
  override fun onEvent(event: RuntimeEvent) = Unit

  suspend fun close() =
    withContext(NonCancellable) {
      val failures = mutableListOf<Throwable>()
      if (targetAttached) {
        runCatching { map.detachTarget().await() }.exceptionOrNull()?.let(failures::add)
      }
      owner.unregister(map)
      runCatching { map.release().await() }.exceptionOrNull()?.let(failures::add)
      failures.cleanupResult("Native snapshotter").getOrThrow()
    }

  companion object {
    suspend fun create(
      owner: EngineRuntime,
      extent: MapExtent,
    ): SnapshotEngine {
      val runtime = owner.awaitRuntime()
      val map =
        runtime.createMap(
          MapCreateOptions(
            initialExtent = extent.toLogicalExtent(),
            mapMode = MapMode.STATIC,
            eventMask = RuntimeEventFlag.NONE,
          ),
        )
      val engine = SnapshotEngine(owner, map, extent)
      try {
        check(owner.register(map, engine)) { "The map runtime is closed" }
        // The attach waits for the map to be ready, and creates an offscreen device of its own.
        engine.targetAttached = true
        map
          .attachTarget(
            RenderTarget.Offscreen(OffscreenTarget(extent.toLogicalSize())),
            options = RenderAttachOptions(driver = RenderDriverKind.CORE_WORKER),
          )
          .await()
        return engine
      } catch (error: Throwable) {
        runCatching { engine.close() }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
      }
    }
  }
}
