package org.maplibre.compose.map

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.mapInput
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MaxRenderRecoveryAttempts
import org.maplibre.compose.map.internal.androidVulkanFailed
import org.maplibre.compose.map.internal.simulateVulkanLoss
import org.maplibre.compose.overlay.MapOverlay
import org.maplibre.compose.overlay.include
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest

/** Exercises the public presenter with a real buffer consumer, without a Compose UI host. */
class AndroidMapPresentationTest {
  @Test
  fun declarative_content_survives_surface_replacement_density_changes_and_inactivity() =
    runMapTest {
      withSurfaceMap { fixture ->
        fixture.withConsumer(256, 192) { first ->
          fixture.withConsumer(320, 240) { second ->
            val oldBinding = fixture.onMain { presenter.attachSurface(first.surface, 256, 192, 1f) }
            first.awaitColor(Red)

            fixture.onMain { color = Color.Green }
            first.awaitColor(Green)

            val current = fixture.onMain { presenter.attachSurface(second.surface, 320, 240, 1f) }
            fixture.onMain {
              oldBinding.update(1, 1, 1f)
              oldBinding.close()
              oldBinding.close()
            }
            second.awaitColor(Green)
            fixture.awaitViewport(320f, 240f)
            assertTrue(first.surface.isValid, "Replacing a binding must not release its Surface")

            val beforeDensity = second.frames
            fixture.onMain { current.update(320, 240, 2f) }
            fixture.awaitViewport(160f, 120f)
            second.awaitColor(Green, after = beforeDensity)

            // Font scale changes composition locals without changing native engine compatibility.
            val originalConfiguration = fixture.configuration
            fixture.onMain {
              presenter.updateConfiguration(
                Configuration(originalConfiguration).apply { fontScale = 1.5f },
              )
            }
            second.awaitColor(Yellow)
            fixture.awaitViewport(160f, 120f)
            fixture.onMain { presenter.updateConfiguration(originalConfiguration) }
            second.awaitColor(Green)

            val dayConfiguration =
              Configuration(originalConfiguration).apply {
                uiMode =
                  (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    Configuration.UI_MODE_NIGHT_NO
              }
            fixture.onMain {
              checkNightConfiguration = true
              presenter.updateConfiguration(dayConfiguration)
            }
            second.awaitColor(Green)
            val nightConfiguration =
              Configuration(dayConfiguration).apply {
                uiMode =
                  (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    Configuration.UI_MODE_NIGHT_YES
              }
            fixture.onMain {
              presenter.updateConfiguration(nightConfiguration)
            }
            second.awaitColor(Magenta)
            fixture.onMain {
              checkNightConfiguration = false
              presenter.updateConfiguration(originalConfiguration)
            }
            second.awaitColor(Green)

            val beforeResize = second.frames
            fixture.onMain { current.update(240, 160, 2f) }
            fixture.awaitViewport(120f, 80f)
            second.awaitColor(Green, after = beforeResize)

            fixture.onMain { lifecycle.currentState = Lifecycle.State.CREATED }
            fixture.onMain { color = Color.Blue }
            fixture.onMain { lifecycle.currentState = Lifecycle.State.STARTED }
            second.awaitColor(Blue)

            fixture.onMain {
              current.close()
              current.close()
              presenter.close()
              presenter.close()
              assertNull(state.viewport)
              assertFalse(state.isClosed)
            }
            assertTrue(second.surface.isValid, "Closing a presenter must not release its Surface")

            val beforeReattach = second.frames
            fixture.onMain { presenter = newPresenter() }
            fixture.onMain { presenter.attachSurface(second.surface, 320, 240, 1f) }
            second.awaitColor(Blue, after = beforeReattach)
            fixture.awaitViewport(320f, 240f)
            fixture.onMain { assertNull(presenter.failure) }
          }
        }
      }
    }

  @Test
  fun vulkan_loss_keeps_the_surface_camera_and_style_on_open_gl() = runMapTest {
    try {
      withSurfaceMap { fixture ->
        fixture.withConsumer(256, 192) { consumer ->
          fixture.onMain { presenter.attachSurface(consumer.surface, 256, 192, 1f) }
          consumer.awaitColor(Red)
          val presentation = fixture.onMain {
            checkNotNull(state.currentMapAttachment).session.presentation
          }
          assumeTrue(presentation.backend == MapRenderBackend.Vulkan)
          val camera = fixture.onMain { state.cameraPosition }
          repeat(MaxRenderRecoveryAttempts + 1) {
            val before = presentation.attachCount
            presentation.simulateVulkanLoss()
            pollOnMain("the rebuilt session") {
              presentation.attachCount > before && presentation.isReady
            }
          }
          fixture.onMain {
            assertEquals(MapRenderBackend.OpenGl, presentation.backend)
            assertNull(presenter.failure)
            assertCameraPosition(camera, state.cameraPosition)
            color = Color.Green
          }
          consumer.awaitColor(Green)

          val before = consumer.frames
          fixture.onMain {
            presenter.close()
            presenter = newPresenter()
            presenter.attachSurface(consumer.surface, 256, 192, 1f)
          }
          consumer.awaitColor(Green, after = before)
          fixture.onMain {
            assertEquals(
              MapRenderBackend.OpenGl,
              state.currentMapAttachment?.session?.presentation?.backend,
            )
          }
        }
      }
    } finally {
      androidVulkanFailed = false
    }
  }

  @Test
  fun stopping_and_replacing_the_surface_keep_the_render_session() = runMapTest {
    withSurfaceMap { fixture ->
      fixture.withConsumer(256, 192) { first ->
        fixture.withConsumer(256, 192) { second ->
          fixture.onMain { presenter.attachSurface(first.surface, 256, 192, 1f) }
          first.awaitColor(Red)
          val presentation = fixture.onMain {
            checkNotNull(state.currentMapAttachment).session.presentation
          }
          // Session readiness is not Compose state, so poll it.
          pollOnMain("the presented session") { presentation.isReady }

          fixture.onMain { lifecycle.currentState = Lifecycle.State.CREATED }
          pollOnMain("the stopped session to let go of its Surface") { !presentation.isReady }
          fixture.onMain { color = Color.Green }
          val beforeStart = first.frames
          fixture.onMain { lifecycle.currentState = Lifecycle.State.STARTED }
          first.awaitColor(Green, after = beforeStart)
          pollOnMain("the resumed session") { presentation.isReady }
          val afterStart = presentation.retargetCount

          fixture.onMain { presenter.attachSurface(second.surface, 256, 192, 1f) }
          second.awaitColor(Green)
          pollOnMain("the replacement surface") { presentation.isReady }
          fixture.onMain { assertNull(presenter.failure) }
          // The session lets go of its target and takes the next one instead of attaching anew.
          assertEquals(1, presentation.attachCount)
          assertEquals(2, presentation.retargetCount, "after start: $afterStart")
        }
      }
    }
  }

  @Test
  fun recognized_gestures_use_logical_units_and_finish_camera_movement() = runMapTest {
    withSurfaceMap { fixture ->
      fixture.withConsumer(320, 240) { consumer ->
        fixture.onMain { presenter.attachSurface(consumer.surface, 320, 240, 2f) }
        consumer.awaitColor(Red)
        fixture.awaitViewport(160f, 120f)
        val initial = fixture.onMain { state.cameraPosition }

        fixture.onMain { showPoint = true }
        consumer.awaitColor(Green)
        fixture.onMain { state.click(DpOffset(80.dp, 60.dp)) }
        fixture.await("map and layer click dispatch") { clickedFeatures == 1 }
        fixture.onMain {
          assertEquals(listOf("map", "layer"), clickOrder)
          lastClick = null
        }

        var gestureStarts = 0
        val eventsJob =
          launch(Dispatchers.Main.immediate) {
            fixture.state.events.collect { if (it is MapEvent.GestureStarted) gestureStarts++ }
          }
        try {
          fixture.onMain { state.panBy(DpOffset(32.dp, 0.dp)) }
          fixture.await("pan to move the camera and finish") {
            state.cameraPosition.center.longitude < initial.center.longitude - 0.1 &&
              !state.cameraMotion.inProgress
          }
          val afterPan = fixture.onMain { state.cameraPosition }
          // The world is 512 * 2^zoom dp wide.
          val expectedLongitude = initial.center.longitude - 32.0 / (512.0 * 8.0) * 360.0
          assertEquals(expectedLongitude, afterPan.center.longitude, 0.01)
          fixture.onMain { assertEquals(1, gestureStarts) }

          fixture.onMain { state.scaleBy(2.0, DpOffset(80.dp, 60.dp)) }
          fixture.await("anchored scale to reach its zoom and finish") {
            abs(state.cameraPosition.zoom - initial.zoom - 1.0) < 0.01 &&
              !state.cameraMotion.inProgress
          }
          fixture.onMain {
            assertEquals(afterPan.center.longitude, state.cameraPosition.center.longitude, 0.01)
            assertEquals(afterPan.center.latitude, state.cameraPosition.center.latitude, 0.01)
            state.click(DpOffset(40.dp, 30.dp))
          }
          fixture.await("the click callback") { lastClick != null }
          fixture.onMain {
            val click = assertNotNull(lastClick)
            assertEquals(40f, click.x.value)
            assertEquals(30f, click.y.value)
          }

          val startsBeforeFling = fixture.onMain { gestureStarts }
          val beforeFling = fixture.onMain { state.cameraPosition.center.longitude }
          fixture.onMain { state.fling(DpOffset(2100.dp, 0.dp)) }
          fixture.await("fling to move the camera and settle") {
            state.cameraPosition.center.longitude < beforeFling - 0.1 &&
              !state.cameraMotion.inProgress
          }
          fixture.onMain {
            assertTrue(gestureStarts > startsBeforeFling)
            state.fling(DpOffset(2100.dp, 0.dp))
            presenter.close()
            assertFalse(state.cameraMotion.inProgress)
          }
        } finally {
          eventsJob.cancel()
        }
        val detached = fixture.onMain { state.cameraPosition }
        fixture.onMain {
          lastClick = null
          state.panBy(DpOffset(32.dp, 0.dp))
          state.scaleBy(2.0)
          state.fling(DpOffset(2100.dp, 0.dp))
          state.click(DpOffset(40.dp, 30.dp))
        }
        fixture.onMain {
          assertEquals(detached, state.cameraPosition)
          assertNull(lastClick)
          assertNull(presenter.failure)
        }
        assertTrue(consumer.surface.isValid)
      }
    }
  }

  @Test
  fun the_same_map_moves_between_direct_and_compose_hosts_with_its_camera_and_content() =
    runMapTest {
      withSurfaceMap { fixture ->
        fixture.withConsumer(256, 192) { consumer ->
          fixture.onMain { presenter.attachSurface(consumer.surface, 256, 192, 1f) }
          consumer.awaitColor(Red)
          val retainedCamera = CameraPosition(zoom = 4.0)
          fixture.onMain { state.moveCamera(retainedCamera.toCameraUpdate()) }
          fixture.await("the camera update before leaving the direct host") {
            state.cameraPosition.isCloseTo(retainedCamera)
          }
          fixture.onMain { presenter.close() }

          ActivityScenario.launch(SurfaceHandoffActivity::class.java).use { scenario ->
            scenario.onActivity { it.map = fixture.state }
            awaitScreenColor(android.graphics.Color.RED)
            fixture.onMain {
              assertCameraPosition(retainedCamera, state.cameraPosition)
              color = Color.Blue
            }
            awaitScreenColor(android.graphics.Color.BLUE)
            scenario.onActivity { it.map = null }
            fixture.await("Compose to release its presentation") { state.viewport == null }
          }

          val beforeReattach = consumer.frames
          fixture.onMain {
            presenter = newPresenter()
            presenter.attachSurface(consumer.surface, 256, 192, 1f)
          }
          consumer.awaitColor(Blue, after = beforeReattach)
          fixture.onMain {
            assertCameraPosition(retainedCamera, state.cameraPosition)
            assertNull(presenter.failure)
          }
        }
      }
    }

  @Test
  fun compose_input_in_another_host_pans_the_presented_map() = runMapTest {
    withSurfaceMap { fixture ->
      fixture.withConsumer(256, 192) { consumer ->
        fixture.onMain { presenter.attachSurface(consumer.surface, 256, 192, 1f) }
        consumer.awaitColor(Red)
        val initial = fixture.onMain { state.cameraPosition }

        ActivityScenario.launch(MapInputActivity::class.java).use { scenario ->
          lateinit var activity: MapInputActivity
          scenario.onActivity {
            activity = it
            it.map = fixture.state
          }
          // A touch that arrives before the node is placed misses it.
          fixture.await("the input node to be placed") { activity.isInputPlaced }
          var gestureStarts = 0
          val eventsJob =
            launch(Dispatchers.Main.immediate) {
              fixture.state.events.collect { if (it is MapEvent.GestureStarted) gestureStarts++ }
            }
          try {
            swipeRight()
            fixture.await("the swipe to pan the presented map and finish") {
              state.cameraPosition.center.longitude < initial.center.longitude - 0.1 &&
                !state.cameraMotion.inProgress
            }
            fixture.onMain { assertEquals(1, gestureStarts) }
          } finally {
            eventsJob.cancel()
          }
        }
      }
    }
  }

  @Test
  fun closing_a_map_with_an_attached_surface_leaves_the_borrowed_surface_valid() = runMapTest {
    withSurfaceMap { fixture ->
      fixture.withConsumer(256, 192) { consumer ->
        fixture.onMain { presenter.attachSurface(consumer.surface, 256, 192, 1f) }
        consumer.awaitColor(Red)
        fixture.onMain { state.close() }
        withTimeout(TimeoutMillis) { fixture.state.awaitClosed() }
        fixture.onMain {
          presenter.close()
          assertTrue(state.isClosed)
          assertNull(state.viewport)
        }
        assertTrue(consumer.surface.isValid)
      }
    }
  }
}

private class SurfaceMapFixture(val runtime: MapRuntime) {
  var color by mutableStateOf(Color.Red)
  var checkNightConfiguration by mutableStateOf(false)
  var showPoint by mutableStateOf(false)
  var lastClick by mutableStateOf<DpOffset?>(null)
  var clickedFeatures by mutableIntStateOf(0)
  val clickOrder = mutableListOf<String>()
  val state =
    runtime.createMapState(BaseStyle.Empty, cameraPosition = CameraPosition(zoom = 3.0)) {
      val localNight = LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK
      val contextNight = contextNightMode(LocalContext.current)
      val background =
        when {
          checkNightConfiguration && localNight != contextNight -> Color.Cyan
          checkNightConfiguration && localNight == Configuration.UI_MODE_NIGHT_YES -> Color.Magenta
          LocalDensity.current.fontScale > 1f -> Color.Yellow
          else -> color
        }
      BackgroundLayer("color") {
        color = const(background)
      }
      if (showPoint) {
        CircleLayer("point", source = rememberGeoJsonSource(GeoJsonData.JsonString(Point))) {
          color = const(Color.Green)
          radius = const(12.dp)
          interactions {
            onClick { event ->
              clickOrder += "layer"
              clickedFeatures += event.hits.size
              ClickResult.Consume
            }
          }
        }
      }
    }
  private val lifecycleOwner =
    object : LifecycleOwner {
      override val lifecycle =
        LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
    }
  val lifecycle: LifecycleRegistry
    get() = lifecycleOwner.lifecycle

  val configuration: Configuration
    get() = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration

  var presenter = newPresenter()

  fun newPresenter(): AndroidMapPresentation =
    AndroidMapPresentation(
      context = InstrumentationRegistry.getInstrumentation().targetContext,
      state = state,
      lifecycle = lifecycleOwner.lifecycle,
      interactions =
        org.maplibre.compose.interaction.MapInteractions {
          onClick { event ->
            clickOrder += "map"
            lastClick = event.screenOffset
            ClickResult.Pass
          }
        },
    )

  suspend fun withConsumer(width: Int, height: Int, action: suspend (SurfaceConsumer) -> Unit) {
    val consumer = SurfaceConsumer(width, height)
    try {
      action(consumer)
    } finally {
      try {
        onMain { presenter.close() }
      } finally {
        consumer.close()
      }
    }
  }

  suspend fun <T> onMain(action: SurfaceMapFixture.() -> T): T =
    withContext(Dispatchers.Main) { action() }

  suspend fun await(description: String, predicate: SurfaceMapFixture.() -> Boolean) =
    awaitOnMain(description) {
      presenter.failure?.let { throw AssertionError("Presentation failed", it) }
      predicate()
    }

  suspend fun awaitViewport(width: Float, height: Float) =
    await("viewport ${width}x$height dp") {
      state.viewport?.size?.let { it.width.value == width && it.height.value == height } == true
    }
}

private suspend fun withSurfaceMap(action: suspend (SurfaceMapFixture) -> Unit) {
  val cache = FfiTestPlatform.createCacheFile()
  val runtime = createMapRuntime { cacheFile = cache }
  try {
    val fixture = withContext(Dispatchers.Main) { SurfaceMapFixture(runtime) }
    try {
      action(fixture)
    } finally {
      fixture.onMain { presenter.close() }
    }
  } finally {
    runtime.close()
    try {
      withTimeout(TimeoutMillis) { runtime.awaitClosed() }
    } finally {
      FfiTestPlatform.deleteCacheFile(cache)
    }
  }
}

private suspend fun pollOnMain(description: String, condition: () -> Boolean) {
  try {
    withTimeout(TimeoutMillis) {
      while (!withContext(Dispatchers.Main) { condition() }) delay(10)
    }
  } catch (error: TimeoutCancellationException) {
    throw AssertionError("Timed out waiting for $description", error)
  }
}

private const val Point =
  """{"type":"Feature","geometry":{"type":"Point","coordinates":[0,0]},"properties":{}}"""
private const val TimeoutMillis = 10_000L
private const val Red = android.graphics.Color.RED
private const val Green = android.graphics.Color.GREEN
private const val Blue = android.graphics.Color.BLUE
private const val Yellow = android.graphics.Color.YELLOW
private const val Magenta = android.graphics.Color.MAGENTA

// Intentionally inspect resources as well as LocalConfiguration: the host must configure both.
@Suppress("LocalContextConfigurationRead")
private fun contextNightMode(context: Context): Int =
  context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

private fun CameraPosition.isCloseTo(other: CameraPosition): Boolean =
  abs(bearing - other.bearing) < 0.000001 &&
    abs(pitch - other.pitch) < 0.000001 &&
    abs(zoom - other.zoom) < 0.000001 &&
    abs(center.longitude - other.center.longitude) < 0.000001 &&
    abs(center.latitude - other.center.latitude) < 0.000001

private fun assertCameraPosition(expected: CameraPosition, actual: CameraPosition) {
  assertTrue(actual.isCloseTo(expected), "Expected camera $expected, actual=$actual")
}

/** The Activity supplies a real Compose host only for the handoff leg of the test. */
class SurfaceHandoffActivity : ComponentActivity() {
  var map by mutableStateOf<MapState?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      map?.let { state ->
        MaplibreMap(state = state, modifier = Modifier.fillMaxSize()) { include(MapOverlay {}) }
      }
    }
  }
}

/** Draws nothing: the map renders to a surface that a [AndroidMapPresentation] owns. */
class MapInputActivity : ComponentActivity() {
  var map by mutableStateOf<MapState?>(null)
  var isInputPlaced by mutableStateOf(false)
    private set

  @OptIn(ExperimentalMaplibreComposeApi::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      map?.let { state ->
        Box(Modifier.fillMaxSize().onPlaced { isInputPlaced = true }.mapInput(state))
      }
    }
  }
}

/** Injects a touch drag from the screen's center toward its right edge. */
private fun swipeRight() {
  val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
  val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
  val y = metrics.heightPixels / 2f
  val startX = metrics.widthPixels / 2f
  val downTime = SystemClock.uptimeMillis()
  fun inject(action: Int, x: Float) {
    val event =
      MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0).apply {
        source = InputDevice.SOURCE_TOUCHSCREEN
      }
    try {
      check(automation.injectInputEvent(event, true)) { "Touch injection failed" }
    } finally {
      event.recycle()
    }
  }
  inject(MotionEvent.ACTION_DOWN, startX)
  for (step in 1..10) inject(MotionEvent.ACTION_MOVE, startX + step * metrics.widthPixels / 40f)
  inject(MotionEvent.ACTION_UP, startX + metrics.widthPixels / 4f)
}

/**
 * Waits for the screen's center pixel to be [expected]. The screen reports no change to wait on, so
 * this takes a screenshot every 50 ms.
 */
private suspend fun awaitScreenColor(expected: Int) {
  var actual: Int? = null
  try {
    withTimeout(TimeoutMillis) {
      while (true) {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        if (screenshot != null) {
          try {
            actual = screenshot.getPixel(screenshot.width / 2, screenshot.height / 2)
          } finally {
            screenshot.recycle()
          }
          if (actual == expected) return@withTimeout
        }
        delay(50)
      }
    }
  } catch (error: Throwable) {
    throw AssertionError("Expected Compose screen color $expected, latest=$actual", error)
  }
}
