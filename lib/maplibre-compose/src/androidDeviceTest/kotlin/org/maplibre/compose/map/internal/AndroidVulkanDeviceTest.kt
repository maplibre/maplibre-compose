package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import org.junit.Assume.assumeTrue
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.RenderBackend
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.map.withTestRuntime
import org.maplibre.compose.style.BaseStyle
import org.maplibre.nativeffi.Status

@OptIn(ExperimentalTestApi::class)
class AndroidVulkanDeviceTest {
  private val cache = FfiTestPlatform.createCacheFile()

  @AfterTest
  fun cleanUp() {
    FfiTestPlatform.deleteCacheFile(cache)
  }

  @Test
  fun default_maps_share_a_vulkan_device_or_use_separate_open_gl_devices() {
    runFfiComposeUiTest {
      val options = MapRuntimeOptions { cacheFile = cache }
      withTestRuntime(options) { runtime ->
        val maps = List(2) { runtime.createMapState(BaseStyle.Empty) }
        setFfiTestMapContent(options, presentationCount = 2) {
          Row {
            for (map in maps) MaplibreMap(state = map, modifier = Modifier.size(100.dp))
          }
        }
        waitUntil(timeoutMillis = 10_000) {
          maps.all { it.currentMapAttachment?.session?.presentation?.hasRenderedAFrame == true }
        }
        val expected = selectAndroidRenderBackend(loadRuntimeBackends(), null).backend
        runOnUiThread {
          val devices = maps.map {
            val controller = checkNotNull(it.currentMapAttachment).session.presentation
            assertNotNull((controller as NonWebPresentationController).deviceForTest)
          }
          for (device in devices) assertEquals(expected.ffi, device.getCapabilities().backend)
          if (expected == MapRenderBackend.Vulkan) assertSame(devices[0], devices[1])
          else assertNotSame(devices[0], devices[1])
        }
      }
    }
  }

  @Test
  fun exhausted_vulkan_recovery_switches_only_default_maps_to_open_gl() {
    val selection = selectAndroidRenderBackend(loadRuntimeBackends(), null)
    assumeTrue(selection.backend == MapRenderBackend.Vulkan)
    try {
      runFfiComposeUiTest {
        val options = MapRuntimeOptions { cacheFile = cache }
        withTestRuntime(options) { runtime ->
          val maps = List(3) { runtime.createMapState(BaseStyle.Empty) }
          setFfiTestMapContent(options, presentationCount = 3) {
            Row {
              for ((index, map) in maps.withIndex()) {
                MaplibreMap(
                  state = map,
                  modifier = Modifier.size(80.dp),
                  renderOptions =
                    RenderOptions { if (index == 2) renderBackend = RenderBackend.Vulkan },
                )
              }
            }
          }
          waitUntil(timeoutMillis = 10_000) {
            maps.all { it.currentMapAttachment?.session?.presentation?.isReady == true }
          }
          val presentations = runOnUiThread {
            maps.map { checkNotNull(it.currentMapAttachment).session.presentation }
          }
          val first = presentations.first()
          val explicit = presentations.last()
          val originalHost = explicit.host
          repeat(MaxRenderRecoveryAttempts + 1) {
            val before = first.attachCount
            first.simulateVulkanLoss()
            waitUntil(timeoutMillis = 10_000) { first.attachCount > before && first.isReady }
          }
          waitUntil(timeoutMillis = 10_000) {
            presentations.take(2).all { it.backend == MapRenderBackend.OpenGl && it.isReady }
          }
          assertEquals(MapRenderBackend.Vulkan, explicit.backend)
          assertSame(originalHost, explicit.host)
        }
      }
    } finally {
      androidVulkanFailed = false
    }
  }
}

/** Inject the failure a native frame drain reports while rendering on a real surface. */
internal fun MapPresentationController.simulateVulkanLoss() {
  assertEquals(MapRenderBackend.Vulkan, backend)
  val surface = host as SurfaceController<*>
  val wake = surface.frameWake { throw RecoverableFrameException("Lost", null, Status.TARGET_LOST) }
  checkNotNull(wake.callback).invoke()
}
