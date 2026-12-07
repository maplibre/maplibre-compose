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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.runFfiComposeUiTest
import org.maplibre.compose.map.internal.setFfiTestMapContent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState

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
          runOnIdle { state.setCameraPosition(changedCamera) }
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
}
