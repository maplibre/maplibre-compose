package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.camera.CameraAnchor
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.camera.internal.CameraCommandGuard
import org.maplibre.compose.expressions.ast.CompiledExpression
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleBinding
import org.maplibre.compose.style.StyleSnapshot
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Position

internal interface MapAdapter {
  /** Ends the presentation and waits for its physical detachment. */
  suspend fun detachPresentation()

  /** Requests cleanup; [awaitClosed] waits for it. Callable from any thread. */
  fun close()

  suspend fun awaitClosed()

  suspend fun animateCamera(
    update: CameraUpdate,
    animation: CameraAnimation,
    guard: CameraCommandGuard? = null,
  )

  suspend fun animateCameraAround(
    anchor: CameraAnchor,
    zoom: Double?,
    bearing: Double?,
    pitch: Double?,
    animation: CameraAnimation.Ease,
    guard: CameraCommandGuard? = null,
  )

  suspend fun animateCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    animation: CameraAnimation,
    guard: CameraCommandGuard?,
  )

  fun setBaseStyle(style: BaseStyle)

  /**
   * Applies a style-composition revision: submits its writes on main, then waits for their outcome.
   * [Callbacks.onStyleReady] reports initial readiness.
   *
   * @return true if the engine rejected a source, layer, or move, so the latest revision should be
   *   applied again.
   */
  suspend fun reconcileStyleRevision(revision: StyleSnapshot): Boolean

  fun getCameraPosition(): CameraPosition

  fun setCameraPosition(cameraPosition: CameraPosition, guard: CameraCommandGuard? = null)

  fun stopCameraMovement(guard: CameraCommandGuard)

  fun setViewportInsets(insets: PaddingValues)

  suspend fun cameraForBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition?

  /** [geometry] has at least one position; [MapState] rejects empty input before calling. */
  suspend fun cameraForGeometry(
    geometry: Geometry,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition?

  suspend fun fitCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    guard: CameraCommandGuard?,
  )

  fun setCameraConstraints(value: CameraConstraints)

  /** The constraints last applied with [setCameraConstraints], or the defaults before any. */
  fun getCameraConstraints(): CameraConstraints

  /**
   * The viewport the map last adopted, with every property read from the same transform, or null
   * before the map has one. Implementations answer from where the map's size actually lands, so a
   * read made from [Callbacks.onViewportChanged] already describes a finished resize.
   */
  fun getViewport(): Viewport?

  /**
   * Whether the engine reports a camera change in progress, such as an animated transition or a
   * gesture the engine holds. Answers from the same engine state as [getViewport], so a read made
   * from a camera event describes the camera that event left.
   */
  fun isCameraMoving(): Boolean

  fun setRenderSettings(value: RenderOptions)

  fun setTileLodSettings(value: TileLodOptions)

  /** Null while the map has no viewport to convert with. */
  fun positionFromScreenLocation(offset: DpOffset): Position?

  /** Null while the map has no viewport to convert with. */
  fun screenLocationFromPosition(position: Position): DpOffset?

  /** Projects overlay content using the camera of the displayed frame when available. */
  fun overlayScreenLocationFromPosition(position: Position): DpOffset? =
    screenLocationFromPosition(position)

  suspend fun queryRenderedFeatures(
    offset: DpOffset,
    layerIds: Set<String>? = null,
    predicate: CompiledExpression<BooleanValue>? = null,
  ): List<Feature<Geometry, JsonObject?>>

  suspend fun queryRenderedFeatures(
    rect: DpRect,
    layerIds: Set<String>? = null,
    predicate: CompiledExpression<BooleanValue>? = null,
  ): List<Feature<Geometry, JsonObject?>>

  /**
   * Queries each layer in [hitPadding] on its own around [offset]: a point for zero padding,
   * otherwise a square of that radius. Returns each layer's features front first.
   */
  suspend fun queryRenderedFeaturesByLayer(
    offset: DpOffset,
    hitPadding: Map<String, Dp>,
  ): Map<String, List<Feature<Geometry, JsonObject?>>> = hitPadding.mapValues { (id, padding) ->
    if (padding == 0.dp) queryRenderedFeatures(offset, setOf(id))
    else
      queryRenderedFeatures(
        DpRect(offset.x - padding, offset.y - padding, offset.x + padding, offset.y + padding),
        setOf(id),
      )
  }

  /**
   * The sink that a session reports to. [onStyleChanged], [onStyleReady], [onStyleFailed], and
   * [onStyleSourcesChanged] are the style handshake: the session offers a binding, reports the
   * composition ready or a source changed for the binding it holds, and reports that a style
   * request failed. [onEvent], [onGestureActive], and [onViewportChanged] refer to no binding.
   */
  interface Callbacks {
    /** Offers the binding for a loaded style, or null when no binding is current. */
    fun onStyleChanged(map: MapAdapter, style: StyleBinding?)

    /** Reports that the base style and initial composition are ready to present. */
    fun onStyleReady(map: MapAdapter)

    /**
     * Reports that the style cannot load, either because the base style request failed or because
     * attaching the presentation threw. [reason] is the failure text when the failure carried one.
     */
    fun onStyleFailed(map: MapAdapter, reason: String?)

    /** Reports that the engine changed the metadata of source [sourceId], such as its TileJSON. */
    fun onStyleSourcesChanged(map: MapAdapter, sourceId: String)

    /** Reports one engine event whose producing identity is still current. */
    fun onEvent(map: MapAdapter, event: MapEvent)

    /**
     * Starts resolution of the style image [imageId] that the loaded style does not hold, and
     * returns the resolution for an engine that awaits it before it treats the image as missing.
     * Null means that nothing will supply the image.
     */
    fun resolveMissingImage(map: MapAdapter, imageId: String): Deferred<Unit>?

    /**
     * Reports whether a gesture holds the camera. Neither engine emits this; the session's gesture
     * token decides it.
     */
    fun onGestureActive(map: MapAdapter, active: Boolean)

    /**
     * Reports the parts of the camera that the active gesture moved, for an engine that recognizes
     * gestures itself. Compose's own recognizers report their parts as they apply them.
     */
    fun onGestureMoved(map: MapAdapter, components: Set<CameraComponent>)

    /** Reports a viewport the map adopted without a camera event, such as after a resize. */
    fun onViewportChanged(map: MapAdapter)

    /**
     * Reports that [MapAdapter.isCameraMoving] changed without a camera event, such as when an
     * animation's caller resumes after the camera already came to rest.
     */
    fun onCameraMotionChanged(map: MapAdapter)
  }
}

internal object EmptyMapAdapterCallbacks : MapAdapter.Callbacks {
  override fun onStyleChanged(map: MapAdapter, style: StyleBinding?) = Unit

  override fun onStyleReady(map: MapAdapter) = Unit

  override fun onStyleFailed(map: MapAdapter, reason: String?) = Unit

  override fun onStyleSourcesChanged(map: MapAdapter, sourceId: String) = Unit

  override fun onEvent(map: MapAdapter, event: MapEvent) = Unit

  override fun resolveMissingImage(map: MapAdapter, imageId: String): Deferred<Unit>? = null

  override fun onGestureActive(map: MapAdapter, active: Boolean) = Unit

  override fun onGestureMoved(map: MapAdapter, components: Set<CameraComponent>) = Unit

  override fun onViewportChanged(map: MapAdapter) = Unit

  override fun onCameraMotionChanged(map: MapAdapter) = Unit
}

/**
 * Routes a session's reports to [owner]'s style and attachment authorities.
 *
 * [onStyleBound] runs after [owner] accepts the binding that [onStyleChanged] offers. A
 * presentation uses it to hand the binding to its style composition and resynchronize the camera; a
 * session with no presentation passes nothing.
 */
internal class MapStateCallbacks(
  private val owner: MapState,
  private val onStyleBound: (map: MapAdapter, style: StyleBinding?) -> Unit = { _, _ -> },
) : MapAdapter.Callbacks {
  override fun onStyleChanged(map: MapAdapter, style: StyleBinding?) {
    if (owner.styleAuthority.updateLoadedStyle(map, style)) onStyleBound(map, style)
  }

  override fun onStyleReady(map: MapAdapter) {
    owner.styleAuthority.markStyleReady(map)
  }

  override fun onStyleFailed(map: MapAdapter, reason: String?) {
    owner.styleAuthority.markStyleFailed(map, reason)
  }

  override fun onStyleSourcesChanged(map: MapAdapter, sourceId: String) {
    // Starts undispatched so the read captures its binding inside the engine callback, then
    // finishes on the runtime's main scope rather than the composition's.
    owner.runtime.mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        owner.styleAuthority.refreshStyleSource(map, sourceId)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        owner.runtime.logger?.w(error) { "Could not read source '$sourceId' of the loaded style" }
      }
    }
  }

  override fun onEvent(map: MapAdapter, event: MapEvent) {
    owner.attachmentAuthority.onEvent(map, event)
  }

  override fun resolveMissingImage(map: MapAdapter, imageId: String): Deferred<Unit>? =
    owner.styleAuthority.resolveMissingImage(map, imageId)

  override fun onGestureActive(map: MapAdapter, active: Boolean) {
    owner.attachmentAuthority.setGestureActive(map, active)
  }

  override fun onGestureMoved(map: MapAdapter, components: Set<CameraComponent>) {
    owner.attachmentAuthority.gestureMoved(map, components)
  }

  override fun onViewportChanged(map: MapAdapter) {
    owner.attachmentAuthority.synchronizeCamera(map)
  }

  override fun onCameraMotionChanged(map: MapAdapter) {
    owner.attachmentAuthority.synchronizeCameraMotion(map)
  }
}
