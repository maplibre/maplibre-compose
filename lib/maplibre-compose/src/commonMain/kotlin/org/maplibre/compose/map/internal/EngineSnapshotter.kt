package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.ImageBitmap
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
import org.maplibre.compose.style.toFallbackFontFacesJson
import org.maplibre.nativeffi.CameraUpdate
import org.maplibre.nativeffi.JsonDocument
import org.maplibre.nativeffi.MapCreateOptions
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapMode
import org.maplibre.nativeffi.MapOptions
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.OffscreenTarget
import org.maplibre.nativeffi.PitchLimit as FfiPitchLimit
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.RenderDriverKind
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventFlag
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.TextureReadbackResult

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
 * retained reconciler for one [MapSnapshotter]. Confined to main and serialized by the snapshotter.
 */
internal class EngineSnapshotter(private val owner: EngineRuntime) : EngineRuntime.MapChild {
  private var open = true
  private var map: MapHandle? = null
  private var targetAttached = false
  private var currentExtent: MapExtent? = null
  private var currentTextLanguage: String? = null
  private var replaceEngine = false
  private var styleBinding: StyleBinding? = null
  private var loadedBaseStyleRevision: Long? = null
  private var currentDensity = 1f

  /** The first custom source provider exception during the current capture. */
  private var providerFailure: Throwable? = null
  private val reconciler = StyleReconciler()

  /** The map reports no events: its style loads report through their completions. */
  override fun onEvent(event: RuntimeEvent) = Unit

  /**
   * Applies the size and camera of [request] to the engine map and loads [baseStyle] unless the
   * style of [baseStyleRevision] is still loaded. Returns the loaded style.
   */
  suspend fun prepare(
    baseStyle: BaseStyle,
    baseStyleRevision: Long,
    request: MapSnapshotRequest,
  ): StyleBinding {
    val currentMap = ensureMap(request)
    currentDensity = request.density.density
    configureRequest(currentMap, request)
    val binding = styleBinding
    if (baseStyleRevision == loadedBaseStyleRevision && binding?.isLoaded == true) return binding

    binding?.invalidate()
    styleBinding = null
    loadedBaseStyleRevision = null
    try {
      loadStyle(currentMap, baseStyle)
    } catch (error: Throwable) {
      // A cancelled load can still report its style, which must not satisfy the next load, and a
      // static map without a loaded style holds back the resize that a later request may need.
      replaceEngine = true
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

  /** Re-applies [request]'s camera after projection changes and reads the resulting viewport. */
  suspend fun viewport(request: MapSnapshotRequest): Viewport {
    val currentMap = checkNotNull(map) { "The snapshotter engine map is closed" }
    checkNotNull(styleBinding) { "A snapshot style has not loaded" }
    configureRequest(currentMap, request)
    return readViewport(currentMap, request)
  }

  /** Applies [revision] to the loaded style and waits for its structural commands to settle. */
  suspend fun apply(revision: StyleSnapshot) {
    val binding = checkNotNull(styleBinding) { "A snapshot style has not loaded" }
    val prepared = reconciler.prepare(binding, revision)
    providerFailure = null
    val commands = binding.commandGroup { reconciler.apply(binding, prepared) }
    reconciler.awaitCommands(commands)
  }

  /** Renders the loaded style with the revision that [apply] applied. */
  suspend fun capture(request: MapSnapshotRequest): ImageBitmap {
    checkNotNull(styleBinding) { "A snapshot style has not loaded" }.awaitGeoJsonUpdates()
    val currentMap = checkNotNull(map) { "The snapshotter engine map is closed" }
    configureRequest(currentMap, request)
    try {
      currentMap.requestStillImage().await()
      currentMap.drainFrameResults()
      providerFailure?.let { throw it }
      val pixels = currentMap.readTexture().await()
      // Conversion visits every pixel, so it stays off main.
      return withContext(Dispatchers.Default) { readImage(pixels, request) }
    } catch (error: Throwable) {
      // A cancelled capture leaves its still image pending, so the next capture needs a new map.
      if (error is CancellationException) {
        replaceEngine = true
        throw error
      }
      // Each still image requests failed tiles and glyphs again, but a failed sprite or source
      // keeps failing captures until the style loads again.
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
    if (map == null || !replaceEngine) return
    releaseMap()
  }

  suspend fun close() {
    if (!open) return
    open = false
    releaseMap()
  }

  private suspend fun releaseMap() {
    val failures = mutableListOf<Throwable>()
    runCatching { styleBinding?.invalidate() }.exceptionOrNull()?.let(failures::add)
    styleBinding = null
    loadedBaseStyleRevision = null
    currentExtent = null
    currentTextLanguage = null
    replaceEngine = false
    val currentMap = map.also { map = null }
    val attached = targetAttached.also { targetAttached = false }
    if (currentMap != null) {
      withContext(NonCancellable) {
        if (attached) {
          runCatching { currentMap.detachTarget().await() }.exceptionOrNull()?.let(failures::add)
        }
        owner.unregister(currentMap)
        runCatching { currentMap.release().await() }.exceptionOrNull()?.let(failures::add)
      }
    }
    failures.cleanupResult("Native snapshotter").getOrThrow()
  }

  private suspend fun ensureMap(request: MapSnapshotRequest): MapHandle {
    val requestedTextLanguage = request.textLocale.toEngineTextLanguage()
    map?.let { if (!replaceEngine && currentTextLanguage == requestedTextLanguage) return it }
    if (map != null) releaseMap()
    val extent = request.extent()
    val runtime = owner.awaitRuntime()
    val created =
      runtime.createMap(
        MapCreateOptions(
          initialExtent = extent.toLogicalExtent(),
          mapMode = MapMode.STATIC,
          eventMask = RuntimeEventFlag.NONE,
          fallbackFontFaces = owner.options.fallbackFontFaces.toFallbackFontFacesJson(),
          textLanguage = requestedTextLanguage,
        ),
      )
    map = created
    currentExtent = extent
    currentTextLanguage = requestedTextLanguage
    try {
      check(owner.register(created, this)) { "The map runtime is closed" }
      targetAttached = true
      created
        .attachTarget(
          RenderTarget.Offscreen(OffscreenTarget(extent.toLogicalSize())),
          options = RenderAttachOptions(driver = RenderDriverKind.CORE_WORKER),
        )
        .await()
      // A request's camera is exact, so lift the engine's default pitch limit.
      created.setOptions(MapOptions(maxPitch = FfiPitchLimit.Fixed(MaxSnapshotPitch))).await()
      return created
    } catch (error: Throwable) {
      runCatching { releaseMap() }.exceptionOrNull()?.let(error::addSuppressed)
      throw error
    }
  }

  /**
   * Applies the request's size and scale factor, then its camera, and waits until the map has both.
   */
  private suspend fun configureRequest(currentMap: MapHandle, request: MapSnapshotRequest) {
    val extent = request.extent()
    // The session's resize completes only once the map publishes an update at the new extent,
    // which a static map does only for a loaded style, and a detach waits behind it. So resize
    // only for a new extent. The resize submits the map's resize at once, so the camera command
    // after it observes the new size when it completes.
    if (currentExtent != extent) {
      currentExtent = extent
      currentMap.discarding.resize(extent.toLogicalExtent())
    }
    currentMap.updateCamera(CameraUpdate(camera = request.cameraPosition.toCameraOptions())).await()
  }

  /** The load completes once the style document parses, and fails when it doesn't. */
  private suspend fun loadStyle(currentMap: MapHandle, baseStyle: BaseStyle) {
    try {
      when (baseStyle) {
        is BaseStyle.Uri -> currentMap.setStyle(JsonDocument.Url(baseStyle.uri))
        is BaseStyle.Json -> currentMap.setStyle(JsonDocument.Text(baseStyle.json))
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
    val contents = LoadedStyleContents.read(currentMap)
    styleBinding?.invalidate()
    styleBinding =
      StyleBinding(
        map = currentMap,
        owner = owner,
        contents = contents,
        sessionOpen = { open && map === currentMap },
        isRenderReady = { true },
        getScale = { currentDensity },
        customTileFailed = { error ->
          if (providerFailure == null) providerFailure = error.asProviderFailure()
        },
      )
  }

  private suspend fun readViewport(
    currentMap: MapHandle,
    request: MapSnapshotRequest,
  ): Viewport {
    val extent = request.extent()
    val snapshot = currentMap.getSnapshot()
    val geometry = snapshot.viewportGeometry()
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
        northDirection = geometry.northDirection,
        insets = geometry.insets.toDpPadding(),
        transformKey = snapshot.view,
      )
      .withProjection(
        MapViewProjection(currentMap, snapshot.view, globeRendering = snapshot.globeRendering),
      )
  }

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

/** The largest pitch [org.maplibre.compose.camera.PitchLimit] accepts. */
private const val MaxSnapshotPitch = 180.0
