package org.maplibre.compose.map

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.js.Date
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.testing.yieldToBrowser
import web.dom.document
import web.html.HTMLCanvasElement
import web.html.HTMLElement

class WebMapPresentationTest {
  @Test
  fun standalone_styles_render_recompose_and_dispose_without_a_compose_ui_host() =
    withWebFixture { f ->
      val presentation = f.present()
      presentation.attachContainer(f.host)
      f.await("the first composed style") {
        f.state.style.loadState == StyleLoadState.Ready && f.canvas() != null
      }
      val root = assertNotNull(f.host.firstElementChild).unsafeCast<org.w3c.dom.Element>()
      f.await("the first visible frame") { window.getComputedStyle(root).visibility == "visible" }
      f.host.style.visibility = "hidden"
      assertEquals("hidden", window.getComputedStyle(root).visibility)
      f.host.style.visibility = "visible"
      f.color = Color.Blue
      f.await("recomposed style") { f.composedColor == Color.Blue }
      presentation.layoutDirection = LayoutDirection.Rtl
      f.await("standalone composition locals") { f.direction == LayoutDirection.Rtl }

      // Inactivity stops rendering, but must not stop the standalone recomposer.
      presentation.isActive = false
      delay(50)
      val framesBefore = f.frameCount
      f.color = Color.Green
      f.host.style.width = "200px"
      f.await("style content while inactive") { f.composedColor == Color.Green }
      delay(150)
      assertEquals(framesBefore, f.frameCount)
      presentation.isActive = true
      f.await("resumed frame") { f.frameCount > framesBefore }
      presentation.close()
      assertEquals(0, f.effects)
      assertNull(f.host.firstElementChild)
      assertFalse(f.state.isClosed)
      assertFailsWith<IllegalStateException> { presentation.attachContainer(f.host) }
    }

  @Test
  fun attachments_resize_replace_and_preserve_the_session_and_detached_camera() =
    withWebFixture { f ->
      val presentation = f.present()
      val other = document.createElement("span")
      f.host.appendChild(other)
      val first = presentation.attachContainer(f.host)
      f.await("initial viewport") { f.state.viewport?.size?.width == 160.dp }
      val canvas = assertNotNull(f.canvas())
      f.host.style.width = "240px"
      f.host.style.height = "180px"
      f.await("container resize") {
        f.state.viewport?.size?.width == 240.dp &&
          f.state.viewport?.size?.height == 180.dp &&
          canvas.width >= 240
      }

      // Change the browser scale while a real ResizeObserver notification updates the viewport.
      val pixelRatio = js("Object.getOwnPropertyDescriptor(window, 'devicePixelRatio')")
      try {
        js("Object.defineProperty(window, 'devicePixelRatio', {configurable: true, value: 2.5})")
        f.host.style.width = "200px"
        f.await("fractional display scale") {
          canvas.width == 500 && f.density == 2.5f && f.state.viewport?.size?.width == 200.dp
        }
        assertNotNull(f.state.currentMapAttachment)
      } finally {
        if (pixelRatio == null) js("delete window.devicePixelRatio")
        else js("Object.defineProperty(window, 'devicePixelRatio', pixelRatio)")
      }

      f.host.style.width = "0px"
      f.host.style.height = "0px"
      f.await("zero-size hiding") {
        f.host.lastElementChild?.unsafeCast<HTMLElement>()?.style?.visibility == "hidden"
      }
      f.host.style.width = "160px"
      f.host.style.height = "120px"
      f.await("positive-size recovery") { f.state.viewport?.size?.width == 160.dp }
      val stableAttachment = assertNotNull(f.state.currentMapAttachment)

      val replacement = document.createElement("div").unsafeCast<HTMLElement>()
      replacement.style.cssText = "width:80px;height:60px"
      document.body.appendChild(replacement)
      try {
        val second = presentation.attachContainer(replacement)
        first.close()
        f.await("replacement viewport") { f.state.viewport?.size?.width == 80.dp }
        assertSame(stableAttachment, f.state.currentMapAttachment)
        assertTrue(replacement.contains(canvas))
        assertSame(other, f.host.firstElementChild)
        assertEquals(1, f.host.childElementCount)
        second.close()
        assertNull(replacement.firstElementChild)
        f.color = Color.Blue
        f.state.setCameraPosition(CameraPosition(zoom = 5.0))
        f.await("detached style and camera updates") {
          f.composedColor == Color.Blue && f.state.cameraPosition.zoom == 5.0
        }
        presentation.attachContainer(f.host)
        f.await("reattachment") { f.state.viewport?.size?.width == 160.dp }
        assertSame(stableAttachment, f.state.currentMapAttachment)
        assertEquals(5.0, f.state.cameraPosition.zoom)
        presentation.close()
        assertSame(other, f.host.firstElementChild)
        assertEquals(1, f.host.childElementCount)
      } finally {
        replacement.remove()
      }
    }

  @Test
  fun duplicate_presentations_do_not_disrupt_the_owner_and_state_close_disposes_it() =
    withWebFixture { f ->
      val presentation = f.present()
      presentation.attachContainer(f.host)
      f.await("style effects") { f.effects == 1 }
      assertFailsWith<IllegalStateException> { f.present() }
      f.color = Color.Blue
      f.await("blue recomposition") { f.composedColor == Color.Blue }
      assertEquals(1, f.effects)
      assertNull(presentation.failure)
      f.state.close()
      f.await("state closure cleanup") { f.effects == 0 && f.host.firstElementChild == null }
      assertFailsWith<IllegalStateException> { presentation.isActive = true }
    }

  @Test
  fun failed_style_effects_release_the_presentation_for_retry() = withWebFixture { f ->
    val presentation = f.present()
    presentation.attachContainer(f.host)
    f.await("initial render") { f.frameCount > 0 }
    f.fail = true
    f.await("failure cleanup") { presentation.failure != null && f.effects == 0 }
    assertSame(f.expectedFailure, presentation.failure)
    assertNull(f.host.firstElementChild)
    assertFalse(f.state.isClosed)
    f.fail = false
    val retry = f.present()
    retry.attachContainer(f.host)
    f.await("retry recovery") { f.effects == 1 && f.state.style.loadState == StyleLoadState.Ready }
  }
}

/** Uses only the browser event loop: no Compose UI test host, snapshot manager, or Skiko setup. */
private fun withWebFixture(block: suspend (WebFixture) -> Unit): Promise<Unit> =
  MainScope().promise {
    val fixture = WebFixture()
    try {
      block(fixture)
    } finally {
      fixture.close()
      fixture.runtime.awaitClosed()
    }
  }

private class WebFixture : AutoCloseable {
  val runtime = createMapRuntime()
  val host =
    document.createElement("div").unsafeCast<HTMLElement>().also {
      it.style.cssText = "width:160px;height:120px"
      document.body.appendChild(it)
    }
  var effects = 0
  var frameCount = 0
  var color by mutableStateOf(Color.Red)
  var fail by mutableStateOf(false)
  val expectedFailure = IllegalStateException("deliberate web presentation style failure")
  var composedColor: Color? = null
  var direction = LayoutDirection.Ltr
  var density = 1f
  private val scope = MainScope()
  val state =
    runtime.createMapState(baseStyle = BaseStyle.Empty) {
      DisposableEffect(Unit) {
        effects++
        onDispose { effects-- }
      }
      LaunchedEffect(fail) { if (fail) throw expectedFailure }
      val current = color
      val currentDirection = LocalLayoutDirection.current
      val currentDensity = LocalDensity.current.density
      BackgroundLayer("background") {
        color = const(current)
      }
      SideEffect {
        composedColor = current
        direction = currentDirection
        density = currentDensity
      }
    }

  init {
    scope.launch {
      state.events.collect { if (it is MapEvent.FrameRendered) frameCount++ }
    }
  }

  private val presentations = mutableListOf<WebMapPresentation>()

  fun present() = WebMapPresentation(state).also { presentations += it }

  fun canvas() = host.querySelector("canvas")?.unsafeCast<HTMLCanvasElement>()

  suspend fun await(description: String, condition: () -> Boolean) {
    val start = Date.now()
    while (!condition()) {
      presentations.forEach {
        assertNull(
          it.failure?.takeUnless { error -> error === expectedFailure },
          "Waiting for $description",
        )
      }
      check(Date.now() - start < 15_000) { "Timed out waiting for $description" }
      yieldToBrowser()
    }
  }

  override fun close() {
    scope.cancel()
    presentations.forEach { it.close() }
    host.remove()
    state.close()
    runtime.close()
  }
}
