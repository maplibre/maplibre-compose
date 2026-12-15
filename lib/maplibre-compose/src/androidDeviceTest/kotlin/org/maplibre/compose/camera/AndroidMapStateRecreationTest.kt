package org.maplibre.compose.camera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.map.resetForTest
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.spatialk.geojson.Position

@OptIn(ExperimentalTestApi::class)
class AndroidMapStateRecreationTest {

  @Test
  fun camera_position_survives_activity_recreation() {
    val cache = FfiTestPlatform.createCacheFile()
    DefaultMapRuntime.configure { cacheFile = cache }

    try {
      runAndroidComposeUiTest<MapStateRecreationActivity> {
        waitUntil(timeoutMillis = TimeoutMillis) {
          activity?.mapState?.currentMapAttachment != null
        }
        val firstActivity = requireNotNull(activity)
        val firstState = requireNotNull(firstActivity.mapState)
        assertTrue(firstActivity.defaultRuntimeIsShared)

        runOnIdle { firstState.moveCamera(ExpectedCamera.toCameraUpdate()) }
        waitUntil(timeoutMillis = TimeoutMillis) {
          firstState.currentMapAttachment?.session?.hasCamera(ExpectedCamera) == true
        }

        runOnIdle { firstActivity.recreate() }
        waitUntil(timeoutMillis = TimeoutMillis) {
          activity != null &&
            activity !== firstActivity &&
            activity?.mapState?.currentMapAttachment?.session?.hasCamera(ExpectedCamera) == true
        }

        val replacementActivity = requireNotNull(activity)
        assertNotSame(firstActivity, replacementActivity, "the activity should have been recreated")
        val restoredState = requireNotNull(replacementActivity.mapState)
        assertNotSame(firstState, restoredState, "restoration should create a new logical map")
        assertCamera(ExpectedCamera, restoredState.cameraPosition, "restored MapState")
        assertCamera(
          ExpectedCamera,
          requireNotNull(restoredState.currentMapAttachment).session.getCameraPosition(),
          "replacement native map",
        )
        assertTrue(restoredState.style.baseStyle == BaseStyle.Empty)
        assertTrue(
          restoredState.style.loadState !is StyleLoadState.Failed,
          "the replacement map reported ${restoredState.style.loadState}",
        )
      }
    } finally {
      DefaultMapRuntime.resetForTest()
      FfiTestPlatform.deleteCacheFile(cache)
    }
  }

  private companion object {
    const val TimeoutMillis = 10_000L
    const val Tolerance = 1e-3

    val ExpectedCamera =
      CameraPosition(
        bearing = 37.0,
        center = Position(longitude = 11.5761, latitude = 48.1371),
        pitch = 42.0,
        zoom = 8.5,
        focus = TransformOrigin(pivotFractionX = 0.25f, pivotFractionY = 0.75f),
      )

    fun MapSession.hasCamera(expected: CameraPosition): Boolean =
      cameraMatches(expected, getCameraPosition())

    fun assertCamera(expected: CameraPosition, actual: CameraPosition, owner: String) {
      assertTrue(
        cameraMatches(expected, actual),
        "$owner should have $expected, but had $actual",
      )
    }

    fun cameraMatches(expected: CameraPosition, actual: CameraPosition): Boolean =
      near(expected.bearing, actual.bearing) &&
        near(expected.center.longitude, actual.center.longitude) &&
        near(expected.center.latitude, actual.center.latitude) &&
        near(expected.pitch, actual.pitch) &&
        near(expected.zoom, actual.zoom) &&
        expected.focus == actual.focus

    fun near(expected: Number, actual: Number): Boolean =
      abs(expected.toDouble() - actual.toDouble()) < Tolerance
  }
}

class MapStateRecreationActivity : ComponentActivity() {
  var mapState: MapState? = null
    private set

  var defaultRuntimeIsShared: Boolean = false
    private set

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      val firstRuntime: MapRuntime = DefaultMapRuntime.instance
      val secondRuntime: MapRuntime = DefaultMapRuntime.instance
      val state = rememberMapState(firstRuntime, baseStyle = BaseStyle.Empty)
      SideEffect {
        mapState = state
        defaultRuntimeIsShared = firstRuntime === secondRuntime
      }
      MaplibreMap(
        state = state,
        modifier = Modifier.fillMaxSize(),
        cameraConstraints = CameraConstraints.Fixed,
      )
    }
  }
}
