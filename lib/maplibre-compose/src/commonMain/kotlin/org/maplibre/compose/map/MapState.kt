package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraAnchor
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.camera.internal.CameraCommandGuard
import org.maplibre.compose.camera.internal.CameraInputAuthority
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.interaction.internal.MapInputAttachment
import org.maplibre.compose.interaction.internal.RecognizedMapInput
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.map.internal.FeatureQuery
import org.maplibre.compose.map.internal.MapAttachmentAuthority
import org.maplibre.compose.map.internal.MapLifecycleAuthority
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapSessionCallbacks
import org.maplibre.compose.map.internal.MapStateCallbacks
import org.maplibre.compose.map.internal.MapStyleAuthority
import org.maplibre.compose.map.internal.positions
import org.maplibre.compose.source.internal.toFilterJson
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.MissingImageResolver
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.internal.scaledBy
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Position

/** Connects a [MapState] to one map surface for the lifetime of one render lease. */
internal class MapAttachment
internal constructor(
  private val owner: MapAttachmentAuthority,
  internal val token: MapPresentationToken,
  internal val session: MapSession,
) {
  @Volatile private var live = true
  private var validState: Boolean by mutableStateOf(true)
  private var viewportState: Viewport? by mutableStateOf(null, referentialEqualityPolicy())
  private var gestureActiveState: Boolean by mutableStateOf(false)
  private var engineMovingState: Boolean by mutableStateOf(false)
  private var moveReasonState: CameraMoveReason by mutableStateOf(CameraMoveReason.None)
  private var engagedState: Boolean by mutableStateOf(false)
  val isValid: Boolean
    get() = validState

  /** False once [invalidate] starts. Readable from any thread, unlike the snapshot state. */
  val isLive: Boolean
    get() = live

  val isEngaged: Boolean
    get() = engagedState

  val viewport: Viewport?
    get() = viewportState

  val isCameraMoving: Boolean
    get() = gestureActiveState || engineMovingState

  val cameraMoveReason: CameraMoveReason
    get() = moveReasonState

  suspend fun cameraForBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? = afterViewport {
    session.cameraForBounds(boundingBox, bearing, pitch, cameraPadding, fitPadding)
  }

  suspend fun cameraForGeometry(
    geometry: Geometry,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? = afterViewport {
    session.cameraForGeometry(geometry, bearing, pitch, cameraPadding, fitPadding)
  }

  suspend fun cameraForCoordinates(
    coordinates: Collection<Position>,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
  ): CameraPosition? = afterViewport {
    session.cameraForCoordinates(coordinates, bearing, pitch, cameraPadding, fitPadding)
  }

  suspend fun fitCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    guard: CameraCommandGuard?,
  ): Unit = afterViewport {
    session.fitCameraToBounds(boundingBox, bearing, pitch, cameraPadding, fitPadding, guard)
  }

  suspend fun animateCamera(
    update: CameraUpdate,
    animation: CameraAnimation = CameraAnimation.Ease.Standard,
    guard: CameraCommandGuard? = null,
  ): Unit = afterViewport {
    session.animateCamera(update, animation, guard)
  }

  suspend fun animateCameraAround(
    anchor: CameraAnchor,
    zoom: Double?,
    bearing: Double?,
    pitch: Double?,
    animation: CameraAnimation.Ease,
    guard: CameraCommandGuard? = null,
  ): Unit = afterViewport {
    session.animateCameraAround(anchor, zoom, bearing, pitch, animation, guard)
  }

  suspend fun animateCameraToBounds(
    boundingBox: BoundingBox,
    bearing: Double,
    pitch: Double,
    cameraPadding: DpPadding?,
    fitPadding: DpPadding,
    animation: CameraAnimation,
    guard: CameraCommandGuard?,
    onStarted: () -> Unit = {},
  ): Unit = afterViewport {
    session.animateCameraToBounds(
      boundingBox,
      bearing,
      pitch,
      cameraPadding,
      fitPadding,
      animation,
      guard,
      onStarted,
    )
  }

  fun overlayScreenLocationFromPosition(position: Position): DpOffset? = withViewport {
    it.overlayScreenLocationFromPosition(position)
  }

  fun overlayIsPositionOccluded(position: Position): Boolean =
    withViewport { it.overlayIsPositionOccluded(position) } == true

  suspend fun queryRenderedFeatures(
    offset: DpOffset,
    layerIds: Set<String>? = null,
    predicate: Expression<BooleanValue> = const(true),
  ): List<Feature<Geometry, JsonObject?>> = afterViewport {
    session.queryRenderedFeatures(offset, layerIds, predicate.toFilterJson())
  }

  suspend fun queryRenderedFeatures(
    rect: DpRect,
    layerIds: Set<String>? = null,
    predicate: Expression<BooleanValue> = const(true),
  ): List<Feature<Geometry, JsonObject?>> = afterViewport {
    session.queryRenderedFeatures(rect, layerIds, predicate.toFilterJson())
  }

  suspend fun queryRenderedFeaturesByLayer(
    offset: DpOffset,
    queries: Set<FeatureQuery>,
  ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>> = afterViewport {
    session.queryRenderedFeaturesByLayer(offset, queries)
  }

  internal fun updateViewport(value: Viewport) {
    val first = viewportState == null
    viewportState = value
    if (first) owner.viewportReady(this)
  }

  /**
   * A gesture sets the reason even while an engine camera change is in flight, because the gesture
   * token decides whether a change belongs to the user.
   */
  internal val isGestureActive: Boolean
    get() = gestureActiveState

  internal fun setGestureActive(active: Boolean) {
    gestureActiveState = active
    if (active) moveReasonState = CameraMoveReason.Gesture
  }

  internal fun setEngaged(engaged: Boolean) {
    engagedState = engaged
  }

  /**
   * Records whether the engine reports a camera change in progress. [started] marks the event that
   * began a change, which belongs to the program unless a gesture holds the camera.
   */
  internal fun setEngineMoving(moving: Boolean, started: Boolean = false) {
    engineMovingState = moving
    if (started && !gestureActiveState) moveReasonState = CameraMoveReason.Programmatic
  }

  internal fun invalidate() {
    live = false
    owner.gestureAuthority.detach(this)
    validState = false
    viewportState = null
    gestureActiveState = false
    engineMovingState = false
    engagedState = false
  }

  private fun <T> withViewport(block: (MapSession) -> T): T? =
    owner.withCurrentOrNull(this) { if (viewportState == null) null else block(session) }

  /** Runs [block] once this attachment has a viewport, while it stays current. */
  private suspend fun <T> afterViewport(block: suspend () -> T): T {
    owner.awaitViewport(this)
    val result = block()
    if (!owner.isCurrent(this)) throw MapAttachmentChangedException()
    return result
  }
}

internal class MapAttachmentChangedException :
  CancellationException("The map attachment changed during the operation")

/**
 * Holds the observable style, camera, and map operations for one logical map.
 *
 * Use it from the main thread. Engine callbacks reach it there too, through the runtime's main
 * dispatcher.
 */
@Stable
public class MapState
internal constructor(
  internal val runtime: MapRuntime,
  cameraPosition: CameraPosition,
  baseStyle: BaseStyle,
  styleOptions: StyleOptions = StyleOptions(),
  content: @Composable @MaplibreComposable () -> Unit,
) {
  internal val styleContent: @Composable @MaplibreComposable () -> Unit = {
    CompositionLocalProvider(
      LocalMapState provides this,
      LocalViewport providesComputed { viewport },
    ) {
      content()
    }
  }
  internal val lifecycle =
    MapLifecycleAuthority(this, runtime.physicalScope, runtime.mainDispatcher, runtime.mainThread)
  internal val styleAuthority = MapStyleAuthority(lifecycle, runtime, baseStyle, styleOptions)
  public val style: MapStyleState = styleAuthority.style
  internal val gestureAuthority = CameraInputAuthority(this)
  internal val attachmentAuthority =
    MapAttachmentAuthority(lifecycle, gestureAuthority, styleAuthority, cameraPosition)
  /** Set by the current presentation; recognized gestures are ignored without one. */
  internal var recognizedInput: RecognizedMapInput? = null

  /**
   * Set by the current presentation so Compose input can bind without owning the renderer. Null
   * while no map is presented.
   */
  internal var inputAttachment: MapInputAttachment? by mutableStateOf(null)

  /**
   * The current camera: the one in [viewport], which the map draws in its next frame. Before the
   * map has a viewport, or while detached, this is the requested or last applied camera. Padding
   * excludes the presentation's viewport insets.
   */
  public val cameraPosition: CameraPosition
    get() = attachmentAuthority.cameraPosition

  internal val currentMapAttachment: MapAttachment?
    get() = attachmentAuthority.current

  /**
   * The map's current transform, or null until the map is presented at a nonzero size. The map
   * replaces it when it applies a new camera or size, and draws it in its next frame. Read its
   * camera, size, and visible area, and convert between positions and screen offsets through it.
   */
  public val viewport: Viewport?
    get() = currentMapAttachment?.viewport ?: viewportForTest

  /** Test seam: the viewport this state reports while no map is presented. */
  private var viewportForTest: Viewport? by mutableStateOf(null)

  /**
   * Test seam: reports [viewport] while no map is presented, and places overlays with its
   * projection.
   */
  internal fun setViewportForTest(viewport: Viewport?) {
    viewportForTest = viewport
  }

  /**
   * Returns true while a gesture holds the camera or the engine reports that the camera is still
   * changing, such as during an animated transition or momentum. During a drag the gesture stays
   * active across every camera change the engine reports, so the value stays true for the whole
   * drag.
   */
  public val isCameraMoving: Boolean
    get() = currentMapAttachment?.isCameraMoving == true

  /**
   * Contains what started the most recent camera movement, or [CameraMoveReason.None] while
   * detached and before the first movement. The value stays after the movement ends.
   */
  public val cameraMoveReason: CameraMoveReason
    get() = currentMapAttachment?.cameraMoveReason ?: CameraMoveReason.None

  /**
   * Returns true while the focused map consumes the keys that pan, zoom, rotate, and pitch. Enter,
   * numpad Enter, D-pad center, and a recognized map pointer gesture engage the map. Escape
   * disengages it, and Back disengages it when a key engaged it. Focus loss disengages it. A
   * focused map that is not engaged passes direction keys to focus traversal. The value is false
   * while no map surface is attached.
   */
  public val isEngaged: Boolean
    get() = currentMapAttachment?.isEngaged == true

  /**
   * Reports [MapEvent]s that occur after collection starts. Past events are not replayed, and slow
   * collectors may miss events.
   *
   * Style and idle events can continue while the map has no attached surface. Camera and frame
   * events require an attached surface.
   *
   * Events are emitted on the main thread after the state they describe has been updated, so a
   * collector may call map commands such as [org.maplibre.compose.style.StyleImages.set].
   */
  public val events: Flow<MapEvent> = attachmentAuthority.events

  /**
   * Supplies images that the loaded style uses but does not contain. Null (the default) disables
   * resolution. See [MissingImageResolver] for when the map calls it.
   */
  public var missingImageResolver: MissingImageResolver?
    get() = styleAuthority.missingImageResolver
    set(value) {
      styleAuthority.missingImageResolver = value
    }

  /** True as soon as [close] is called. Snapshot observers see it once map state commits. */
  public val isClosed: Boolean
    get() = attachmentAuthority.isClosed || lifecycle.isClosed

  /** Marks this state as closed and starts cleanup of the current map surface. */
  public fun close(): Unit = lifecycle.close()

  override fun toString(): String =
    formatToString(
      "MapState",
      "closed" to isClosed,
      "cameraPosition" to cameraPosition,
      "style" to style,
    )

  /**
   * Waits until map-surface cleanup has completed.
   *
   * @throws MapCleanupException if cleanup fails.
   */
  public suspend fun awaitClosed(): Unit = lifecycle.awaitClosed()

  /**
   * Moves the camera to [position] immediately, replacing every camera property and cancelling
   * running camera animations and active input. Use [moveCamera] to change only some properties
   * while keeping independent animations running.
   *
   * While a surface with a viewport is attached, [cameraPosition] updates when the engine applies
   * the move. Before a viewport exists or while detached, this updates the retained
   * [cameraPosition] immediately for the next presentation.
   *
   * @see moveCamera
   * @see animateCamera
   */
  public fun setCameraPosition(position: CameraPosition): Unit =
    attachmentAuthority.setCameraPosition(position)

  /**
   * Applies [update] to the camera immediately without animation.
   *
   * Omitted properties keep their current value and any running animation that the engine keeps
   * independent of the updated properties. Specified properties supersede running animations on
   * those properties, as well as coupled transitions such as flight paths, anchored animations, and
   * globe zoom animations affected by a center jump. Active input and pending bounds fits are
   * cancelled.
   *
   * While a surface with a viewport is attached, [cameraPosition] updates when the engine applies
   * the move. Before a viewport exists or while detached, this merges the specified properties into
   * the retained [cameraPosition] immediately for the next presentation.
   *
   * @see setCameraPosition
   * @see animateCamera
   */
  public fun moveCamera(update: CameraUpdate): Unit = attachmentAuthority.moveCamera(update)

  /**
   * Stops camera movement at the position reached when the backend processes this command.
   *
   * Cancels camera commands waiting for a viewport, running animations, gesture momentum, and the
   * current recognized gesture's camera control. Interrupted suspend calls throw
   * [kotlinx.coroutines.CancellationException]. New input or camera commands can move the camera
   * again; a newer command takes precedence over this stop. Pointer events are not cancelled: a
   * press that has not yet become a recognized gesture may still start one after this call.
   *
   * Does not wait for a surface to attach. Without a surface, the retained camera is unchanged.
   * With a surface, [cameraPosition] updates when the backend reports the stopped position.
   */
  public fun stopCameraMovement() {
    val guard = gestureAuthority.beginProgrammatic(supersededByAnyCommand = true)
    requireOpen()
    if (!guard.isValid()) return
    val attachment = currentMapAttachment ?: return
    attachment.session.stopCameraMovement(
      CameraCommandGuard { attachmentAuthority.isCurrent(attachment) && guard.isValid() },
    )
  }

  /**
   * Waits for a viewport, then calculates a camera for [boundingBox] without moving the map or
   * interrupting camera input or animations. Detaching the surface during the query cancels it.
   *
   * The result uses the current viewport size, insets, and camera constraints. Recalculate it if
   * those change before applying it.
   *
   * @param fit Sets the camera orientation and padding used for the fit.
   * @return The camera, or null when no camera fits: when the padding and the viewport insets
   *   together are as wide or as tall as the viewport.
   */
  public suspend fun cameraForBounds(
    boundingBox: BoundingBox,
    fit: CameraFit = CameraFit(),
  ): CameraPosition? =
    attachmentAuthority
      .awaitAttachment()
      .cameraForBounds(boundingBox, fit.bearing, fit.pitch, fit.cameraPadding, fit.fitPadding)

  /**
   * Waits for a viewport, then calculates a camera that fits every position of [geometry] without
   * moving the map or interrupting camera input or animations. Detaching the surface during the
   * query cancels it.
   *
   * Unlike [cameraForBounds], the fit follows the positions themselves rather than their bounding
   * box, so a rotated camera leaves no extra space around a diagonal route. With a bearing of zero
   * and a pitch of zero, both queries produce the same camera.
   *
   * Positions are used as given. Express a route that crosses the antimeridian with continuous
   * longitudes, such as 179 followed by 181; the query does not unwrap longitudes itself.
   *
   * See [cameraForBounds] for padding and viewport semantics.
   *
   * @return The camera, or null when no camera fits, as for [cameraForBounds].
   * @throws IllegalArgumentException if [geometry] contains no positions.
   */
  public suspend fun cameraForGeometry(
    geometry: Geometry,
    fit: CameraFit = CameraFit(),
  ): CameraPosition? {
    require(geometry.positions().any()) { "The geometry contains no positions" }
    return attachmentAuthority
      .awaitAttachment()
      .cameraForGeometry(geometry, fit.bearing, fit.pitch, fit.cameraPadding, fit.fitPadding)
  }

  /**
   * Waits for a viewport, then calculates a camera that fits every position in [coordinates]. See
   * [cameraForGeometry] for the fit, padding, and antimeridian semantics.
   *
   * @return The camera, or null when no camera fits, as for [cameraForBounds].
   * @throws IllegalArgumentException if [coordinates] is empty.
   */
  public suspend fun cameraForCoordinates(
    coordinates: Collection<Position>,
    fit: CameraFit = CameraFit(),
  ): CameraPosition? {
    require(coordinates.isNotEmpty()) { "The coordinates are empty" }
    return attachmentAuthority
      .awaitAttachment()
      .cameraForCoordinates(coordinates, fit.bearing, fit.pitch, fit.cameraPadding, fit.fitPadding)
  }

  /**
   * Waits for a viewport, then fits [boundingBox] without animation. A newer camera command,
   * accepted input, or detaching cancels this call.
   *
   * When no camera fits, as described for [cameraForBounds], the camera stays where it is and a
   * warning is logged.
   *
   * @param fit See [cameraForBounds].
   */
  public suspend fun fitCameraToBounds(
    boundingBox: BoundingBox,
    fit: CameraFit = CameraFit(),
  ): Unit = coroutineScope {
    val guard =
      gestureAuthority.beginProgrammatic(
        currentCoroutineContext()[Job],
        supersededByAnyCommand = true,
      )
    attachmentAuthority
      .awaitAttachment()
      .fitCameraToBounds(
        boundingBox,
        fit.bearing,
        fit.pitch,
        fit.cameraPadding,
        fit.fitPadding,
        guard,
      )
  }

  /**
   * Animates the specified camera properties after a viewport becomes available.
   *
   * Omitted properties keep their current animation and timing. A newer command replaces only its
   * specified properties. Flight paths also own center and zoom together.
   *
   * Returns when this command finishes or all its properties have been superseded. Other commands
   * may still be moving. Cancelling the coroutine stops waiting, but an already-started animation
   * continues. Use [stopCameraMovement] to stop all motion. Accepted input, full camera assignment,
   * or attachment loss cancels the call.
   *
   * Android's animator duration scale multiplies the duration; zero applies the update immediately.
   */
  public suspend fun animateCamera(
    update: CameraUpdate,
    animation: CameraAnimation = CameraAnimation.Ease.Standard,
  ): Unit = coroutineScope {
    val guard =
      gestureAuthority.beginProgrammatic(currentCoroutineContext()[Job], concurrent = true)
    attachmentAuthority
      .awaitAttachment()
      .animateCamera(update, animation.scaledBy(systemAnimatorDurationScale()), guard)
  }

  /**
   * Changes zoom, bearing, or pitch while keeping [anchor] at its screen location at animation
   * start. Null camera components are omitted and can animate independently. The camera center
   * moves to preserve the anchor; this operation does not accept a destination center or a flight
   * animation.
   *
   * Waits for an attached viewport. Camera padding and viewport insets both affect the anchor's
   * screen location. This command leaves padding unspecified, so padding animations can continue.
   * Screen coordinates are relative to the full map, not its padded area.
   *
   * An overlapping camera command supersedes this move. Accepted input, a logical viewport resize,
   * changed viewport insets, or attachment loss cancels this call. Coroutine cancellation stops
   * waiting; use [stopCameraMovement] to stop motion. Anchor geometry changes stop all camera
   * animations.
   *
   * Anchor preservation applies to flat Mercator maps, including pitched cameras. Camera
   * constraints take precedence and can move the anchor. Globe and terrain do not have this
   * guarantee. On Android, the system animator duration scale multiplies the duration. Zero
   * duration applies the anchored endpoint immediately.
   *
   * @throws IllegalArgumentException if the anchor does not resolve to a visible point on the map.
   */
  public suspend fun animateCameraAround(
    anchor: CameraAnchor,
    zoom: Double? = null,
    bearing: Double? = null,
    pitch: Double? = null,
    animation: CameraAnimation.Ease = CameraAnimation.Ease.Standard,
  ): Unit = coroutineScope {
    require(zoom == null || zoom.isFinite()) { "Zoom must be finite, was $zoom" }
    require(bearing == null || bearing.isFinite()) { "Bearing must be finite, was $bearing" }
    require(pitch == null || pitch.isFinite()) { "Pitch must be finite, was $pitch" }
    require(animation.duration.isFinite() && animation.duration >= Duration.ZERO) {
      "Duration must be finite and nonnegative, was ${animation.duration}"
    }
    val guard =
      gestureAuthority.beginProgrammatic(currentCoroutineContext()[Job], concurrent = true)
    attachmentAuthority
      .awaitAttachment()
      .animateCameraAround(
        anchor,
        zoom,
        bearing,
        pitch,
        CameraAnimation.Ease(from = animation) {
          duration = animation.duration.scaledBy(systemAnimatorDurationScale())
        },
        guard,
      )
  }

  /**
   * Waits for a viewport, then moves the camera to fit [boundingBox] with [animation]. A newer
   * full-camera assignment or accepted input cancels this call. Further partial updates follow
   * [animateCamera]'s replacement and coroutine-cancellation behavior. Detaching cancels the call.
   *
   * On Android, the system animator duration scale multiplies the duration of [animation]. A scale
   * of zero jumps to fit [boundingBox].
   *
   * When no camera fits, as described for [cameraForBounds], the camera stays where it is and a
   * warning is logged.
   *
   * @param fit See [cameraForBounds].
   */
  public suspend fun animateCameraToBounds(
    boundingBox: BoundingBox,
    fit: CameraFit = CameraFit(),
    animation: CameraAnimation = CameraAnimation.Fly.Standard,
  ): Unit = coroutineScope {
    val job = currentCoroutineContext()[Job]
    val guard = gestureAuthority.beginProgrammatic(job, supersededByAnyCommand = true)
    attachmentAuthority
      .awaitAttachment()
      .animateCameraToBounds(
        boundingBox,
        fit.bearing,
        fit.pitch,
        fit.cameraPadding,
        fit.fitPadding,
        animation.scaledBy(systemAnimatorDurationScale()),
        guard,
        onStarted = { gestureAuthority.clearSupersededByAnyCommand(job) },
      )
  }

  /**
   * Pans the map by [delta] in logical pixels, as a gesture would.
   *
   * [panBy], [scaleBy], and [fling] pass gestures that your code recognized. They follow the
   * settings in [org.maplibre.compose.interaction.GestureOptions] and the callbacks in
   * [org.maplibre.compose.interaction.MapInteractions], interrupt a camera animation in progress,
   * and report [CameraMoveReason.Gesture]. They and [click] do nothing while no map is presented.
   *
   * @param delta A positive x moves the content right.
   */
  public fun panBy(delta: DpOffset) {
    recognizedInput?.pan(delta)
  }

  /**
   * Scales the map by [factor], as a gesture would, keeping [anchor] fixed on screen. See [panBy].
   *
   * @param anchor A null anchor scales about the viewport center.
   */
  public fun scaleBy(factor: Double, anchor: DpOffset? = null) {
    recognizedInput?.scale(factor, anchor)
  }

  /**
   * Releases a pan at [velocity], in logical pixels per second: the map glides with the pan
   * momentum in [org.maplibre.compose.interaction.GestureOptions] until it stops or newer input
   * interrupts it. A release slower than the momentum's minimum speed does not move. See [panBy].
   */
  public fun fling(velocity: DpOffset) {
    recognizedInput?.fling(velocity)
  }

  /**
   * Dispatches a click at [offset], in logical pixels, to the click callbacks and interactive
   * layers. It doesn't move or stop the camera.
   */
  public fun click(offset: DpOffset) {
    recognizedInput?.click(offset)
  }

  internal fun overlayScreenLocationFromPosition(position: Position): DpOffset? {
    val attachment =
      currentMapAttachment ?: return viewportForTest?.screenLocationFromPosition(position)
    return attachment.overlayScreenLocationFromPosition(position)
  }

  internal fun overlayIsPositionOccluded(position: Position): Boolean {
    val attachment =
      currentMapAttachment ?: return viewportForTest?.isPositionOccluded(position) == true
    return attachment.overlayIsPositionOccluded(position)
  }

  /**
   * Waits for a viewport, then queries rendered features at [offset] in front-to-back render order.
   * Detaching the map surface during the query cancels it.
   *
   * A geometry that crosses the antimeridian may come back split into pieces, with longitudes past
   * ±180° in either direction. When several world copies are visible, the same source feature can
   * appear once per copy it occupies in the query area.
   */
  public suspend fun queryRenderedFeatures(
    offset: DpOffset,
    layerIds: Set<String>? = null,
    predicate: Expression<BooleanValue> = const(true),
  ): List<Feature<Geometry, JsonObject?>> =
    attachmentAuthority.awaitAttachment().queryRenderedFeatures(offset, layerIds, predicate)

  /**
   * Waits for a viewport, then queries rendered features that intersect [rect] in front-to-back
   * render order. Detaching the map surface during the query cancels it.
   *
   * A geometry that crosses the antimeridian may come back split into pieces, with longitudes past
   * ±180° in either direction. When several world copies are visible, the same source feature can
   * appear once per copy it occupies in the query area.
   */
  public suspend fun queryRenderedFeatures(
    rect: DpRect,
    layerIds: Set<String>? = null,
    predicate: Expression<BooleanValue> = const(true),
  ): List<Feature<Geometry, JsonObject?>> =
    attachmentAuthority.awaitAttachment().queryRenderedFeatures(rect, layerIds, predicate)

  /** Waits for the first viewport from the current or a future map attachment. */
  public suspend fun awaitViewport(): Viewport = attachmentAuthority.awaitViewport()

  internal fun reservePresentation(
    owner: MapPresentationOwnerToken = MapPresentationOwnerToken(),
  ): MapPresentationToken = lifecycle.reservePresentation(owner)

  internal fun publishPresentation(
    token: MapPresentationToken,
    session: MapSession,
  ) = lifecycle.publishPresentation(token, session)

  internal fun releasePresentation(token: MapPresentationToken, session: MapSession? = null) =
    lifecycle.releasePresentation(token, session)

  internal fun durableStyleCallbacks(): MapSessionCallbacks = MapStateCallbacks(this)

  private fun requireOpen() {
    check(!lifecycle.isClosed) { "The map state is closed" }
  }
}

@JvmInline internal value class MapPresentationToken(val value: Long)

internal class MapPresentationOwnerToken
