package org.maplibre.compose.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotSame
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
