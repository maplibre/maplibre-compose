package org.maplibre.compose.testing

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.createEngineMapRuntime
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapStateCallbacks
import org.maplibre.compose.map.internal.TestMapMain
import org.maplibre.compose.map.internal.withHangWatchdog
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleSnapshot

/** The map runs on threads of its own, so blocking the test thread in a wait stops nothing. */
internal class NonWebMapFixture(val bridge: BridgeMapFixture) : MapFixture {

  override val state = bridge.state

  init {
    state.moveCamera(CameraUpdate(zoom = 0.0))
  }

  override val session: MapSession
    get() = bridge.session

  override val style: StyleBinding?
    get() = bridge.style

  override val events: RecordingList<String>
    get() = bridge.events

  override val engineEvents: RecordingList<MapEvent>
    get() = bridge.engineEvents

  override val errors: RecordingList<String>
    get() = bridge.errors

  override suspend fun loadStyle(style: BaseStyle, timeout: Duration) {
    bridge.loadStyle(style, timeout)
    bridge.session.reconcileStyleRevision(StyleSnapshot.Empty)
    MapStateCallbacks(state).onStyleReady(bridge.session)
    pumpUntil("the loaded style to be ready", timeout) {
      state.style.loadState == StyleLoadState.Ready
    }
  }

  override suspend fun awaitMapReady(timeout: Duration) {
    bridge.awaitRendered(timeout)
  }

  override fun resize(extent: MapExtent) {
    bridge.extent = extent
  }

  override suspend fun pump(frames: Int) {
    bridge.awaitFrames(frames)
  }

  override suspend fun pumpUntil(
    description: String,
    timeout: Duration,
    condition: suspend () -> Boolean,
  ) {
    bridge.awaitUntil(description, timeout, condition)
  }

  /** Reads the last presented frame, once the map has rendered. */
  override suspend fun readPixel(x: Int, y: Int): RgbaPixel {
    bridge.awaitRendered()
    return bridge.readPixel(x, y)
  }

  override suspend fun settle(quiet: Duration, timeout: Duration) {
    bridge.awaitSettled(quiet, timeout)
  }

  override suspend fun <T> awaitWhileRendering(
    description: String,
    timeout: Duration,
    block: suspend () -> T,
  ): T = bridge.awaitWhileRendering(description, timeout, block)

  override fun closeSession() {
    state.close()
  }

  override fun close() {
    bridge.close()
  }
}

internal actual fun createMapFixture(extent: MapExtent): MapFixture =
  NonWebMapFixture(BridgeMapFixture.create(extent))

internal actual suspend fun withTestMapRuntime(
  provider: MapResourceProvider?,
  plugins: List<org.maplibre.compose.map.MapPlugin>,
  fallbackFontFaces: List<org.maplibre.compose.style.FontFace>,
  block: suspend (MapRuntime) -> Unit,
) {
  FfiTestPlatform.initialize()
  val cacheFile = FfiTestPlatform.createCacheFile()
  val runtime =
    createEngineMapRuntime(
      EngineRuntimeOptions(
        cacheFile = cacheFile,
        maximumCacheSizeBytes = null,
        resourceProvider = provider,
        mainDispatcher = TestMapMain.dispatcher,
        plugins = plugins,
        fallbackFontFaces = fallbackFontFaces,
      ),
    )
  try {
    block(runtime)
  } finally {
    withContext(NonCancellable) {
      try {
        runtime.close()
        runtime.awaitClosed()
      } finally {
        FfiTestPlatform.deleteCacheFile(cacheFile)
      }
    }
  }
}

actual typealias MapTestResult = Unit

/**
 * Runs [block] on [TestMapMain], the maps' main thread, and then the cleanup it deferred.
 *
 * The watchdog dumps every thread just before the timeout, so a hang names the call it is stuck in,
 * and ends the process if a blocked thread keeps the test alive a minute past it.
 */
internal actual fun runMapTest(block: suspend CoroutineScope.() -> Unit): MapTestResult =
  withHangWatchdog(
    dumpAfter = MapTestTimeout - 10.seconds,
    haltAfter = MapTestTimeout + 1.minutes,
  ) {
    runTest(timeout = MapTestTimeout) {
      withContext(TestMapMain.dispatcher) {
        try {
          block()
        } finally {
          withContext(NonCancellable) { TestMapMain.runCleanups() }
        }
      }
    }
  }

private val MapTestTimeout = 3.minutes

internal actual fun skipMapTest(reason: String): Nothing =
  org.maplibre.compose.map.internal.FfiTestPlatform.skip(reason)
