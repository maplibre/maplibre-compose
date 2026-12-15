package org.maplibre.compose.map

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.internal.UnconfinedMain
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceKind
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceLoadRequest
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.FontFace
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

private const val DevanagariFontUrl = "app://fonts/NotoSansDevanagari-Regular.ttf"

@OptIn(ExperimentalTestApi::class)
class FallbackFontFacesAndTextLocaleTest {
  @Test
  fun remember_map_state_defaults_text_locale_to_local_locale_and_allows_overrides() =
    runComposeUiTest {
      val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
      lateinit var composeLocale: Locale
      lateinit var defaultState: MapState
      lateinit var overriddenState: MapState
      lateinit var unsetState: MapState
      setContent {
        val current = LocalLocale.current
        val d = rememberMapState(runtime, baseStyle = BaseStyle.Empty)
        val o = rememberMapState(runtime, baseStyle = BaseStyle.Empty, textLocale = Locale("sr"))
        val u = rememberMapState(runtime, baseStyle = BaseStyle.Empty, textLocale = null)
        SideEffect {
          composeLocale = current
          defaultState = d
          overriddenState = o
          unsetState = u
        }
      }
      waitForIdle()
      assertEquals(composeLocale, defaultState.textLocale)
      assertEquals(Locale("sr"), overriddenState.textLocale)
      assertNull(unsetState.textLocale)
      runtime.close()
      runtime.awaitClosed()
    }

  @Test
  fun fallback_font_face_is_requested_only_for_matching_unicode_range(): MapTestResult =
    runMapTest {
      val requested = RecordingList<MapResourceLoadRequest>()
      val provider =
        MapResourceProvider(
          accepts = { it.url == DevanagariFontUrl },
          load = { request ->
            requested += request
            MapResourceLoad.Failed(MapResourceError.NotFound, "test font absent")
          },
        )
      val faces = listOf(FontFace(DevanagariFontUrl, unicodeRange = listOf(0x0900..0x097F)))

      withTestSnapshotter(symbolStyle("Hello"), provider, faces) { _, snapshotter ->
        snapshotter.capture(DpSize(64.dp, 64.dp)) {
          cameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 2.0)
        }
        assertTrue(requested.isEmpty(), "Unexpected font request: ${requested.toList()}")

        checkNotNull(snapshotter.style.asMutable).baseStyle = symbolStyle("नमस्ते")
        val _ = runCatching {
          snapshotter.capture(DpSize(64.dp, 64.dp)) {
            cameraPosition = CameraPosition(center = Position(0.0, 0.0), zoom = 2.0)
          }
        }
        val request = requested.firstOrNull()
        assertEquals(DevanagariFontUrl, request?.url)
        assertEquals(MapResourceKind.Glyphs, request?.kind)
      }
    }

  @Test
  fun snapshotter_accepts_and_switches_text_locale(): MapTestResult = runMapTest {
    withTestSnapshotter(backgroundStyle("#336699")) { _, snapshotter ->
      for (locale in listOf(Locale("sr"), Locale("zh-Hant"), null)) {
        val image = snapshotter.capture(DpSize(32.dp, 32.dp)) { textLocale = locale }
        assertEquals(32, image.width)
      }
    }
  }
}

private fun symbolStyle(label: String): BaseStyle.Json =
  BaseStyle.Json(
    """{"version":8,"sources":{"pts":{"type":"geojson","data":{"type":"Feature",""" +
      """"geometry":{"type":"Point","coordinates":[0,0]},"properties":{"name":"$label"}}}},""" +
      """"layers":[{"id":"bg","type":"background","paint":{"background-color":"#ffffff"}},""" +
      """{"id":"lbl","type":"symbol","source":"pts","layout":{"text-field":["get","name"],""" +
      """"text-size":16,"text-allow-overlap":true}}]}""",
  )
