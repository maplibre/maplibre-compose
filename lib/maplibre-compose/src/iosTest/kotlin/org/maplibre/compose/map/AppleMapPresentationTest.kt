@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.maplibre.compose.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.mlnffi.AppleMlnFfiSurfaceController
import org.maplibre.compose.mlnffi.FfiTestPlatform
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiMapRenderer
import org.maplibre.compose.mlnffi.TestLatch
import org.maplibre.compose.mlnffi.runPlainComposeUiTest
import org.maplibre.compose.style.BaseStyle
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIWindow

class AppleMapPresentationTest {
  @Test
  fun standalone_styles_recompose_without_a_ui_host_and_close_synchronously() = withFixture { f ->
    val presentation = f.present()
    f.await { f.effects == 1 && f.composedColor == Color.Red }
    f.color = Color.Green
    f.await { f.composedColor == Color.Green }
    presentation.density = Density(2f, 1.5f)
    presentation.layoutDirection = LayoutDirection.Rtl
    f.await {
      f.composedDensity == Density(2f, 1.5f) && f.composedDirection == LayoutDirection.Rtl
    }
    presentation.isActive = false
    f.color = Color.Blue
    f.await { f.composedColor == Color.Blue }
    presentation.close()
    assertEquals(0, f.effects)
    assertFalse(f.state.isClosed)
    assertFailsWith<IllegalStateException> { presentation.isActive = true }
    f.present()
    f.await { f.effects == 1 && f.composedColor == Color.Blue }
  }

  @Test
  fun rejecting_a_duplicate_preserves_the_original_presentation() = withFixture { f ->
    val presentation = f.present()
    f.await { f.effects == 1 }
    assertFailsWith<IllegalStateException> { f.present() }
    f.color = Color.Green
    f.await { f.composedColor == Color.Green }
    assertEquals(1, f.effects)
    assertNull(presentation.failure)
  }

  @Test
  fun closing_the_state_disposes_the_standalone_composition() = withFixture { f ->
    val presentation = f.present()
    f.await { f.effects == 1 }
    f.state.close()
    f.await { presentation.isClosed && f.effects == 0 }
    assertFailsWith<IllegalStateException> {
      presentation.attachLayer(CAMetalLayer(), 32, 32, 1f)
    }
  }

  @Test
  fun style_effect_failure_is_observable_and_releases_the_state() = withFixture { f ->
    val presentation = f.present()
    f.await { f.effects == 1 }
    f.fail = true
    f.await { presentation.failure != null && f.effects == 0 }
    assertSame(f.expectedFailure, presentation.failure)
    assertFalse(f.state.isClosed)
    f.fail = false
    f.present()
    f.await { f.effects == 1 }
  }

  @Test
  fun layer_replacement_ignores_stale_bindings_and_supplies_style_density() = withFixture { f ->
    // No drawable consumer is needed for this attachment contract; inactive maps still compose.
    val presentation = f.present().apply { isActive = false }
    val first = presentation.attachLayer(CAMetalLayer(), 64, 64, 2f)
    f.await { f.composedDensity.density == 2f }
    val second = presentation.attachLayer(CAMetalLayer(), 64, 64, 3f)
    first.update(0, 0, Float.NaN)
    first.close()
    f.await { f.composedDensity.density == 3f }
    assertFailsWith<IllegalArgumentException> { second.update(0, 64, 1f) }
    assertFailsWith<IllegalArgumentException> {
      presentation.attachLayer(CAMetalLayer(), 64, 64, Float.NaN)
    }
    second.update(128, 64, 2f)
    f.await { f.composedDensity.density == 2f }
    second.close()
    f.await { f.composedDensity.density == 1f }
    second.update(0, 0, Float.NaN)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var released = false
    scope.launch {
      first.awaitClosed()
      second.awaitClosed()
      released = true
    }
    try {
      f.await { released }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun layer_reuse_waits_for_previous_controllers_and_reports_release_failure() = withFixture { f ->
    fun controller(onLost: () -> Unit) =
      AppleMlnFfiSurfaceController(
        renderer =
          object : MlnFfiMapRenderer {
            override val backend = MapRenderBackend.Metal

            override fun onSurfaceLost(session: MlnFfiMapHostSession) = onLost()

            // Losing the layer releases only the kept session's target.
            override fun onTargetLost(session: MlnFfiMapHostSession) = onLost()

            override fun render(
              host: MlnFfiMapHostSession,
              frame: MlnFfiMapFrame,
              captureProjection: Boolean,
            ) = MlnFfiFrameResult.AwaitUpdate

            override fun close() = Unit
          },
        logger = null,
        onFailure = {},
      )
    val presentation = AppleMapPresentation(f.state, MapPresentationOwnerToken(), MapViewOptions())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val releasing = TestLatch(1)
    val release = TestLatch(1)
    var releasedInTime = false
    var previousAttached = false
    val previous = controller {
      releasing.countDown()
      releasedInTime = release.await(5_000)
    }
    var currentReleases = 0
    var failRelease = false
    val expected = IllegalStateException("layer release failed")
    val current = controller {
      currentReleases++
      if (failRelease) throw expected
    }
    try {
      val layer = CAMetalLayer()
      val first = presentation.attachLayer(layer, 32, 32, 1f)
      first.attach(previous)
      previous.enqueueRenderer { previousAttached = true }
      awaitApple { previousAttached }
      first.detach(previous)
      first.attach(current)
      current.withRendererAccess {}
      first.close()
      var firstResult: Result<Unit>? = null
      scope.launch { firstResult = runCatching { first.awaitClosed() } }
      assertNull(firstResult, "The previous controller is still releasing this binding")
      release.countDown()
      awaitApple { firstResult != null }
      firstResult!!.getOrThrow()
      assertEquals(0L, releasing.count, "close finished before the renderer released")
      assertTrue(releasedInTime, "close waited for renderer release")
      assertEquals(1, currentReleases)

      val second = presentation.attachLayer(layer, 32, 32, 1f)
      second.attach(current)
      var currentAttached = false
      current.enqueueRenderer { currentAttached = true }
      awaitApple { currentAttached }
      // The old composition effect can dispose after public close and reuse of the same layer.
      first.detach(current)
      current.withRendererAccess {}
      assertEquals(1, currentReleases)
      failRelease = true
      second.close()
      var secondResult: Result<Unit>? = null
      scope.launch { secondResult = runCatching { second.awaitClosed() } }
      awaitApple { secondResult != null }
      assertSame(expected, secondResult!!.exceptionOrNull())
    } finally {
      release.countDown()
      presentation.close()
      previous.close()
      current.close()
      scope.cancel()
    }
  }

  @Test
  fun uikit_layout_attaches_resizes_and_detaches_the_public_view() = withFixture { f ->
    val presentation = f.present()
    val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
    val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
    try {
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await { f.state.viewport?.size?.width == 160.dp }
      assertEquals(120.dp, assertNotNull(f.state.viewport).size.height)
      view.setFrame(CGRectMake(0.0, 0.0, 80.0, 60.0))
      view.layoutIfNeeded()
      f.await { f.state.viewport?.size?.width == 80.dp }
      view.removeFromSuperview()
      // A detached view leaves style composition alive, and can be reinserted.
      f.color = Color.Green
      f.await { f.composedColor == Color.Green }
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await { f.state.viewport?.size?.width == 80.dp }
      presentation.close()
      view.removeFromSuperview()
      window.addSubview(view)
      view.layoutIfNeeded()
      assertNull(presentation.failure)
    } finally {
      view.removeFromSuperview()
    }
  }

  @Test
  fun inactivity_resizes_and_window_changes_keep_the_render_session() = withFixture { f ->
    val presentation = f.present()
    val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
    val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
    fun native() =
      (f.state.currentMapAttachment?.adapter as? MlnFfiMapSession)?.presentation
        as? NativePresentation
    // Each step waits on the session's own bookkeeping, not on a drawn frame, which a window that
    // isn't on screen may not get in time.
    try {
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await("the first render session") { native()?.attachCount == 1 }
      val native = assertNotNull(native())

      presentation.isActive = false
      f.await("the inactive map to let go of its layer") { native.releaseCount == 1 }
      presentation.isActive = true
      f.await("the reactivated map to take its layer back") { native.retargetCount == 1 }

      view.setFrame(CGRectMake(0.0, 0.0, 80.0, 60.0))
      view.layoutIfNeeded()
      f.await("the session to resize its layer") { native.resizeCount == 1 }

      view.removeFromSuperview()
      f.await("the detached map to let go of its layer") { native.releaseCount == 2 }
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await("the reattached map to take its layer back") { native.retargetCount == 2 }
      assertEquals(1, native.attachCount, "the map should have kept its one render session")
    } finally {
      view.removeFromSuperview()
    }
  }

  @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
  @Test
  fun compose_integration_inherits_locals_and_disposes_with_its_parent() {
    val local = staticCompositionLocalOf { "missing" }
    withFixture { f ->
      var inherited = ""
      var mounted by mutableStateOf(true)
      var value by mutableStateOf("first")
      var effects = 0
      val state =
        f.runtime.createMapState(BaseStyle.Empty) {
          val current = local.current
          SideEffect { inherited = current }
          DisposableEffect(Unit) {
            effects++
            onDispose { effects-- }
          }
        }
      runPlainComposeUiTest {
        setContent {
          CompositionLocalProvider(local provides value) {
            if (mounted) {
              val presentation =
                androidx.compose.runtime.remember {
                  AppleMapPresentation(state, MapPresentationOwnerToken(), MapViewOptions())
                }
              DisposableEffect(presentation) { onDispose { presentation.close() } }
              presentation.Content { _, _, _ -> }
            }
          }
        }
        waitUntil { inherited == "first" && effects == 1 }
        runOnIdle { value = "second" }
        waitUntil { inherited == "second" }
        runOnIdle { mounted = false }
        waitUntil { effects == 0 }
        runOnIdle {
          assertFalse(state.isClosed)
          assertNull(state.currentMapAttachment)
        }
      }
      state.close()
    }
  }
}

private class AppleFixture : AutoCloseable {
  private val cache = FfiTestPlatform.createCacheFile()
  val runtime = createMapRuntime { cacheFile = cache }
  var effects = 0
  var color by mutableStateOf(Color.Red)
  var fail by mutableStateOf(false)
  val expectedFailure = IllegalStateException("deliberate Apple presentation style failure")
  var composedColor: Color? = null
  var composedDensity = Density(1f)
  var composedDirection = LayoutDirection.Ltr
  val state =
    runtime.createMapState(BaseStyle.Empty) {
      DisposableEffect(Unit) {
        effects++
        onDispose { effects-- }
      }
      LaunchedEffect(fail) { if (fail) throw expectedFailure }
      val current = color
      val density = LocalDensity.current
      val direction = LocalLayoutDirection.current
      BackgroundLayer("background", color = const(current))
      SideEffect {
        composedColor = current
        composedDensity = density
        composedDirection = direction
      }
    }
  private val presentations = mutableListOf<AppleMapPresentation>()

  fun present(): AppleMapPresentation = AppleMapPresentation(state).also { presentations += it }

  /** Waits like [awaitApple], but throws an unexpected presentation failure right away. */
  fun await(what: String = "Apple map state", predicate: () -> Boolean) =
    awaitApple(what) {
      presentations.forEach { presentation ->
        // Kotlin/Native test reports omit the cause's message, so repeat it.
        presentation.failure
          ?.takeUnless { it === expectedFailure }
          ?.let { throw AssertionError("Apple map presentation failed: $it", it) }
      }
      predicate()
    }

  override fun close() {
    presentations.forEach { it.close() }
    state.close()
    runtime.close()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var finished = false
    scope.launch {
      runtime.awaitClosed()
      finished = true
    }
    try {
      awaitApple { finished }
    } finally {
      scope.cancel()
    }
    FfiTestPlatform.deleteCacheFile(cache)
  }
}

private fun withFixture(block: (AppleFixture) -> Unit) {
  checkAppleMainThread()
  AppleFixture().use(block)
}

/**
 * Runs the main run loop until [predicate] holds, without installing Compose UI's snapshot manager
 * or clock. The test runner holds the main thread, so main-queue work, including UIKit layout and
 * map callbacks, runs only here, as it would in an app's run loop.
 */
internal fun awaitApple(what: String = "Apple map state", predicate: () -> Boolean) {
  val deadline = NSProcessInfo.processInfo.systemUptime + 10.0
  while (!predicate()) {
    check(NSProcessInfo.processInfo.systemUptime < deadline) { "Timed out waiting for $what" }
    NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
  }
}
