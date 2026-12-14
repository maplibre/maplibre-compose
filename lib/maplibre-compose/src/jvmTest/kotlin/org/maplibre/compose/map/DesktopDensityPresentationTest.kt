package org.maplibre.compose.map

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.LocalMapHostFactory
import org.maplibre.compose.map.internal.MapHostFactory
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem
import org.maplibre.compose.map.internal.runFfiComposeUiTest
import org.maplibre.compose.map.internal.setFfiTestMapContent
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.ImageStretch
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.nativeffi.ImageContent
import org.maplibre.nativeffi.ImageStretch as FfiImageStretch
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry

@OptIn(ExperimentalTestApi::class)
class DesktopDensityPresentationTest {
  @Test
  fun density_and_font_scale_keep_attachment() {
    val cache = FfiTestPlatform.createCacheFile()
    try {
      runFfiComposeUiTest {
        val options = MapRuntimeOptions { cacheFile = cache }
        val runtime = createMapRuntime(from = options)
        var density by mutableStateOf(Density(2f))
        val frames = AtomicInteger()
        val observedDensity = AtomicReference<Density>()
        val styleEffectStarts = AtomicInteger()
        val camera = CameraPosition(zoom = 4.0)
        val state =
          runtime.createMapState(BaseStyle.Empty, cameraPosition = camera) {
            val current = LocalDensity.current
            SideEffect { observedDensity.set(current) }
            DisposableEffect(Unit) {
              styleEffectStarts.incrementAndGet()
              onDispose {}
            }
            BackgroundLayer("density-${current.density}-${current.fontScale}") {
              color = const(Color.Red)
            }
          }
        try {
          setFfiTestMapContent(options, presentationCount = 3) {
            LaunchedEffect(state) {
              state.events.collect { if (it is MapEvent.FrameRendered) frames.incrementAndGet() }
            }
            CompositionLocalProvider(LocalDensity provides density) {
              MaplibreMap(state = state, modifier = Modifier.size(128.dp))
            }
          }
          waitUntil(timeoutMillis = 10_000) {
            state.currentMapAttachment != null &&
              state.style.loadState == StyleLoadState.Ready &&
              frames.get() > 0
          }
          val firstAttachment = requireNotNull(state.currentMapAttachment)
          val session = firstAttachment.session
          val firstEngine = requireNotNull(session.mapForTest)
          val initialEffects = styleEffectStarts.get()

          val beforeDensityDrop = frames.get()
          runOnIdle { density = Density(1f) }
          waitUntil(timeoutMillis = 10_000) {
            observedDensity.get()?.density == 1f && frames.get() > beforeDensityDrop
          }
          waitUntilStyleLayers(session, timeoutMillis = 10_000) { "density-1.0-1.0" in it }
          assertSame(firstAttachment, state.currentMapAttachment)
          assertSame(firstEngine, session.mapForTest)
          assertTrue(firstAttachment.isValid)
          val retainedCamera = state.cameraPosition
          assertEquals(camera.bearing, retainedCamera.bearing, 1e-4)
          assertEquals(camera.pitch, retainedCamera.pitch, 1e-4)
          assertEquals(camera.zoom, retainedCamera.zoom, 1e-4)
          assertEquals(camera.center.longitude, retainedCamera.center.longitude, 1e-4)
          assertEquals(camera.center.latitude, retainedCamera.center.latitude, 1e-4)

          val beforeReturn = frames.get()
          runOnIdle { density = Density(2f) }
          waitUntil(timeoutMillis = 10_000) {
            observedDensity.get()?.density == 2f && frames.get() > beforeReturn
          }
          waitUntilStyleLayers(session, timeoutMillis = 10_000) { "density-2.0-1.0" in it }
          assertSame(firstAttachment, state.currentMapAttachment)
          assertSame(firstEngine, session.mapForTest)
          assertTrue(firstAttachment.isValid)

          // Font scale also updates declarative content without restarting style effects.
          runOnIdle { density = Density(2f, fontScale = 1.5f) }
          waitUntil(timeoutMillis = 10_000) {
            observedDensity.get()?.fontScale == 1.5f
          }
          waitUntilStyleLayers(session, timeoutMillis = 10_000) { layers ->
            "density-2.0-1.5" in layers && "density-2.0-1.0" !in layers
          }
          assertSame(firstAttachment, state.currentMapAttachment)
          assertSame(firstEngine, session.mapForTest)
          assertEquals(
            initialEffects,
            styleEffectStarts.get(),
            "Style effects restarted for density or font-scale changes",
          )
          val changedCamera = camera.copy(zoom = 5.0)
          val beforeCamera = frames.get()
          runOnIdle { state.moveCamera(changedCamera.toCameraUpdate()) }
          waitUntil(timeoutMillis = 10_000) {
            abs(state.cameraPosition.zoom - changedCamera.zoom) < 1e-4 &&
              frames.get() > beforeCamera
          }
        } finally {
          runtime.close()
          runtime.awaitClosed()
        }
      }
    } finally {
      FfiTestPlatform.deleteCacheFile(cache)
    }
  }

  @Test
  fun odd_physical_width_at_high_density_draws_non_blank_pixels() {
    val cache = FfiTestPlatform.createCacheFile()
    try {
      runFfiComposeUiTest {
        val options = MapRuntimeOptions { cacheFile = cache }
        DefaultMapRuntime.configure(from = options) {
          mainDispatcher = Dispatchers.Swing.immediate
        }
        val driver = FfiTestPlatform.createRenderDriver()
        val backend = FfiTestPlatform.renderBackend
        val composeBackend =
          when (backend) {
            MapRenderBackend.Metal -> ComposeRenderBackend.Metal
            MapRenderBackend.Vulkan,
            MapRenderBackend.OpenGl ->
              when (HostOperatingSystem.current()) {
                HostOperatingSystem.Macos -> ComposeRenderBackend.Metal
                HostOperatingSystem.Windows -> ComposeRenderBackend.Direct3D12
                HostOperatingSystem.Linux -> ComposeRenderBackend.OpenGl
                HostOperatingSystem.Unsupported -> error("Unsupported test platform")
              }
          }
        val factory =
          object : MapHostFactory {
            private var consumed = false
            override val bridges = listOf(RenderBackendPair(backend, composeBackend))
            override val description = "odd-width density test bridge"

            override fun create(backends: RenderBackendPair): MapHostResult {
              check(!consumed) { "Expected one presentation host" }
              consumed = true
              return MapHostResult.Created(driver)
            }
          }
        val runtime = createMapRuntime(from = options)
        val state =
          runtime.createMapState(BaseStyle.Empty) {
            BackgroundLayer("odd-bg") { color = const(Color.Red) }
          }
        try {
          setContent {
            CompositionLocalProvider(
              LocalMapHostFactory provides factory,
              LocalDensity provides Density(2f),
            ) {
              // 127.5.dp at 2x density lays out 255x256 physical px (odd width).
              MaplibreMap(
                state = state,
                modifier = Modifier.size(width = 127.5.dp, height = 128.dp),
              )
            }
          }
          waitUntil(timeoutMillis = 10_000) {
            state.style.loadState == StyleLoadState.Ready &&
              runCatching { driver.readPixel(32, 32) }
                .getOrNull()
                ?.isNear(RgbaPixel(255, 0, 0, 255)) == true
          }
          assertTrue(driver.readPixel(254, 128).isNear(RgbaPixel(255, 0, 0, 255)))
        } finally {
          runtime.close()
          runtime.awaitClosed()
        }
      }
    } finally {
      FfiTestPlatform.deleteCacheFile(cache)
    }
  }

  @Test
  fun retained_bitmap_style_image_updates_pixel_ratio_and_stretch_on_density_change() {
    val cache = FfiTestPlatform.createCacheFile()
    try {
      runFfiComposeUiTest {
        val options = MapRuntimeOptions { cacheFile = cache }
        val runtime = createMapRuntime(from = options)
        var density by mutableStateOf(Density(2f))
        val bitmap = ImageBitmap(140, 120)
        val stretch =
          ImageStretch(
            x = listOf(12.5.dp..27.5.dp, 42.5.dp..57.5.dp),
            y = listOf(12.5.dp..50.dp),
            content = DpRect(12.5.dp, 12.5.dp, 57.5.dp, 50.dp),
          )
        val state =
          runtime.createMapState(BaseStyle.Empty) {
            val source =
              rememberGeoJsonSource(GeoJsonData.Features(FeatureCollection<Geometry, Unit>()))
            SymbolLayer("icon-layer", source) {
              iconImage = image(bitmap, stretch = stretch)
            }
          }
        try {
          setFfiTestMapContent(options, presentationCount = 1) {
            CompositionLocalProvider(LocalDensity provides density) {
              MaplibreMap(state = state, modifier = Modifier.size(128.dp))
            }
          }
          waitUntil(timeoutMillis = 10_000) {
            state.currentMapAttachment != null && state.style.loadState == StyleLoadState.Ready
          }
          val session = requireNotNull(state.currentMapAttachment).session
          waitUntilStyleLayers(session, timeoutMillis = 10_000) { "icon-layer" in it }
          val map = requireNotNull(session.mapForTest)
          val iconImageJson =
            assertNotNull(map.getStyleLayerProperty("icon-layer", "icon-image").await())
          val imageId =
            Json.parseToJsonElement(iconImageJson).jsonArray.last().jsonPrimitive.content

          val at2x = assertNotNull(map.getStyleImage(imageId).await())
          assertEquals(2f, at2x.pixelRatio)
          assertEquals(ImageContent(25f, 25f, 115f, 100f), at2x.content)
          assertEquals(
            listOf(FfiImageStretch(25f, 55f), FfiImageStretch(85f, 115f)),
            at2x.stretchX,
          )

          runOnIdle { density = Density(1f) }
          waitForIdle()
          val at1x = assertNotNull(map.getStyleImage(imageId).await())
          assertEquals(1f, at1x.pixelRatio)
          assertEquals(ImageContent(12.5f, 12.5f, 57.5f, 50f), at1x.content)
          assertEquals(
            listOf(FfiImageStretch(12.5f, 27.5f), FfiImageStretch(42.5f, 57.5f)),
            at1x.stretchX,
          )

          runOnIdle { density = Density(2f) }
          waitForIdle()
          val backAt2x = assertNotNull(map.getStyleImage(imageId).await())
          assertEquals(2f, backAt2x.pixelRatio)
          assertEquals(ImageContent(25f, 25f, 115f, 100f), backAt2x.content)
        } finally {
          runtime.close()
          runtime.awaitClosed()
        }
      }
    } finally {
      FfiTestPlatform.deleteCacheFile(cache)
    }
  }
}
