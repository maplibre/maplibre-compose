package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.CameraAnchor
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.internal.CameraCommandGuard
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.compose.camera.internal.runCameraCommand
import org.maplibre.compose.camera.resolveScreenPoint
import org.maplibre.compose.camera.toDpPadding
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.interaction.internal.GestureInputTarget
import org.maplibre.compose.interaction.internal.GestureSlops
import org.maplibre.compose.interaction.internal.toFfi
import org.maplibre.compose.internal.withRedactedUrls
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapHandleScope
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.map.TileLodOptions
import org.maplibre.compose.map.addCleanupFailure
import org.maplibre.compose.map.cleanupResult
import org.maplibre.compose.map.extent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.UnspecifiedBaseStyle
import org.maplibre.compose.style.internal.LoadedStyleContents
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleLoadTracker
import org.maplibre.compose.style.internal.StylePresentation
import org.maplibre.compose.style.internal.StyleReconciler
import org.maplibre.compose.style.internal.StyleRequestId
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.nativeffi.AnimationOptions
import org.maplibre.nativeffi.CameraChangePartFlag
import org.maplibre.nativeffi.CameraChangeSource
import org.maplibre.nativeffi.CameraFitArea
import org.maplibre.nativeffi.CameraFitCoordinates
import org.maplibre.nativeffi.CameraFitOptions
import org.maplibre.nativeffi.CameraFitUpdate
import org.maplibre.nativeffi.CameraOptions
import org.maplibre.nativeffi.CameraTransitionEnd
import org.maplibre.nativeffi.CameraTransitionOutcome
import org.maplibre.nativeffi.CameraUpdate as FfiCameraUpdate
import org.maplibre.nativeffi.CameraUpdateMode
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.ConstrainMode
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureRecognizerHandle
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.JsonDocument
import org.maplibre.nativeffi.LogicalExtent
import org.maplibre.nativeffi.MapCreateOptions
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.MapOptions
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderedFeature
import org.maplibre.nativeffi.RenderedQueryGeometry
import org.maplibre.nativeffi.RuntimeEvent
import org.maplibre.nativeffi.RuntimeEventFlag
import org.maplibre.nativeffi.RuntimeEventPayload
import org.maplibre.nativeffi.RuntimeEventType
import org.maplibre.nativeffi.ScreenBox
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.UnitBezier
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.toJson

/** The events [MapSession.handleEvent] consumes. */
private val HandledMapEvents: RuntimeEventFlag =
  RuntimeEventFlag.MAP_IDLE or
    RuntimeEventFlag.MAP_SOURCE_CHANGED or
    RuntimeEventFlag.MAP_CAMERA_WILL_CHANGE or
    RuntimeEventFlag.MAP_CAMERA_IS_CHANGING or
    RuntimeEventFlag.MAP_CAMERA_DID_CHANGE or
    RuntimeEventFlag.MAP_RENDER_ERROR or
    RuntimeEventFlag.MAP_RENDER_FRAME_FINISHED or
    RuntimeEventFlag.MAP_STYLE_IMAGE_MISSING

/**
 * One logical MapLibre Native map. Commands and event delivery run on main; native orders the
 * commands. The render session belongs to the host's graphics thread. NonWebPresentationController
 * owns that attachment and MapViewport reads camera and extent snapshots.
 */
internal class MapSession(
  private val lifecycleAuthority: MapLifecycleAuthority,
  callbacks: MapSessionCallbacks,
  renderBackend: MapRenderBackend,
  scaleFactor: Double = 1.0,
  internal var layoutDirection: LayoutDirection,
  private val owner: EngineRuntime,
) : MapRenderer, GestureInputTarget {

  internal var callbacks: MapSessionCallbacks = callbacks
  internal var durableCallbacks: MapSessionCallbacks = EmptyMapSessionCallbacks
  @Volatile private var closing = false
  private val closure = CompletableDeferred<Result<Unit>>()
  private var attaching: CompletableDeferred<Result<Unit>>? = null
  private val attachJobs = mutableListOf<Job>()
  private var lastDetach: CompletableDeferred<Result<Unit>>? = null
  @Volatile private var presentationActive = false

  override var backend: MapRenderBackend = renderBackend
    private set

  internal var scaleFactor: Double = scaleFactor
    private set

  internal fun setScaleFactor(value: Double) {
    if (scaleFactor == value) return
    scaleFactor = value
    styleBinding?.let { styleReconciler.resyncImagesForScale(it) }
  }

  /** The map, once created and until destroyed. */
  @Volatile private var map: MapHandle? = null

  /** Test seam: the map, once created and until destroyed. */
  internal val mapForTest: MapHandle?
    get() = map

  /** Test seam: the host session the map presents into, if any. */
  internal val presentationHostForTest: MapHostSession?
    get() = presentation.host

  private val viewport = MapViewport()

  /** Test seam: the viewport cache owned by this session. */
  internal val viewportForTest: MapViewport
    get() = viewport

  internal val presentation: MapPresentationController =
    createPresentationController(
      backend = backend,
      isClosing = { lifecycleAuthority.isClosed || isClosing },
      canRender = { !isClosing && presentationActive },
      viewport = viewport,
      onAttached = {
        owner.postToMain {
          val map = map ?: return@postToMain
          if (isClosing || !presentationActive) return@postToMain
          viewport.attach(map)
          cameraTransitions.viewportChanged(viewport.size)
          applyViewportInsets(map)
          lifecycleAuthority.attachments.synchronizeCamera(this)
        }
      },
    )

  private val cameraTransitions =
    CameraTransitions(
      postToMain = owner::postToMain,
      onRest = {
        if (presentationActive) lifecycleAuthority.attachments.synchronizeCameraMotion(this)
      },
    )

  internal val canPresentFrames: Boolean
    get() = styleLoadTracker.presentation != StylePresentation.Hidden

  private var failureReported = false

  private var requestedStyle: BaseStyle? = null
  private val styleLoadTracker = StyleLoadTracker()

  /** The style request whose load command has not completed yet. Main only. */
  private var loadingStyleRequest: StyleRequestId? = null
  private var styleCommandGroupOpen = false

  /** The map's gesture recognizer, while the map exists. Main only. */
  private var recognizer: GestureRecognizerHandle? = null
  private var gestureSlops: GestureSlops? = null

  /** What the recognizer's options were last made from. */
  private var gestureOptionsSource: Pair<GestureOptions, GestureSlops?>? = null
  private val gestureClock = TimeSource.Monotonic.markNow()
  private var lastGestureTime = 0.0

  /** Whether the snapshot last reported a gesture, including its glide. Main only. */
  private var gestureReported = false

  private var styleBinding: StyleBinding? = null

  /** Monotonic generation of main-thread terrain writes, guarding async clears and readbacks. */
  private var terrainStateGeneration = 0L

  /**
   * Missing images that the engine reported while the current style request had no binding yet,
   * with each event's generation. MapLibre asks for a missing image once, then lays the tile out
   * without it and asks again only for a new tile, so these are replayed once the binding is
   * published. Main only.
   */
  private val pendingMissingImages = mutableListOf<Pair<String, ULong>>()

  private val styleReconciler = StyleReconciler()

  internal val loadedStyleIdentity
    get() = styleBinding?.identity

  private suspend fun createStyleBinding(map: MapHandle): StyleBinding =
    StyleBinding(
      map = map,
      owner = owner,
      contents = LoadedStyleContents.read(map),
      sessionOpen = { !isClosing },
      isRenderReady = { presentation.isReady },
      sourceDataFailed = { bindingIdentity, sourceId, error ->
        owner.postToMain {
          if (styleBinding?.identity === bindingIdentity) {
            callbacks.onEvent(this, MapEvent.SourceDataFailed(sourceId, error))
          }
        }
      },
      getScale = { scaleFactor.toFloat() },
      onTerrainWriteStart = { enabled ->
        val token = ++terrainStateGeneration
        if (enabled) viewport.setTerrainActive(true)
        token
      },
      onTerrainClearComplete = { token ->
        if (token == terrainStateGeneration) viewport.setTerrainActive(false)
      },
      onTerrainWriteFailed = { token ->
        if (token == terrainStateGeneration && !isClosing && this.map === map) {
          reconcileTerrainState(map, token)
        }
      },
    )

  @Volatile
  override var maximumFps: Int? = null
    private set

  private var cameraConstraints: CameraConstraints? = null
  private var gestureSettings: GestureOptions = GestureOptions.Standard
  private var renderSettings: RenderOptions = RenderOptions.Standard

  // region host surface lifecycle

  override fun onSurfaceAvailable(session: MapHostSession) =
    presentation.onSurfaceAvailable(session)

  override fun onSurfaceChanged(extent: MapExtent) = presentation.requestRender()

  internal fun requestRender(force: Boolean = false) = presentation.requestRender(force)

  override fun onSurfaceLost(session: MapHostSession) {
    presentation.onSurfaceLost(session)
  }

  override fun onTargetLost(session: MapHostSession) = presentation.releaseTarget(session)

  private fun mapForRendering(): MapHandle? {
    if (isClosing) return null
    owner.failure?.let { error ->
      if (!failureReported) {
        failureReported = true
        close()
        throw IllegalStateException("The MapLibre map runtime failed", error)
      }
      return null
    }
    if (styleLoadTracker.presentation == StylePresentation.Retained) return null
    return map
  }

  override fun updateSurface(host: MapHostSession, target: MapRenderTarget) {
    val map = mapForRendering() ?: return
    presentation.updateSurface(host, map, target)
  }

  override fun render(
    host: MapHostSession,
    frame: MapFrame,
    captureProjection: Boolean,
  ): FrameResult {
    val map = mapForRendering() ?: return FrameResult.AwaitUpdate
    return presentation.render(host, map, frame, captureProjection)
  }

  override fun presentFrame(
    projection: MapFrameProjection?,
    destination: MapDestination,
    scaleFactor: Double,
  ) = viewport.presentFrame(projection, destination, scaleFactor)

  override fun presentationAnchor(extent: MapExtent) = viewport.presentationAnchor(extent)

  internal val isClosing: Boolean
    get() = closing

  /** Requests cleanup; [awaitClosed] waits for it. Callable from any thread. */
  override fun close() = owner.postToMain {
    if (closing) return@postToMain
    closing = true
    val reason = CancellationException("The map state is closed")
    attachJobs.forEach { it.cancel(reason) }
    attachJobs.clear()
    lifecycleAuthority.sessionClosing(this)
    owner.launchOnMain {
      val failures = mutableListOf<Throwable>()
      attaching
        ?.await()
        ?.exceptionOrNull()
        ?.takeUnless { it is CancellationException }
        ?.let(failures::addCleanupFailure)
      runCatching { detachPresentation() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      runCatching { stopMap() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      runCatching { map?.discarding?.cancelCameraTransitions() }
        .exceptionOrNull()
        ?.let(failures::addCleanupFailure)
      runCatching { retireOwnerState() }.exceptionOrNull()?.let(failures::addCleanupFailure)
      closure.complete(failures.cleanupResult("Map"))
    }
  }

  suspend fun awaitClosed() = closure.await().getOrThrow()

  private fun isCurrentStyleRequest(request: StyleRequestId): Boolean =
    !isClosing && request === styleLoadTracker.requestId

  internal fun preparePresentation() {
    styleLoadTracker.resetPresentation()
  }

  internal val isPresentationPublished: Boolean
    get() = lifecycleAuthority.acceptsPresentation(this)

  internal fun beginPresentationAttachment(
    renderBackend: MapRenderBackend = backend,
    density: Double = scaleFactor,
  ): Boolean {
    if (isClosing || !lifecycleAuthority.selectSessionForPresentation(this)) return false
    beginAttach(renderBackend, density)
    return true
  }

  private fun beginAttach(renderBackend: MapRenderBackend, density: Double) {
    if (attaching != null) return
    val completion = CompletableDeferred<Result<Unit>>()
    attaching = completion
    val precedingDetach = lastDetach
    val job = owner.launchOnMain {
      completion.complete(
        runCatching {
          precedingDetach?.await()?.getOrThrow()
          if (isClosing) throw CancellationException("The map state is closed")
          backend = renderBackend
          presentation.backend = renderBackend
          setScaleFactor(density)
          if (map == null) createMap()
          presentationActive = true
          presentation.resume()
        },
      )
    }
    job.invokeOnCompletion { error ->
      if (!completion.isCompleted) {
        completion.complete(
          Result.failure(error ?: CancellationException("The map state is closed")),
        )
      }
    }
    attachJobs.removeAll { it.isCompleted }
    attachJobs += job
  }

  suspend fun attachPresentation(
    renderBackend: MapRenderBackend = backend,
    density: Double = scaleFactor,
  ) {
    if (isClosing) throw CancellationException("The map state is closed")
    beginAttach(renderBackend, density)
    checkNotNull(attaching).await().getOrThrow()
    if (isClosing || !presentationActive) throw CancellationException("The presentation ended")
  }

  internal fun publishRetainedStyle() {
    // The installed binding stays after a replacement is requested, and after that replacement
    // fails. Only the current request's style is republished.
    styleBinding?.takeIf { it.isLoaded }?.let { callbacks.onStyleChanged(this, it) }
  }

  /**
   * Ends the current presentation. From here on the engine reports to the map state's durable
   * callbacks; the next presentation installs its own after it attaches.
   */
  suspend fun detachPresentation() {
    callbacks = durableCallbacks
    val pendingAttach = attaching
    attaching = null
    presentationActive = false
    val completion = CompletableDeferred<Result<Unit>>()
    val previous = lastDetach
    lastDetach = completion
    owner.launchOnMain {
      completion.complete(
        runCatching {
          previous?.await()?.getOrThrow()
          pendingAttach?.await()
          map?.cancelCameraTransitions()?.await()
          viewport.detach()
          presentationActive = false
          presentation.release()
        },
      )
    }
    completion.await().getOrThrow()
  }

  private suspend fun createMap() {
    val runtime = owner.awaitRuntime()
    val created =
      runtime.createMap(
        MapCreateOptions(
          // Bootstrap extent until a render target applies its own size and scale factor.
          initialExtent = LogicalExtent(1u, 1u, scaleFactor),
          eventMask = HandledMapEvents,
        ),
      )
    try {
      check(owner.register(created, child)) { "The map runtime is closed" }
      created.ready.await()
      this@MapSession.map = created
      recognizer = created.gestureRecognizerCreate(null)
      gestureOptionsSource = null
    } catch (error: Throwable) {
      this@MapSession.map = null
      owner.unregister(created)
      withContext(NonCancellable) {
        runCatching { created.release().await() }.exceptionOrNull()?.let(error::addSuppressed)
      }
      throw error
    }
    val initialGlobePanMode =
      gestureSettings.pan.globeMode.takeIf { it != GestureOptions.Standard.pan.globeMode }
    val initialElasticity =
      gestureSettings
        .takeIf { it.elasticityDiffersFrom(GestureOptions.Standard) }
        ?.toFfiElasticity()
    val initialTileLod = renderSettings.tileLod.takeIf { it != TileLodOptions.Standard }
    val initialProjection =
      renderSettings.cameraProjection.takeIf { it != CameraProjection.Perspective }
    val initialPlacementTransitions = renderSettings.placementTransitions.takeIf { !it }
    if (
      cameraConstraints != null ||
        initialGlobePanMode != null ||
        initialElasticity != null ||
        initialTileLod != null ||
        initialProjection != null ||
        initialPlacementTransitions != null
    ) {
      created.applyMapOptions(
        mapOptions(
          constraints = cameraConstraints,
          globePanMode = initialGlobePanMode,
          elasticity = initialElasticity,
          tileLod = initialTileLod,
          cameraProjection = initialProjection,
          placementTransitions = initialPlacementTransitions,
        ),
        projectionChanged = initialProjection != null,
      )
    }
    viewport.prepareCamera(requestedCamera)?.let { created.discarding.updateCamera(it) }

    requestedStyle?.let { applyRequestedStyle(created, it, styleLoadTracker.requestId) }
    presentation.requestRender()
  }

  /** MapLibre refuses to release a map that still has a render target attached. */
  internal suspend fun stopMap(keepHost: Boolean = false) {
    viewport.detach()
    if (styleBinding != null) {
      lifecycleAuthority.postToMain { callbacks.onStyleChanged(this, null) }
    }
    styleBinding?.invalidate()
    styleBinding = null
    pendingMissingImages.clear()
    loadingStyleRequest = null
    styleLoadTracker.engineBecameUnavailable()
    // A frame queued behind this release sees the session closing in ensureAttached.
    presentation.release(keepHost = keepHost)
    viewport.retire()
    val stopping = map.also { map = null }
    recognizer?.dispose()
    recognizer = null
    styleCommandGroupOpen = false
    try {
      if (stopping != null) {
        owner.unregister(stopping)
        withContext(NonCancellable) {
          try {
            stopping.release().await()
          } catch (error: MaplibreException) {
            // A render session that failed to detach keeps the map alive; disposal lets it go
            // once the session retires.
            if (error.status != Status.INVALID_STATE) throw error
            stopping.dispose()
          }
        }
      }
    } finally {
      retireOwnerState()
    }
  }

  /** Only after the map is unregistered, so events no longer visit this state. */
  private fun retireOwnerState() {
    viewport.retire()
    if (gestureReported) reportGestureActive(false)
  }

  // endregion

  // region main-thread events

  private val child =
    object : EngineRuntime.MapChild {
      override fun onEvent(event: RuntimeEvent) {
        val map = map ?: return
        handleEvent(map, event)
      }
    }

  /** Runs on main, as do the callbacks it makes. */
  private fun handleEvent(map: MapHandle, event: RuntimeEvent) {
    when (event.type) {
      RuntimeEventType.MAP_IDLE -> {
        // A glide that moves nothing raises no camera event.
        if (gestureReported) {
          refreshViewport(map)
          if (!viewport.gestureInProgress) reportGestureActive(false)
        }
        callbacks.onEvent(this, MapEvent.Idle)
      }

      RuntimeEventType.MAP_SOURCE_CHANGED -> {
        val changed = event.payload as? RuntimeEventPayload.SourceChanged ?: return
        if (styleBinding?.isLoaded == true)
          callbacks.onStyleSourcesChanged(this, changed.value.sourceId)
      }

      // A snapshot read after an event includes its transform change. Older events in the
      // same batch reuse the projection from that snapshot generation.
      RuntimeEventType.MAP_CAMERA_WILL_CHANGE,
      RuntimeEventType.MAP_CAMERA_IS_CHANGING,
      RuntimeEventType.MAP_CAMERA_DID_CHANGE -> {
        if (event.generation > viewport.generation) refreshViewport(map)
        // The start is reported before the gesture's first camera event, and the end after the
        // last one of its glide.
        val change = (event.payload as? RuntimeEventPayload.CameraChange)?.value
        val gesturing =
          change?.source == CameraChangeSource.GESTURE ||
            change?.source == CameraChangeSource.MOMENTUM ||
            viewport.gestureInProgress
        if (gesturing && !gestureReported) reportGestureActive(true)
        if (gesturing && presentationActive && change != null) {
          val moved = change.parts.toCameraComponents()
          if (moved.isNotEmpty()) callbacks.onGestureMoved(this, moved)
        }
        if (presentationActive) {
          lifecycleAuthority.attachments.synchronizeCameraMotion(
            this,
            started = event.type == RuntimeEventType.MAP_CAMERA_WILL_CHANGE,
          )
          if (callbacks.hasEventSubscribers) {
            event.toMapEvent()?.let { callbacks.onEvent(this, it) }
          }
        }
        if (!gesturing && gestureReported) reportGestureActive(false)
      }

      RuntimeEventType.MAP_RENDER_FRAME_FINISHED ->
        if (presentationActive && callbacks.hasEventSubscribers) {
          event.toMapEvent()?.let { callbacks.onEvent(this, it) }
        }

      RuntimeEventType.MAP_RENDER_ERROR ->
        MapLog.e { "MapLibre render error: ${event.message.ifBlank { "unknown" }}" }

      // MapLibre lays out again each tile that missed an image once it is added, so a resolution
      // that finishes after this batch still reaches a later frame.
      RuntimeEventType.MAP_STYLE_IMAGE_MISSING -> {
        val imageId = (event.payload as? RuntimeEventPayload.StyleImage)?.value?.imageId ?: return
        when {
          styleBinding?.isLoaded == true -> callbacks.resolveMissingImage(this, imageId)
          // The style parsed, but its binding waits for the load's completion.
          loadingStyleRequest != null -> pendingMissingImages.add(imageId to event.generation)
        }
      }

      // Event types are open value classes, so an FFI upgrade can add one this build has never
      // seen. Types this session does not select are never queued.
      else -> MapLog.d { "Unrecognized MapLibre event type ${event.type}" }
    }
  }

  private fun applyViewportInsets(map: MapHandle) {
    val update = viewport.applyInsets { cameraTransitions.cancelAnchor() } ?: return
    map.discarding.updateCamera(update)
  }

  private fun refreshViewport(map: MapHandle) {
    val previousSize = viewport.size
    if (!viewport.refresh(map)) return
    if (viewport.size != previousSize) cameraTransitions.viewportChanged(viewport.size)
    if (presentationActive && viewport.hasViewport)
      lifecycleAuthority.attachments.synchronizeCamera(this)
  }

  // endregion

  // region map commands

  fun setBaseStyle(style: BaseStyle) {
    if (style == requestedStyle) return
    requestedStyle = style
    val request = styleLoadTracker.request()
    // Native surfaces present from parked demands, independently of the host's render gate.
    if (styleLoadTracker.presentation == StylePresentation.Retained && !styleCommandGroupOpen) {
      map?.discarding?.beginCommandGroup()
      styleCommandGroupOpen = map != null
    }
    styleBinding?.invalidate()
    // Disposes the composition holding the old style's sources and layers, which would otherwise
    // be validated against the base layers being replaced.
    if (map != null) callbacks.onStyleChanged(this, null)
    // Invalidation calls application code. A nested assignment owns the newer request.
    if (styleLoadTracker.requestId !== request || isClosing) return
    map?.let { applyRequestedStyle(it, style, request) }
  }

  /**
   * Applies a style-composition revision: submits its writes on main, then waits for their outcome.
   * [MapSessionCallbacks.onStyleReady] reports initial readiness.
   *
   * @return true if the engine rejected a source, layer, or move, so the latest revision should be
   *   applied again.
   */
  suspend fun reconcileStyleRevision(revision: StyleSnapshot): Boolean {
    val binding = checkNotNull(styleBinding)
    try {
      val prepared = styleReconciler.prepare(binding, revision)
      binding.commandGroup { styleReconciler.apply(binding, prepared) }
      val rejected = styleReconciler.settle(binding)
      if (styleBinding === binding && !styleLoadTracker.contentReady) {
        val previousPresentation = styleLoadTracker.presentation
        val ready = styleLoadTracker.reconciled(binding.identity)
        finishStyleCommandGroup()
        if (
          previousPresentation != StylePresentation.Live &&
            styleLoadTracker.presentation == StylePresentation.Live
        ) {
          presentation.requestRender()
        }
        // Delivered as its own main task, so a failing callback does not fail the reconciliation.
        if (ready) owner.postToMain { if (styleBinding === binding) callbacks.onStyleReady(this) }
      }
      return rejected
    } catch (error: CancellationException) {
      throw error
    } catch (error: Throwable) {
      styleLoadTracker.failed(binding.identity)
      if (styleBinding === binding) finishStyleCommandGroup()
      throw error
    }
  }

  /**
   * Loads [style] for [request]. The load command completes once the style document parses, after
   * the events it raised, so its success creates the binding and its failure reports the style
   * failed. A newer style load cancels it.
   */
  private fun applyRequestedStyle(map: MapHandle, style: BaseStyle, request: StyleRequestId) {
    if (isClosing) return
    pendingMissingImages.clear()
    loadingStyleRequest = null
    val submitted =
      try {
        styleBinding?.invalidate()
        when (style) {
          is BaseStyle.Uri -> map.setStyle(JsonDocument.Url(style.uri))
          is BaseStyle.Json -> map.setStyle(JsonDocument.Text(style.json))
          UnspecifiedBaseStyle -> error("UnspecifiedBaseStyle is never created")
        }
      } catch (error: MaplibreException) {
        styleRequestFailed(request, style, error.styleFailureReason(), error)
        return
      }
    loadingStyleRequest = request
    val loaded = owner.inEventOrder(submitted)
    owner.launchOnMain {
      val completion =
        try {
          loaded.await()
        } catch (error: Throwable) {
          if (error is CancellationException) throw error
          if (loadingStyleRequest === request) loadingStyleRequest = null
          // A cancelled load was superseded by a newer one, or ended with the map.
          val cancelled = (error as? MaplibreException)?.status == Status.CANCELLED
          if (!cancelled && isCurrentStyleRequest(request))
            styleRequestFailed(request, style, error.styleFailureReason(), error)
          return@launchOnMain
        }
      if (!isCurrentStyleRequest(request) || this.map !== map) {
        if (loadingStyleRequest === request) loadingStyleRequest = null
        return@launchOnMain
      }
      // Reading the loaded style suspends, and the images it misses meanwhile still wait for the
      // binding, so the load stays pending until the binding exists.
      val terrainToken = ++terrainStateGeneration
      val binding = createStyleBinding(map)
      if (loadingStyleRequest === request) loadingStyleRequest = null
      if (!isCurrentStyleRequest(request) || !styleLoadTracker.loaded(request, binding.identity)) {
        binding.invalidate()
        return@launchOnMain
      }
      styleBinding?.invalidate()
      styleBinding = binding
      if (terrainToken == terrainStateGeneration) {
        viewport.setTerrainActive(binding.baseTerrain != null)
      }
      viewport.invalidateConverter()
      callbacks.onStyleChanged(this, binding)
      callbacks.onEvent(this, MapEvent.StyleLoaded)
      val missing = pendingMissingImages.toList()
      pendingMissingImages.clear()
      for ((imageId, generation) in missing) {
        if (styleBinding !== binding) break
        // An image the replaced style missed has an older generation than this load.
        if (generation >= completion.generation) callbacks.resolveMissingImage(this, imageId)
      }
    }
  }

  /** The engine's failure text, or a stated reason when the engine reports none. */
  private fun Throwable.styleFailureReason(): String =
    ((this as? MaplibreException)?.diagnostic ?: message).orEmpty().withRedactedUrls().ifBlank {
      "MapLibre failed to load the style"
    }

  /** Reports a refused style request once; the failed request then rejects a late success. */
  private fun styleRequestFailed(
    request: StyleRequestId,
    style: BaseStyle,
    reason: String,
    error: Throwable?,
  ) {
    if (styleLoadTracker.failed(request) && !isClosing) {
      finishStyleCommandGroup()
      callbacks.onStyleFailed(this, reason)
      MapLog.e(error) { "Failed to apply style $style: $reason" }
      callbacks.onEvent(this, MapEvent.StyleLoadFailed(reason))
    }
  }

  private fun finishStyleCommandGroup() {
    if (!styleCommandGroupOpen) return
    styleCommandGroupOpen = false
    map?.discarding?.endCommandGroup()
  }

  /** Applied when a map is created. Getters read [viewport] after native applies it. */
  private var requestedCamera: CameraPosition? = null

  fun getCameraPosition(): CameraPosition = viewport.camera

  fun setCameraPosition(cameraPosition: CameraPosition, guard: CameraCommandGuard? = null) {
    if (guard?.isValid() == false) return
    requestedCamera = cameraPosition

    val map = map ?: return
    val applied = viewport.cameraForAssignment(cameraPosition)
    cameraTransitions.clearAnchor()
    map.discarding.updateCamera(
      FfiCameraUpdate(camera = applied.toCameraOptions(viewport.appliedViewportInsets)),
    )
  }

  fun moveCamera(update: CameraUpdate) {
    val map = map ?: return
    if (cameraTransitions.hasAnchor) cameraTransitions.fieldsReplaced(update.fields())
    map.discarding.updateCamera(
      FfiCameraUpdate(
        mode = CameraUpdateMode.JUMP,
        camera = update.toCameraOptions(viewport.appliedViewportInsets),
      ),
    )
  }

  fun setViewportInsets(insets: PaddingValues) {
    val resolved = insets.toDpPadding(layoutDirection)
    if (!viewport.setInsets(resolved)) return

    val map = map ?: return
    if (!viewport.hasViewport) return
    applyViewportInsets(map)
  }

  suspend fun cameraForBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? {
    val map = checkNotNull(map) { "The map became unavailable during the bounds query" }
    val insets = viewport.appliedViewportInsets
    return cameraForBounds(map, boundingBox, bearing, pitch, cameraPadding, fitPadding, insets)
      ?.toCameraPosition(insets)
  }

  suspend fun cameraForGeometry(
    geometry: Geometry,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? {
    val map = checkNotNull(map) { "The map became unavailable during the geometry query" }
    val geoJson = geometry.toJson()
    val insets = viewport.appliedViewportInsets
    return fitCamera(map, bearing, pitch, cameraPadding, fitPadding, insets) {
        map.cameraForArea(CameraFitArea.GeometryJson(geoJson), it).await()
      }
      ?.toCameraPosition(insets)
  }

  suspend fun cameraForCoordinates(
    coordinates: Collection<Position>,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? {
    val map = checkNotNull(map) { "The map became unavailable during the coordinates query" }
    val latLngs = coordinates.map { it.toLatLng() }
    val insets = viewport.appliedViewportInsets
    return fitCamera(map, bearing, pitch, cameraPadding, fitPadding, insets) {
        map.cameraForArea(CameraFitArea.Coordinates(CameraFitCoordinates(latLngs)), it).await()
      }
      ?.toCameraPosition(insets)
  }

  suspend fun fitCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    guard: CameraCommandGuard?,
  ) {
    if (guard?.isValid() == false) return
    // MapState waits for the current attachment's viewport before it calls this session.
    check(viewport.hasViewport && !isClosing) {
      "A bounds fit requires the current presentation viewport"
    }
    val map = checkNotNull(map) { "The map became unavailable during the bounds fit" }
    if (guard?.isValid() == false) return
    val fitOptions = cameraFitOptions(bearing, pitch, cameraPadding, fitPadding)
    try {
      // Returns once main has handled the command's camera events.
      owner
        .inEventOrder(
          map.fitCamera(
            area = CameraFitArea.Bounds(boundingBox.toLatLngBounds()),
            update = CameraFitUpdate(mode = CameraUpdateMode.JUMP, fit = fitOptions),
          ),
        )
        .await()
    } catch (error: MaplibreException) {
      if (error.status != Status.INVALID_ARGUMENT) throw error
      logNoFittingCamera()
    }
  }

  private suspend fun cameraForBounds(
    map: MapHandle,
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    insets: EdgeInsets = viewport.appliedViewportInsets,
  ): CameraOptions? =
    fitCamera(map, bearing, pitch, cameraPadding, fitPadding, insets) {
      map
        .cameraForArea(area = CameraFitArea.Bounds(boundingBox.toLatLngBounds()), fitOptions = it)
        .await()
    }

  private fun cameraFitOptions(
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    insets: EdgeInsets = viewport.appliedViewportInsets,
  ): CameraFitOptions =
    CameraFitOptions(
      margin = fitPadding.toEdgeInsets(),
      padding = cameraPadding?.inside(insets),
      bearing = bearing,
      pitch = pitch,
    )

  /**
   * The camera that [fit] finds for the area, with [cameraPadding] inside the viewport insets as
   * its padding, or the padding that the camera heads for when it is null, and [fitPadding] as the
   * margin around the area. Null when the padding leaves no room for the area.
   */
  internal suspend fun fitCamera(
    map: MapHandle,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    insets: EdgeInsets = viewport.appliedViewportInsets,
    fit: suspend (CameraFitOptions) -> CameraOptions,
  ): CameraOptions? {
    val options = cameraFitOptions(bearing, pitch, cameraPadding, fitPadding, insets)
    val camera =
      try {
        fit(options)
      } catch (error: MaplibreException) {
        // Padding that leaves no room for the fit.
        if (error.status != Status.INVALID_ARGUMENT) throw error
        return null
      }
    if (this.map !== map || isClosing)
      throw CancellationException("The fitted map is no longer current")
    return camera
  }

  suspend fun animateCamera(
    update: CameraUpdate,
    animation: CameraAnimation,
    guard: CameraCommandGuard? = null,
  ) {
    startTransitionAwaitingRelease(
      animation.toAnimationOptions(),
      guard = guard,
      fields = update.fields(),
    ) { map, options ->
      map.discarding.updateCamera(
        FfiCameraUpdate(
          mode = animation.updateMode,
          camera = update.toCameraOptions(viewport.appliedViewportInsets),
          animation = options,
        ),
      )
    }
  }

  suspend fun animateCameraAround(
    anchor: CameraAnchor,
    zoom: Double?,
    bearing: Double?,
    pitch: Double?,
    animation: CameraAnimation.Ease,
    guard: CameraCommandGuard? = null,
  ) {
    startTransitionAwaitingRelease(
      animation.toAnimationOptions(),
      guard = guard,
      anchored = true,
      fields =
        buildSet {
          if (zoom != null) add(TransitionField.Zoom)
          if (bearing != null) add(TransitionField.Bearing)
          if (pitch != null) add(TransitionField.Pitch)
        },
    ) { map, options ->
      val view = map.getSnapshot().view
      val size = view.extent
      val point =
        map.viewConverterCreate(view).use { converter ->
          anchor.resolveScreenPoint(
            DpSize(size.width.toInt().dp, size.height.toInt().dp),
            centerLongitude = converter.getCamera().camera.center.longitude,
            project = { converter.pixelsForLatLngs(listOf(it.toLatLng())).single().toDpOffset() },
            unproject = {
              converter
                .latLngsForPixels(listOf(it.toScreenPoint()), wrapped = false)
                .single()
                .toPosition()
            },
          )
        }
      map.discarding.updateCamera(
        FfiCameraUpdate(
          mode = CameraUpdateMode.EASE,
          camera =
            CameraOptions(
              anchor = point.toScreenPoint(),
              zoom = zoom,
              bearing = bearing,
              pitch = pitch,
            ),
          animation = options,
        ),
      )
    }
  }

  suspend fun animateCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    animation: CameraAnimation,
    guard: CameraCommandGuard?,
  ) {
    check(viewport.hasViewport) {
      "A bounds animation requires the current presentation viewport"
    }
    val fitOptions = cameraFitOptions(bearing, pitch, cameraPadding, fitPadding)
    val bounds = boundingBox.toLatLngBounds()
    startTransitionAwaitingRelease(animation.toAnimationOptions(), guard = guard) { target, options
      ->
      val completion =
        target.fitCamera(
          area = CameraFitArea.Bounds(bounds),
          update =
            CameraFitUpdate(
              mode = animation.updateMode,
              fit = fitOptions,
              animation = options,
            ),
        )
      completion.asDeferred().invokeOnCompletion { error ->
        if (error != null) {
          owner.completeOnMain {
            if (error is MaplibreException && error.status == Status.INVALID_ARGUMENT) {
              logNoFittingCamera()
            }
            options.endHandler.callback?.invoke(
              CameraTransitionEnd(outcome = CameraTransitionOutcome.CANCELLED, generation = 0uL),
            )
          }
        }
      }
    }
  }

  private fun logNoFittingCamera() {
    MapLog.w { "No camera fits the bounds in the current viewport; the camera stays where it is" }
  }

  private val CameraAnimation.updateMode: CameraUpdateMode
    get() =
      when (this) {
        is CameraAnimation.Ease -> CameraUpdateMode.EASE
        is CameraAnimation.Fly -> CameraUpdateMode.FLY
      }

  private fun CameraAnimation.toAnimationOptions(): AnimationOptions =
    when (this) {
      is CameraAnimation.Ease ->
        AnimationOptions(
          durationMs = duration.inWholeMilliseconds.toDouble(),
          easing = UnitBezier(easing.x1, easing.y1, easing.x2, easing.y2),
        )
      is CameraAnimation.Fly ->
        AnimationOptions(
          durationMs = duration?.inWholeMilliseconds?.toDouble(),
          velocity = speed,
          minZoom = minZoom,
          easing = UnitBezier(easing.x1, easing.y1, easing.x2, easing.y2),
        )
    }

  /** Resumes normally however the transition ended. */
  private suspend fun startTransitionAwaitingRelease(
    animation: AnimationOptions,
    guard: CameraCommandGuard? = null,
    anchored: Boolean = false,
    fields: Set<TransitionField> = TransitionField.entries.toSet(),
    start: (MapHandle, AnimationOptions) -> Unit,
  ) {
    var transition: CameraTransitions.Transition? = null
    try {
      suspendCancellableCoroutine { continuation ->
        val release = { if (continuation.isActive) continuation.resume(Unit) }
        val map = map
        if (isClosing || map == null) {
          release()
        } else {
          val started =
            continuation.isActive &&
              runCameraCommand(null, guard, activate = {}) {
                transition =
                  cameraTransitions.start(map, animation, continuation, anchored, fields, start)
              }
          if (!started) release()
        }
      }
    } finally {
      // The camera reports rest no earlier than the task in which the caller resumes.
      transition?.callerLeft()
    }
  }

  fun setCameraConstraints(value: CameraConstraints) {
    if (value == cameraConstraints) return

    cameraConstraints = value
    map?.discarding?.setOptions(mapOptions(constraints = value))
  }

  fun setGestureOptions(value: GestureOptions) {
    val previous = gestureSettings
    gestureSettings = value

    val globePanMode = value.pan.globeMode.takeIf { it != previous.pan.globeMode }
    val elasticity = value.takeIf { it.elasticityDiffersFrom(previous) }?.toFfiElasticity()
    if (globePanMode != null || elasticity != null) {
      map?.discarding?.setOptions(mapOptions(globePanMode = globePanMode, elasticity = elasticity))
    }
  }

  fun setRenderSettings(value: RenderOptions) {
    val previous = renderSettings
    if (maximumFps != value.maximumFps) {
      maximumFps = value.maximumFps
      presentation.requestRender()
    }
    renderSettings = value

    val tileLod = value.tileLod.takeIf { it != previous.tileLod }
    val projection = value.cameraProjection.takeIf { it != previous.cameraProjection }
    val placement = value.placementTransitions.takeIf { it != previous.placementTransitions }
    if (tileLod == null && projection == null && placement == null) return

    map?.applyMapOptions(
      mapOptions(
        tileLod = tileLod,
        cameraProjection = projection,
        placementTransitions = placement,
      ),
      projectionChanged = projection != null,
    )
  }

  private fun MapHandle.applyMapOptions(options: MapOptions, projectionChanged: Boolean) {
    if (projectionChanged) {
      // The projection reshapes the viewport without a camera event.
      owner.inEventOrder(setOptions(options)).invokeOnCompletion { error ->
        if (error != null) {
          MapLog.w(error) { "Could not set the map options" }
          return@invokeOnCompletion
        }
        if (this@MapSession.map !== this@applyMapOptions || isClosing) return@invokeOnCompletion
        refreshViewport(this@applyMapOptions)
      }
    } else {
      discarding.setOptions(options)
    }
  }

  @OptIn(DelicateMaplibreComposeApi::class, ExperimentalMaplibreComposeApi::class)
  internal fun <T> withMapHandle(block: MapHandleScope.() -> T): T {
    check(!isClosing) { "The map state is closed" }
    val map = checkNotNull(map) { "The presented map does not exist" }
    return try {
      MapHandleScope(map).block()
    } finally {
      if (!isClosing && this.map === map) {
        // The block's commands run later. The snapshot reflects them once a later query completes,
        // so the viewport refreshes then, in case they changed the transform without a camera
        // event.
        val _ = runCatching {
          owner.inEventOrder(map.getCamera()).invokeOnCompletion { error ->
            if (error == null && !isClosing && this.map === map) {
              viewport.invalidateConverter()
              refreshViewport(map)
            }
          }
        }
        reconcileTerrainState(map, ++terrainStateGeneration)
      }
    }
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private fun reconcileTerrainState(map: MapHandle, token: Long) {
    val _ = runCatching {
      val terrainQuery = owner.inEventOrder(map.getStyleRootProperty("terrain"))
      terrainQuery.invokeOnCompletion { error ->
        if (error == null && !isClosing && this.map === map && terrainStateGeneration == token) {
          val raw = terrainQuery.getCompleted()
          viewport.setTerrainActive(raw != null && raw.trim() != "null")
        }
      }
    }
  }

  suspend fun queryRenderedFeatures(
    offset: DpOffset,
    layerIds: Set<String>? = null,
    predicate: JsonElement? = null,
  ): List<Feature<Geometry, JsonObject?>> = query(offset.toQueryGeometry(), layerIds, predicate)

  suspend fun queryRenderedFeatures(
    rect: DpRect,
    layerIds: Set<String>? = null,
    predicate: JsonElement? = null,
  ): List<Feature<Geometry, JsonObject?>> = query(rect.toQueryGeometry(), layerIds, predicate)

  /**
   * Runs each of [queries] on its own around [offset]: a point for zero padding, otherwise a square
   * of that radius. Returns each query's features front first. Queries with the same hit area are
   * submitted together, then grouped by their style layer.
   */
  suspend fun queryRenderedFeaturesByLayer(
    offset: DpOffset,
    queries: Set<FeatureQuery>,
  ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>> {
    val map = map?.takeIf { presentation.isReady } ?: return queries.associateWith { emptyList() }
    val pending =
      queries
        .groupBy { it.hitPadding }
        .mapValues { (padding, sameArea) ->
          val geometry =
            if (padding == 0.dp) offset.toQueryGeometry()
            else
              DpRect(offset.x - padding, offset.y - padding, offset.x + padding, offset.y + padding)
                .toQueryGeometry()
          submitQuery(map, geometry, sameArea.map { it.layerId }.toSet(), null)
        }
    val results = pending.mapValues { (_, query) ->
      (query?.awaitQuery() ?: emptyList()).groupBy { it.layerId }
    }
    return withContext(Dispatchers.Default) {
      queries.associateWith { (id, padding) ->
        results[padding]?.get(id).orEmpty().toGeoJsonFeatures()
      }
    }
  }

  private fun DpOffset.toQueryGeometry(): RenderedQueryGeometry =
    RenderedQueryGeometry.Point(toScreenPoint())

  private fun DpRect.toQueryGeometry(): RenderedQueryGeometry =
    RenderedQueryGeometry.Box(
      ScreenBox(
        min = DpOffset(left, top).toScreenPoint(),
        max = DpOffset(right, bottom).toScreenPoint(),
      ),
    )

  /** Rendered feature state belongs to the attached target, so a query without one is empty. */
  private suspend fun query(
    geometry: RenderedQueryGeometry,
    layerIds: Set<String>?,
    predicate: JsonElement?,
  ): List<Feature<Geometry, JsonObject?>> {
    val map = map?.takeIf { presentation.isReady } ?: return emptyList()
    val result = submitQuery(map, geometry, layerIds, predicate)?.awaitQuery() ?: return emptyList()
    // Native returns the feature in front first, as MapState promises.
    return withContext(Dispatchers.Default) { result.toGeoJsonFeatures() }
  }

  /** Null when the map closed or lost its target before it accepted the query. */
  private fun submitQuery(
    map: MapHandle,
    geometry: RenderedQueryGeometry,
    layerIds: Set<String>?,
    predicate: JsonElement?,
  ): Completion<List<RenderedFeature>>? =
    try {
      map.queryRenderedFeatures(geometry, renderedQueryOptions(layerIds, predicate))
    } catch (error: MaplibreException) {
      if (error.status != Status.INVALID_STATE && error.status != Status.TARGET_LOST) throw error
      null
    }

  /** A session that detached before answering has nothing to report. */
  private suspend fun Completion<List<RenderedFeature>>.awaitQuery(): List<RenderedFeature> =
    try {
      await()
    } catch (error: MaplibreException) {
      if (error.status != Status.INVALID_STATE && error.status != Status.TARGET_LOST) throw error
      emptyList()
    }

  /**
   * The viewport the map last adopted, with every property read from the same transform, or null
   * before the map has one.
   */
  fun getViewport() = viewport.getViewport()

  /**
   * Whether the engine reports a camera change in progress, such as an animated transition or a
   * gesture the engine holds. Answers from the same engine state as [getViewport], so a read made
   * from a camera event describes the camera that event left.
   */
  fun isCameraMoving(): Boolean = viewport.cameraMoving || cameraTransitions.isMoving

  override fun positionFromScreenLocation(offset: DpOffset) =
    viewport.positionFromScreenLocation(offset)

  fun screenLocationFromPosition(position: Position) = viewport.screenLocationFromPosition(position)

  /**
   * Projects overlay positions in one batch using the displayed frame's camera when available.
   * Positions with `checkOcclusion[i] == true` yield null when occluded by the globe.
   */
  fun overlayScreenLocations(
    positions: List<Position>,
    checkOcclusion: BooleanArray? = null,
  ) = viewport.overlayScreenLocations(positions, checkOcclusion)

  // endregion

  // region input, called from Compose

  override val isGestureReady: Boolean
    get() = canPresentFrames && owner.failure == null && viewport.hasViewport && recognizer != null

  override val viewportSize: DpSize
    get() = viewport.size

  override fun acquireGesture(): CameraInputToken = lifecycleAuthority.gestureCamera.acquire(this)

  override var onGestureCancelled: (() -> Unit)? = null

  override fun cancelGesture(token: CameraInputToken) = lifecycleAuthority.postToMain {
    onGestureCancelled?.invoke()
  }

  override fun gestureNow(): Double = gestureClock.elapsedNow().inWholeMicroseconds / 1000.0

  override fun gestureTime(ageMillis: Double): Double {
    lastGestureTime = maxOf(lastGestureTime, gestureNow() - ageMillis)
    return lastGestureTime
  }

  override fun setGestureSlops(slops: GestureSlops?) {
    gestureSlops = slops
  }

  /** Brings the recognizer's options up to date with the map's gesture options before input. */
  private fun GestureRecognizerHandle.syncOptions() {
    val source = lifecycleAuthority.gestureCamera.gestureOptions to gestureSlops
    if (source == gestureOptionsSource) return
    gestureOptionsSource = source
    setOptions(source.first.toFfi(source.second))
  }

  override fun handleGesture(input: GestureInput, timeMs: Double): GestureResult? {
    val recognizer = recognizer ?: return null
    recognizer.syncOptions()
    lastGestureTime = maxOf(lastGestureTime, timeMs)
    return recognizer.handle(input, lastGestureTime)
  }

  /**
   * Reports whether a gesture holds the camera, from the camera events and snapshots that the
   * recognizer's commands raise. A report made before presentation attachment is dropped.
   */
  private fun reportGestureActive(active: Boolean) {
    gestureReported = active
    if (presentationActive) callbacks.onGestureActive(this, active)
  }

  fun stopCameraMovement(guard: CameraCommandGuard) {
    if (!guard.isValid()) return
    map?.discarding?.cancelCameraTransitions()
  }

  // endregion
}

private typealias TransitionField = CameraTransitions.Field

/** The camera fields an absolute update animates. */
private fun CameraUpdate.fields(): Set<TransitionField> = buildSet {
  if (center != null) add(TransitionField.Center)
  if (zoom != null) add(TransitionField.Zoom)
  if (bearing != null) add(TransitionField.Bearing)
  if (pitch != null) add(TransitionField.Pitch)
  if (padding != null) add(TransitionField.Padding)
}

private fun GestureOptions.elasticityDiffersFrom(other: GestureOptions): Boolean =
  pan.elasticity != other.pan.elasticity ||
    zoom.elasticity != other.zoom.elasticity ||
    rotate.elasticity != other.rotate.elasticity ||
    pitch.elasticity != other.pitch.elasticity

private fun mapOptions(
  constraints: CameraConstraints? = null,
  globePanMode: org.maplibre.compose.interaction.GlobePanMode? = null,
  elasticity: org.maplibre.nativeffi.CameraElasticity? = null,
  tileLod: TileLodOptions? = null,
  cameraProjection: CameraProjection? = null,
  placementTransitions: Boolean? = null,
): MapOptions {
  val lod = tileLod?.toFfi()
  return MapOptions(
    // Screen mode keeps the whole view inside the bounds, but without bounds it allows panning
    // past the poles, which HeightOnly prevents.
    constrainMode =
      constraints?.let {
        if (it.boundingBox != null) ConstrainMode.SCREEN else ConstrainMode.HEIGHT_ONLY
      },
    // Unbounded is not world bounds: world bounds clamp longitude to ±180 and stop the map
    // panning across the antimeridian.
    bounds = constraints?.boundingBox?.toLatLngBounds(),
    unbounded = constraints != null && constraints.boundingBox == null,
    minZoom = constraints?.minZoom,
    maxZoom = constraints?.maxZoom,
    minPitch = constraints?.minPitch,
    maxPitch = constraints?.maxPitch?.toFfi(),
    bearingLimit = constraints?.bearingLimit?.toFfi(),
    globePanMode = globePanMode?.toFfi(),
    elasticity = elasticity,
    lodZoomTolerance = lod?.lodZoomTolerance,
    lodZoomShift = lod?.lodZoomShift,
    cameraProjection = cameraProjection?.toFfi(),
    enablePlacementTransitions = placementTransitions,
  )
}

private fun CameraChangePartFlag.toCameraComponents(): Set<CameraComponent> = buildSet {
  if (CameraChangePartFlag.PAN in this@toCameraComponents) add(CameraComponent.Pan)
  if (CameraChangePartFlag.ZOOM in this@toCameraComponents) add(CameraComponent.Zoom)
  if (CameraChangePartFlag.BEARING in this@toCameraComponents) add(CameraComponent.Rotate)
  if (CameraChangePartFlag.PITCH in this@toCameraComponents) add(CameraComponent.Pitch)
}

/** One layer's query; a batch can query the same layer with several paddings. */
internal data class FeatureQuery(val layerId: String, val hitPadding: Dp)
