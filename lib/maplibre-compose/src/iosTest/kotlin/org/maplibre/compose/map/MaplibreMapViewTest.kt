@file:OptIn(kotlinx.cinterop.BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package org.maplibre.compose.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import org.maplibre.compose.map.internal.NonWebPresentationController
import org.maplibre.compose.map.internal.appleFramePacingView
import org.maplibre.compose.map.internal.observeAppMemoryPressure
import org.maplibre.compose.map.internal.rendersOnAttach
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.NativePointer
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UISceneActivationStateBackground
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneActivationStateForegroundInactive
import platform.UIKit.UISceneActivationStateUnattached
import platform.UIKit.UISceneDidActivateNotification
import platform.UIKit.UISceneDidEnterBackgroundNotification
import platform.UIKit.UISceneWillDeactivateNotification
import platform.UIKit.UIView
import platform.UIKit.UIWindow

class MaplibreMapViewTest {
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
      (f.state.currentMapAttachment?.session)?.presentation as? NonWebPresentationController
    // Each step waits on the session's own bookkeeping, not on a drawn frame, which a window that
    // isn't on screen may not get in time.
    try {
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await("the first render session") { native()?.attachCount == 1 }
      val native = assertNotNull(native())
      val viewPointer = NativePointer.ofAddress(view.objcPtr().toLong())
      assertEquals(FramePacingOptions(view = viewPointer), native.lastPacing)

      presentation.isActive = false
      f.await("the inactive map to let go of its layer") { native.releaseCount == 1 }
      presentation.isActive = true
      f.await("the reactivated map to take its layer back") { native.retargetCount == 1 }

      view.setFrame(CGRectMake(0.0, 0.0, 80.0, 60.0))
      view.layoutIfNeeded()
      f.await("the session to resize its layer") { native.resizeCount == 1 }

      view.removeFromSuperview()
      f.await("the detached map to let go of its layer") { native.releaseCount == 2 }
      // Force a recomposition while detached so a scale fallback would recreate the session.
      f.color = Color.Green
      f.await { f.composedColor == Color.Green }
      window.addSubview(view)
      view.layoutIfNeeded()
      f.await("the reattached map to take its layer back") { native.retargetCount == 2 }
      assertEquals(1, native.attachCount, "the map should have kept its one render session")
    } finally {
      view.removeFromSuperview()
    }
  }

  @Test
  fun an_inactive_scene_stops_its_map_at_once_until_it_and_the_host_are_both_active() =
    withFixture { f ->
      val presentation = f.present()
      val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
      val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
      try {
        window.addSubview(view)
        view.layoutIfNeeded()
        val scene = assertNotNull(window.windowScene)
        val otherScene = Any()
        assertPausesWhileInactive(
          f,
          presentation,
          deactivate = { post(UISceneWillDeactivateNotification, scene) },
          activate = {
            post(UISceneDidActivateNotification, scene)
            // Another scene leaves the map alone.
            post(UISceneWillDeactivateNotification, otherScene)
          },
        )
      } finally {
        view.removeFromSuperview()
      }
    }

  @Test
  fun a_scene_entering_the_background_stops_its_map_at_once() = withFixture { f ->
    val presentation = f.present()
    val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
    val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
    try {
      window.addSubview(view)
      view.layoutIfNeeded()
      val scene = assertNotNull(window.windowScene)
      // A map that attached after deactivation began has only this notification to stop it.
      assertPausesWhileInactive(
        f,
        presentation,
        deactivate = { post(UISceneDidEnterBackgroundNotification, scene) },
        activate = { post(UISceneDidActivateNotification, scene) },
      )
    } finally {
      view.removeFromSuperview()
    }
  }

  @Test
  fun a_map_renders_on_attach_unless_its_scene_or_app_is_in_the_background() {
    assertTrue(rendersOnAttach(UISceneActivationStateForegroundActive))
    // A launching scene stays inactive until UIKit has presented it.
    assertTrue(rendersOnAttach(UISceneActivationStateForegroundInactive))
    assertFalse(rendersOnAttach(UISceneActivationStateBackground))
    assertFalse(rendersOnAttach(UISceneActivationStateUnattached))
    assertTrue(rendersOnAttach(UIApplicationState.UIApplicationStateActive))
    assertTrue(rendersOnAttach(UIApplicationState.UIApplicationStateInactive))
    assertFalse(rendersOnAttach(UIApplicationState.UIApplicationStateBackground))
  }

  @Test
  fun a_layer_without_a_view_follows_the_app_activation() = withFixture { f ->
    val presentation = f.present()
    presentation.attachLayer(CAMetalLayer(), 160, 120, 1f)
    assertPausesWhileInactive(
      f,
      presentation,
      deactivate = { post(UIApplicationWillResignActiveNotification, null) },
      activate = { post(UIApplicationDidBecomeActiveNotification, null) },
    )
  }

  @Test
  fun app_notifications_reduce_renderer_memory_even_after_the_layer_is_released() =
    withFixture { f ->
      val presentation = f.present()
      val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
      val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
      fun native() =
        f.state.currentMapAttachment?.session?.presentation as? NonWebPresentationController
      try {
        window.addSubview(view)
        view.layoutIfNeeded()
        f.await("the first render session") { native()?.attachCount == 1 }
        val native = assertNotNull(native())

        post(UIApplicationDidReceiveMemoryWarningNotification, null)
        f.await("memory reduction while active") { native.memoryReductionCount == 1 }

        post(UISceneWillDeactivateNotification, assertNotNull(window.windowScene))
        assertEquals(1, native.releaseCount)
        post(UIApplicationWillResignActiveNotification, null)
        f.await("memory reduction on resigning active") { native.memoryReductionCount == 2 }
        post(UIApplicationDidEnterBackgroundNotification, null)
        f.await("memory reduction on entering the background") { native.memoryReductionCount == 3 }

        view.removeFromSuperview()
        post(UIApplicationDidReceiveMemoryWarningNotification, null)
        f.await("memory reduction without a view") { native.memoryReductionCount == 4 }

        assertEquals(1, native.attachCount)
        assertNull(presentation.failure)
      } finally {
        view.removeFromSuperview()
      }
    }

  @Test
  fun memory_pressure_waits_for_synchronous_deactivation_and_stops_after_close() {
    var calls = 0
    assertNotNull(observeAppMemoryPressure { calls++ }).use {
      post(UIApplicationWillResignActiveNotification, null)
      assertEquals(0, calls, "Layer release must run before memory cleanup")
      awaitApple { calls == 1 }
    }
    post(UIApplicationDidReceiveMemoryWarningNotification, null)
    var settled = false
    postAppleMain { settled = true }
    awaitApple { settled }
    assertEquals(1, calls)
  }

  @Test
  fun frame_pacing_resolves_a_uiview_only_while_it_is_in_a_window() {
    val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
    val view = UIView(frame = CGRectMake(0.0, 0.0, 160.0, 120.0))
    val layer = CAMetalLayer()
    try {
      assertNull(appleFramePacingView(layer, view))
      window.addSubview(view)
      assertEquals(
        NativePointer.ofAddress(view.objcPtr().toLong()),
        appleFramePacingView(layer, view),
      )
      view.removeFromSuperview()
      assertNull(appleFramePacingView(layer, view))
    } finally {
      view.removeFromSuperview()
    }
  }
}

private fun post(name: String?, sender: Any?) =
  NSNotificationCenter.defaultCenter.postNotificationName(name, sender)

/**
 * Checks that [deactivate] stops [presentation]'s rendering before it returns, and that the map
 * renders again only once [activate] has run and the host is active, in either order. Then checks
 * that a closed presentation ignores both.
 */
private fun assertPausesWhileInactive(
  f: AppleFixture,
  presentation: AppleMapPresentation,
  deactivate: () -> Unit,
  activate: () -> Unit,
) {
  fun native() =
    (f.state.currentMapAttachment?.session)?.presentation as? NonWebPresentationController
  // Runs the main queue past the work queued so far, and past the frames that work queued.
  fun settle() =
    repeat(2) {
      var reached = false
      postAppleMain { reached = true }
      f.await("the main queue") { reached }
    }
  f.await("the first render session") { native()?.attachCount == 1 }
  val native = assertNotNull(native())

  // The session lets go of its layer before the notification returns.
  deactivate()
  assertEquals(1, native.releaseCount)
  activate()
  f.await("the active map to take its layer back") { native.retargetCount == 1 }

  // The host stops first, as Compose does at ON_STOP, and starts before the scene is active.
  presentation.isActive = false
  f.await("the inactive host's map to let go of its layer") { native.releaseCount == 2 }
  deactivate()
  presentation.isActive = true
  settle()
  assertEquals(1, native.retargetCount, "a map should not render while its scene is inactive")
  activate()
  f.await("the map to take its layer back") { native.retargetCount == 2 }
  assertEquals(2, native.releaseCount)

  // The scene becomes active before the host starts again.
  deactivate()
  assertEquals(3, native.releaseCount)
  presentation.isActive = false
  activate()
  settle()
  assertEquals(2, native.retargetCount, "a map should not render while its host is inactive")
  presentation.isActive = true
  f.await("the map to take its layer back") { native.retargetCount == 3 }

  // A closed presentation stops observing.
  deactivate()
  presentation.close()
  activate()
  settle()
  assertEquals(3, native.retargetCount)
  assertEquals(1, native.attachCount, "the map should have kept its one render session")
  assertNull(presentation.failure)
}
