package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.WebMapFixture
import org.maplibre.compose.testing.declare
import org.maplibre.compose.testing.runMapTest

class BrowserMapHandleAccessTest {
  @Test
  fun web_access_cancels_when_state_closes_before_attachment(): MapTestResult = runMapTest {
    val runtime = createMapRuntime()
    val state = runtime.createMapState(BaseStyle.Empty)
    try {
      supervisorScope {
        val access =
          async(start = CoroutineStart.UNDISPATCHED) {
            state.withMapHandle { map.getCamera() }
          }
        assertNull(state.currentMapAttachment)
        state.close()
        assertFailsWith<CancellationException> { access.await() }
      }
    } finally {
      runtime.close()
      runtime.awaitClosed()
    }
  }

  @Test
  fun web_access_uses_the_current_attached_ffi_map(): MapTestResult = runMapTest {
    val fixture = WebMapFixture(MapExtent.fromLogical(200, 100, 1.0))
    try {
      fixture.awaitMapReady()

      val camera = fixture.state.withMapHandle { map.getCamera() }.await().camera

      assertEquals(0.0, camera.zoom, 0.01)
      assertTrue(fixture.state.currentMapAttachment?.isValid == true)
    } finally {
      fixture.close()
    }
  }

  @Test
  fun raw_ffi_layers_leave_published_resources_to_the_style_api(): MapTestResult = runMapTest {
    val fixture = WebMapFixture(MapExtent.fromLogical(200, 100, 1.0))
    try {
      fixture.loadStyle(BaseStyle.Empty)
      fixture.state
        .withMapHandle {
          map.addStyleLayerJson("""{"id":"raw-bg","type":"background"}""", null)
        }
        .await()
      fixture.state.style.sources.add(
        GeoJsonSource(
          "points",
          GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""),
        ),
      )
      fixture.declare {
        BackgroundLayer("above") {
          visible = true
        }
      }
      assertEquals(StyleLoadState.Ready, fixture.state.style.loadState)
      // A layer added through the platform map is not reflected in the published layers.
      assertEquals(listOf("above"), fixture.state.style.layers.map { it.id })
      assertTrue(fixture.state.style.sources["points"]?.asMutable != null)
      val order = fixture.state.withMapHandle { map.listStyleLayers() }.await().map { it.id }
      assertEquals(listOf("raw-bg", "above"), order)
    } finally {
      fixture.close()
    }
  }

  @Test
  fun a_web_invocation_queued_for_a_departed_lease_does_not_run(): MapTestResult = runMapTest {
    val fixture = WebMapFixture(MapExtent.fromLogical(200, 100, 1.0))
    try {
      var callbackRan = false
      supervisorScope {
        val access =
          async(start = CoroutineStart.UNDISPATCHED) {
            fixture.state.withMapHandle {
              callbackRan = true
              map.getCamera()
            }
          }

        fixture.detachPresentationForTest()

        assertFailsWith<CancellationException> { access.await() }
      }
      assertFalse(callbackRan)
    } finally {
      fixture.close()
    }
  }
}
