package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import org.junit.Assume.assumeTrue
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.withTestRuntime
import org.maplibre.compose.style.BaseStyle

@OptIn(ExperimentalTestApi::class)
class AndroidVulkanDeviceTest {
  private val cache = FfiTestPlatform.createCacheFile()

  @AfterTest
  fun cleanUp() {
    FfiTestPlatform.deleteCacheFile(cache)
  }

  @Test
  fun two_surface_maps_render_on_one_vulkan_device() {
    val selection = selectAndroidRenderBackend(loadRuntimeBackends(), null)
    assumeTrue(selection.bridge.producer == MapRenderBackend.Vulkan)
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
        runOnUiThread {
          val devices = maps.map {
            val controller = checkNotNull(it.currentMapAttachment).session.presentation
            assertNotNull((controller as NonWebPresentationController).deviceForTest)
          }
          assertSame(devices[0], devices[1])
        }
      }
    }
  }
}
