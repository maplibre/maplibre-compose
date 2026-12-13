package org.maplibre.compose.map

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.MultiPoint
import org.maplibre.spatialk.geojson.Position

/** What a map state promises before, between, and after presentations, with no map engine. */
class MapStateTest {
  @Test
  fun only_one_owner_can_reserve_a_presentation() = withState { state ->
    val first = state.reservePresentation(MapPresentationOwnerToken())
    assertFailsWith<IllegalStateException> {
      state.reservePresentation(MapPresentationOwnerToken())
    }

    state.releasePresentation(first)
    state.reservePresentation(MapPresentationOwnerToken())
  }

  @Test
  fun an_old_reservation_cannot_release_its_replacement() = withState { state ->
    val owner = MapPresentationOwnerToken()
    val first = state.reservePresentation(owner)
    state.reservePresentation(owner)

    state.releasePresentation(first)

    assertFailsWith<IllegalStateException> {
      state.reservePresentation(MapPresentationOwnerToken())
    }
  }

  @Test
  fun a_camera_set_without_a_presentation_is_kept() = withState { state ->
    val position = CameraPosition(center = Position(12.0, 34.0), zoom = 8.0)

    state.setCameraPosition(position)

    assertEquals(position, state.cameraPosition)
    assertNull(state.viewport)
    assertEquals(false, state.isCameraMoving)
  }

  @Test
  fun a_partial_camera_move_without_a_presentation_merges_into_retained_camera() =
    withState { state ->
      val initial =
        CameraPosition(
          center = Position(12.0, 34.0),
          zoom = 8.0,
          bearing = 45.0,
          pitch = 20.0,
          padding = DpPadding(top = 16.dp),
        )
      state.setCameraPosition(initial)

      state.moveCamera(CameraUpdate(center = Position(-74.0, 40.7), zoom = 12.0))
      state.moveCamera(CameraUpdate(pitch = 35.0))

      assertEquals(
        initial.copy(center = Position(-74.0, 40.7), zoom = 12.0, pitch = 35.0),
        state.cameraPosition,
      )
      assertNull(state.viewport)
      assertEquals(false, state.isCameraMoving)
    }

  @Test
  fun geometry_queries_reject_empty_input_before_waiting_for_a_presentation() = runTest {
    val runtime = mapRuntimeForTest()
    val state = runtime.createMapState(BaseStyle.Empty)
    try {
      assertFailsWith<IllegalArgumentException> {
        state.cameraForGeometry(MultiPoint(emptyList()))
      }
      assertFailsWith<IllegalArgumentException> { state.cameraForCoordinates(emptyList()) }
    } finally {
      state.close()
      runtime.close()
    }
  }

  @Test
  fun a_closed_state_rejects_commands_and_new_presentations() {
    val runtime = mapRuntimeForTest()
    val state = runtime.createMapState(BaseStyle.Empty)

    state.close()

    assertTrue(state.isClosed)
    assertFailsWith<IllegalStateException> { state.setCameraPosition(CameraPosition()) }
    assertFailsWith<IllegalStateException> { state.moveCamera(CameraUpdate(zoom = 1.0)) }
    assertFailsWith<IllegalStateException> { state.stopCameraMovement() }
    assertFailsWith<IllegalStateException> { state.reservePresentation() }
    assertFailsWith<IllegalStateException> { state.style.asMutable!!.baseStyle = BaseStyle.Demo }
    runtime.close()
  }

  @Test
  fun cleanup_reports_every_distinct_failure_once_in_order() {
    val detach = IllegalStateException("detach failed")
    val cleanup = IllegalStateException("cleanup failed")
    val failures = mutableListOf<Throwable>()

    failures.addCleanupFailure(detach)
    failures.addCleanupFailure(MapCleanupException("Map", listOf(detach, cleanup)))

    val failure =
      assertIs<MapCleanupException>(failures.cleanupResult("Map state").exceptionOrNull())
    assertEquals(listOf(detach, cleanup), failure.failures)
    assertSame(detach, failure.cause)
    assertEquals(listOf(cleanup), failure.suppressedExceptions)
    assertTrue(emptyList<Throwable>().cleanupResult("Map state").isSuccess)
  }

  @Test
  fun cleanup_rethrows_an_error_rather_than_wrapping_it() {
    val error = AssertionError("fatal")
    val result = listOf(IllegalStateException("first"), error).cleanupResult("Map state")
    assertSame(error, result.exceptionOrNull())
  }

  private fun withState(block: (MapState) -> Unit) {
    val runtime = mapRuntimeForTest()
    val state = runtime.createMapState(BaseStyle.Empty)
    try {
      block(state)
    } finally {
      state.close()
      runtime.close()
    }
  }
}
