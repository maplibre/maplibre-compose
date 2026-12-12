package org.maplibre.compose.testing

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.SnapshotStyleOwnership
import org.maplibre.compose.map.evaluateStyleComposition
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapSessionCallbacks
import org.maplibre.compose.map.internal.MapStateCallbacks
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.toBaseStyleContext

/**
 * A real MapLibre Native map session, driven frame by frame by the test. Every wait suspends: in
 * the browser the map runs on the thread the test is on.
 */
internal interface MapFixture : AutoCloseable {

  val session: MapSession

  /** Public logical-map surface exercised by style-handle tests. */
  val state: MapState

  val style: StyleBinding?

  val events: RecordingList<String>

  /** Every [MapEvent] the session posted through the adapter callbacks. */
  val engineEvents: RecordingList<MapEvent>

  val errors: RecordingList<String>

  suspend fun loadStyle(style: BaseStyle, timeout: Duration = 60.seconds)

  /** Renders until the map has drawn once. */
  suspend fun awaitMapReady(timeout: Duration = 30.seconds)

  /** Changes the logical viewport on the next rendered frame. */
  fun resize(extent: MapExtent)

  suspend fun pump(frames: Int = 30)

  /** A camera transition and a tile load both advance from inside a render. */
  suspend fun pumpUntil(
    description: String,
    timeout: Duration = 30.seconds,
    condition: suspend () -> Boolean,
  )

  /**
   * Renders only the frames the map asks for, until it has asked for none across [quiet]. An
   * unconditional pump would sustain what it is measuring: a frame is itself something MapLibre
   * responds to.
   */
  suspend fun settle(quiet: Duration = 500.milliseconds, timeout: Duration = 30.seconds)

  /**
   * Renders one frame and reads a pixel of it, in physical pixels from the top left. One call
   * because the browser's drawing buffer is not promised to survive a turn of the event loop.
   */
  suspend fun readPixel(x: Int, y: Int): RgbaPixel

  suspend fun <T> awaitWhileRendering(
    description: String,
    timeout: Duration = 30.seconds,
    block: suspend () -> T,
  ): T

  /** Closes the session but not the fixture. */
  fun closeSession()

  companion object {
    const val StyleLoaded: String = "styleLoaded"

    const val StyleReady: String = "styleReady"

    /** Big enough for tiles to be selected at zoom 0 and for a query to have something to hit. */
    val DefaultExtent: MapExtent =
      MapExtent.fromLogical(width = 512, height = 512, scaleFactor = 1.0)

    val RetinaExtent: MapExtent =
      MapExtent.fromLogical(width = 512, height = 512, scaleFactor = 2.0)
  }
}

internal data class RgbaPixel(val red: Int, val green: Int, val blue: Int, val alpha: Int) {
  /** Two backends rasterize the same colour a channel or so apart. */
  fun isNear(other: RgbaPixel, tolerance: Int = 4): Boolean =
    abs(red - other.red) <= tolerance &&
      abs(green - other.green) <= tolerance &&
      abs(blue - other.blue) <= tolerance &&
      abs(alpha - other.alpha) <= tolerance
}

internal suspend fun MapFixture.pumpUntilPixel(
  description: String,
  x: Int,
  y: Int,
  expected: RgbaPixel,
  timeout: Duration = 30.seconds,
) {
  val deadline = TimeSource.Monotonic.markNow() + timeout
  var pixel = readPixel(x, y)
  while (!pixel.isNear(expected)) {
    check(deadline.hasNotPassedNow()) {
      "Timed out waiting for $description: ($x, $y) was $pixel, not $expected. Errors: $errors"
    }
    pump(frames = 1)
    pixel = readPixel(x, y)
  }
}

internal expect fun createMapFixture(extent: MapExtent = MapFixture.DefaultExtent): MapFixture

/**
 * Runs [block] with a real runtime on disposable storage that loads accepted resources from
 * [provider], and closes the runtime afterward.
 */
internal expect suspend fun withTestMapRuntime(
  provider: MapResourceProvider? = null,
  plugins: List<org.maplibre.compose.map.MapPlugin> = emptyList(),
  block: suspend (MapRuntime) -> Unit,
)

/** Evaluates real composables, then publishes and reconciles through the map's production paths. */
internal suspend fun MapFixture.declare(
  density: Density = Density(1f),
  ownership: SnapshotStyleOwnership = SnapshotStyleOwnership.Empty,
  content: @Composable @MaplibreComposable () -> Unit,
) {
  awaitMapReady()
  val revision =
    evaluateStyleComposition(
      content,
      checkNotNull(style).toBaseStyleContext(),
      checkNotNull(session.getViewport()),
      density,
      LayoutDirection.Ltr,
      ownership,
    )
  state.styleAuthority.applyStyleRevision(session, checkNotNull(style), revision)
}

internal expect fun skipMapTest(reason: String): Nothing

/** Skips the test where this platform's runtime has no offscreen snapshot backend. */

/** What a suspending test body hands back: `Unit` on the JVM, and a `Promise` in the browser. */
expect class MapTestResult

internal expect fun runMapTest(block: suspend CoroutineScope.() -> Unit): MapTestResult

internal class RecordingMapCallbacks(
  private val beforeStyleChanged: (MapSession, StyleBinding?) -> Unit = { _, _ -> },
) : MapSessionCallbacks {

  private var callbacks: MapSessionCallbacks? = null

  fun bindState(state: MapState) {
    callbacks = MapStateCallbacks(state) { map, _ -> callbacks?.onViewportChanged(map) }
  }

  val events: RecordingList<String> = RecordingList()

  val engineEvents: RecordingList<MapEvent> = RecordingList()

  val errors: RecordingList<String> = RecordingList()

  var style: StyleBinding? = null
    private set

  override fun onStyleChanged(map: MapSession, style: StyleBinding?) {
    beforeStyleChanged(map, style)
    this.style = style
    callbacks?.onStyleChanged(map, style)
    events += if (style == null) "styleChanged(null)" else MapFixture.StyleLoaded
  }

  override fun onStyleReady(map: MapSession) {
    callbacks?.onStyleReady(map)
    events += MapFixture.StyleReady
  }

  override fun onStyleFailed(map: MapSession, reason: String?) {
    callbacks?.onStyleFailed(map, reason)
    errors += "styleFailed: $reason"
  }

  override fun onStyleSourcesChanged(map: MapSession, sourceId: String) {
    callbacks?.onStyleSourcesChanged(map, sourceId)
  }

  override fun onEvent(map: MapSession, event: MapEvent) {
    engineEvents += event
    callbacks?.onEvent(map, event)
  }

  override fun resolveMissingImage(map: MapSession, imageId: String) {
    callbacks?.resolveMissingImage(map, imageId)
  }

  override fun onGestureActive(map: MapSession, active: Boolean) {
    events += "gesture($active)"
    callbacks?.onGestureActive(map, active)
  }

  override fun onGestureMoved(map: MapSession, components: Set<CameraComponent>) {
    events += "moved(${components.sorted().joinToString()})"
    callbacks?.onGestureMoved(map, components)
  }

  override fun onViewportChanged(map: MapSession) {
    events += "viewportChanged"
    callbacks?.onViewportChanged(map)
  }

  override fun onCameraMotionChanged(map: MapSession) {
    callbacks?.onCameraMotionChanged(map)
  }
}
