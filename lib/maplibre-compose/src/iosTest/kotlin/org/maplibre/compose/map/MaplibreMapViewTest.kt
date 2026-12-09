@file:OptIn(kotlinx.cinterop.BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package org.maplibre.compose.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import org.maplibre.compose.map.internal.NonWebPresentationController
import org.maplibre.compose.map.internal.appleFramePacingView
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.NativePointer
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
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
  fun app_memory_pressure_frees_the_session_memory_until_the_presentation_closes() =
    withFixture { f ->
      val presentation = f.present()
      val window = UIWindow(frame = CGRectMake(0.0, 0.0, 320.0, 240.0))
      val view = MaplibreMapView(presentation, CGRectMake(0.0, 0.0, 160.0, 120.0))
      fun native() =
        (f.state.currentMapAttachment?.session)?.presentation as? NonWebPresentationController
      val center = NSNotificationCenter.defaultCenter
      try {
        window.addSubview(view)
        view.layoutIfNeeded()
        f.await("the first render session") { native()?.attachCount == 1 }
        val native = assertNotNull(native())

        listOf(
            UIApplicationDidReceiveMemoryWarningNotification,
            UIApplicationWillResignActiveNotification,
            UIApplicationDidEnterBackgroundNotification,
          )
          .forEachIndexed { index, name ->
            center.postNotificationName(name, null)
            f.await("the session to reduce its memory use") {
              native.memoryReductionCount == index + 1
            }
          }

        // An inactive map keeps its session without a layer, and still frees memory.
        presentation.isActive = false
        f.await("the inactive map to let go of its layer") { native.releaseCount == 1 }
        center.postNotificationName(UIApplicationDidReceiveMemoryWarningNotification, null)
        f.await("the inactive session to reduce its memory use") {
          native.memoryReductionCount == 4
        }

        // Closing stops observing before teardown queues the session's release, so the warning
        // asks nothing of a session on its way out.
        presentation.close()
        center.postNotificationName(UIApplicationDidReceiveMemoryWarningNotification, null)
        assertEquals(4, native.memoryReductionCount)
        assertEquals(1, native.attachCount, "the map should have kept its one render session")
        assertNull(presentation.failure)
      } finally {
        view.removeFromSuperview()
      }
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
