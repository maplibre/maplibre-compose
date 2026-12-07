package org.maplibre.compose.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem
import org.maplibre.compose.map.internal.runFfiComposeUiTest
import org.maplibre.compose.style.BaseStyle

@OptIn(ExperimentalTestApi::class)
class DesktopPresentationHostLifetimeTest {
  private val cacheFile = FfiTestPlatform.createCacheFile()
  private val runtimeOptions =
    EngineRuntimeOptions(cacheFile = cacheFile, maximumCacheSizeBytes = null)

  @AfterTest
  fun cleanUp() {
    FfiTestPlatform.deleteCacheFile(cacheFile)
  }

  @Test
  fun replacing_a_compatible_presentation_host_keeps_the_runtime_logical_map_and_engine() =
    runFfiComposeUiTest {
      // This host never gets a GPU context, so its frame-clock retries never become idle.
      mainClock.autoAdvance = false
      val runtime = createEngineMapRuntime(runtimeOptions)
      val state = runtime.createMapState(baseStyle = BaseStyle.Empty)
      var host by
        mutableStateOf(
          contextlessPresentationHost("same"),
          referentialEqualityPolicy(),
        )

      setContent {
        ProvideDesktopMapPresentationHost(host) {
          MaplibreMap(state = state)
        }
      }
      waitUntil(timeoutMillis = 10_000) {
        mainClock.advanceTimeByFrame()
        state.currentMapAttachment != null
      }
      val firstPresentation = requireNotNull(state.currentMapAttachment)
      val engine = firstPresentation.session

      runOnIdle { host = contextlessPresentationHost("same") }
      waitUntil(timeoutMillis = 10_000) {
        mainClock.advanceTimeByFrame()
        state.currentMapAttachment != null && state.currentMapAttachment !== firstPresentation
      }

      assertTrue(!firstPresentation.isValid)
      assertNotSame(firstPresentation, state.currentMapAttachment)
      assertSame(engine, requireNotNull(state.currentMapAttachment).session)
      assertSame(runtime, state.runtime)
      assertTrue(!runtime.isClosed)
      assertTrue(!state.isClosed)

      runtime.close()
      runtime.awaitClosed()
    }

  @Test
  fun closing_a_presented_state_allows_later_recomposition() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val runtime = createEngineMapRuntime(runtimeOptions)
    val state = runtime.createMapState(baseStyle = BaseStyle.Empty)
    var host by mutableStateOf(contextlessPresentationHost("initial"), referentialEqualityPolicy())
    setContent {
      ProvideDesktopMapPresentationHost(host) { MaplibreMap(state = state) }
    }
    waitUntil(timeoutMillis = 10_000) {
      mainClock.advanceTimeByFrame()
      state.currentMapAttachment != null
    }
    runOnIdle { state.close() }
    state.awaitClosed()
    runOnIdle { host = contextlessPresentationHost("replacement") }
    mainClock.advanceTimeByFrame()
    runOnIdle { assertTrue(state.currentMapAttachment == null) }
    runtime.close()
    runtime.awaitClosed()
  }

  @Test
  fun null_presentation_host_keeps_composition_mounted_until_a_host_arrives() =
    runFfiComposeUiTest {
      mainClock.autoAdvance = false
      val runtime = createEngineMapRuntime(runtimeOptions)
      val state = runtime.createMapState(baseStyle = BaseStyle.Empty)
      var host by mutableStateOf<DesktopMapPresentationHost?>(null, referentialEqualityPolicy())
      var rememberedTokens = 0

      setContent {
        ProvideDesktopMapPresentationHost(host) {
          remember { ++rememberedTokens }
          MaplibreMap(state = state)
        }
      }

      mainClock.advanceTimeByFrame()
      assertNull(state.currentMapAttachment)
      assertTrue(rememberedTokens == 1)

      runOnIdle { host = contextlessPresentationHost("first") }
      waitUntil(timeoutMillis = 10_000) {
        mainClock.advanceTimeByFrame()
        state.currentMapAttachment != null
      }
      val firstPresentation = requireNotNull(state.currentMapAttachment)
      assertTrue(rememberedTokens == 1)

      runOnIdle { host = null }
      waitUntil(timeoutMillis = 10_000) {
        mainClock.advanceTimeByFrame()
        state.currentMapAttachment == null
      }
      assertTrue(!firstPresentation.isValid)
      assertTrue(rememberedTokens == 1)

      runOnIdle { host = contextlessPresentationHost("second") }
      waitUntil(timeoutMillis = 10_000) {
        mainClock.advanceTimeByFrame()
        state.currentMapAttachment != null
      }
      assertNotSame(firstPresentation, state.currentMapAttachment)
      assertTrue(rememberedTokens == 1)

      runtime.close()
      runtime.awaitClosed()
    }

  @Test
  fun missing_presentation_host_still_throws() = runFfiComposeUiTest {
    val runtime = createEngineMapRuntime(runtimeOptions)
    val state = runtime.createMapState(baseStyle = BaseStyle.Empty)

    try {
      assertFailsWith<IllegalStateException> { setContent { MaplibreMap(state = state) } }
    } finally {
      runtime.close()
      runtime.awaitClosed()
    }
  }

  @Test
  fun inspection_mode_does_not_require_a_presentation_host() = runFfiComposeUiTest {
    val runtime = createEngineMapRuntime(runtimeOptions)
    val state = runtime.createMapState(baseStyle = BaseStyle.Empty)

    setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) { MaplibreMap(state = state) }
    }

    waitForIdle()
    assertTrue(state.currentMapAttachment == null)
    runtime.close()
    runtime.awaitClosed()
  }

  @Test
  fun unavailable_backend_leaves_map_state_open_and_allows_switching_back() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val runtime = createEngineMapRuntime(runtimeOptions)
    val unsupported =
      if (HostOperatingSystem.current() == HostOperatingSystem.Macos) RenderBackend.OpenGl
      else RenderBackend.Metal
    var requestedBackend by mutableStateOf<RenderBackend?>(unsupported)
    var tick by mutableStateOf(0)
    var rememberedState: MapState? = null
    val host = contextlessPresentationHost("host")

    setContent {
      @Suppress("UNUSED_EXPRESSION") tick
      val state = rememberMapState(runtime = runtime, baseStyle = BaseStyle.Empty)
      rememberedState = state
      ProvideDesktopMapPresentationHost(host) {
        MaplibreMap(
          state = state,
          renderOptions = RenderOptions { renderBackend = requestedBackend },
        )
      }
    }

    mainClock.advanceTimeByFrame()
    val state = requireNotNull(rememberedState)
    assertTrue(!state.isClosed, "Unavailable backend must not close MapState")

    // Recomposition while the unavailable backend is active must not crash rememberMapState.
    runOnIdle { tick++ }
    mainClock.advanceTimeByFrame()
    assertTrue(!state.isClosed)

    // Switching back to the platform default backend must succeed on the same MapState.
    runOnIdle { requestedBackend = null }
    waitUntil(timeoutMillis = 10_000) {
      mainClock.advanceTimeByFrame()
      state.currentMapAttachment != null
    }
    assertTrue(!state.isClosed)

    runtime.close()
    runtime.awaitClosed()
  }

  @Test
  fun closing_a_remembered_map_state_allows_later_recomposition() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val runtime = createEngineMapRuntime(runtimeOptions)
    var tick by mutableStateOf(0)
    var rememberedState: MapState? = null
    val host = contextlessPresentationHost("host")

    setContent {
      @Suppress("UNUSED_EXPRESSION") tick
      val state = rememberMapState(runtime = runtime, baseStyle = BaseStyle.Empty)
      rememberedState = state
      ProvideDesktopMapPresentationHost(host) { MaplibreMap(state = state) }
    }

    waitUntil(timeoutMillis = 10_000) {
      mainClock.advanceTimeByFrame()
      rememberedState?.currentMapAttachment != null
    }
    val state = requireNotNull(rememberedState)
    runOnIdle { state.close() }
    state.awaitClosed()

    runOnIdle { tick++ }
    mainClock.advanceTimeByFrame()
    assertTrue(state.isClosed)

    runtime.close()
    runtime.awaitClosed()
  }

  private fun contextlessPresentationHost(description: String): DesktopMapPresentationHost =
    when (HostOperatingSystem.current()) {
      HostOperatingSystem.Macos ->
        DesktopMapPresentationHost.macosMetal(description, { null }, { it.run() })
      HostOperatingSystem.Windows ->
        DesktopMapPresentationHost.windowsDirect3d12(description, { null }, { it.run() })
      HostOperatingSystem.Linux ->
        DesktopMapPresentationHost.linuxOpenGl(description, { null }, { it.run() })
      HostOperatingSystem.Unsupported -> error("Unsupported test platform")
    }
}
