package org.maplibre.compose.overlay

import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.LocalViewport
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.map.MapSnapshotRequest
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.internal.UnconfinedMain
import org.maplibre.compose.map.mapRuntimeForTest
import org.maplibre.compose.map.projectingViewport
import org.maplibre.compose.map.viewportFor
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.International.Meters
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.extensions.meters

@OptIn(ExperimentalTestApi::class)
class MapOverlayTest {
  @Test
  fun viewport_readers_update_without_recomposing_the_enclosing_overlay() = runComposeUiTest {
    val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
    val map = runtime.createMapState(BaseStyle.Empty)
    map.setViewportForTest(viewportFor(MapSnapshotRequest(DpSize(300.dp, 300.dp))))
    var overlayCompositions = 0
    var observedWidth = 0.dp

    setUnitDensityContent {
      MapOverlayHost(
        mapState = map,
        overlay = {
          SideEffect { overlayCompositions++ }
          ViewportReader { observedWidth = it }
        },
      )
    }
    waitForIdle()
    val initialCompositions = overlayCompositions
    assertEquals(300.dp, observedWidth)
    runOnIdle {
      map.setViewportForTest(viewportFor(MapSnapshotRequest(DpSize(400.dp, 300.dp))))
    }
    waitForIdle()
    assertEquals(400.dp, observedWidth)
    assertEquals(initialCompositions, overlayCompositions)
    map.close()
    runtime.close()
  }

  @Test
  fun nested_overlays_and_reused_modifiers_use_the_nearest_map_context() = runComposeUiTest {
    val runtime = mapRuntimeForTest()
    val first = runtime.createMapState(BaseStyle.Empty)
    val second = runtime.createMapState(BaseStyle.Empty)
    for ((map, x) in listOf(first to 100.dp, second to 200.dp)) {
      map.setViewportForTest(
        projectingViewport(DpSize(x + 200.dp, 300.dp)) { position -> DpOffset(x, 100.dp) },
      )
    }
    var outer by mutableStateOf(first)
    val sharedModifier =
      with(MapOverlayScopeInstance) { Modifier.placedAt(Position(0.0, 0.0)).size(10.dp) }

    @Composable
    fun Probe(tag: String, expected: MapState, padding: PaddingValues) {
      val map = LocalMapState.current
      val viewport = LocalViewport.current
      val viewportInsets = LocalViewportInsets.current
      SideEffect {
        assertSame(expected, map)
        assertEquals(expected.viewport, viewport)
        assertEquals(padding, viewportInsets)
      }
      Column {
        DefaultControls(contentWindowInsets = WindowInsets(0)) {
          GeographicLayout { Box(sharedModifier.testTag(tag)) }
        }
      }
    }

    setUnitDensityContent {
      assertNull(LocalMapState.current)
      assertNull(LocalViewport.current)
      MapOverlayHost(
        mapState = outer,
        viewportInsets = PaddingValues(20.dp),
        modifier = Modifier.size(300.dp).testTag("outer"),
        overlay = {
          Probe("first", outer, PaddingValues(20.dp))
          MapOverlayHost(
            mapState = second,
            viewportInsets = PaddingValues(40.dp),
            modifier = Modifier.absoluteOffset(x = 30.dp).size(250.dp).testTag("inner"),
            overlay = { Probe("second", second, PaddingValues(40.dp)) },
          )
          Probe("after", outer, PaddingValues(20.dp))
        },
      )
    }
    waitForIdle()
    val outerBounds = onNodeWithTag("outer").getUnclippedBoundsInRoot()
    val innerBounds = onNodeWithTag("inner").getUnclippedBoundsInRoot()
    assertEquals(outerBounds.left + 95.dp, onNodeWithTag("first").getUnclippedBoundsInRoot().left)
    assertEquals(innerBounds.left + 195.dp, onNodeWithTag("second").getUnclippedBoundsInRoot().left)
    assertEquals(outerBounds.left + 95.dp, onNodeWithTag("after").getUnclippedBoundsInRoot().left)
    runOnIdle { outer = second }
    waitForIdle()
    assertEquals(outerBounds.left + 195.dp, onNodeWithTag("first").getUnclippedBoundsInRoot().left)
    assertEquals(outerBounds.left + 195.dp, onNodeWithTag("after").getUnclippedBoundsInRoot().left)
    first.close()
    second.close()
    runtime.close()
  }

  @Test
  fun full_map_layout_and_control_insets_are_independent_before_a_viewport_exists() =
    runComposeUiTest {
      val runtime = mapRuntimeForTest()
      val map =
        runtime.createMapState(
          BaseStyle.Empty,
          cameraPosition = CameraPosition(focus = TransformOrigin(0.8f, 0.2f)),
        )
      var padding by
        mutableStateOf(PaddingValues(start = 40.dp, top = 20.dp, end = 60.dp, bottom = 30.dp))
      var rtl by mutableStateOf(false)
      setUnitDensityContent {
        CompositionLocalProvider(
          LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
          MapOverlayHost(
            mapState = map,
            viewportInsets = padding,
            modifier = Modifier.size(300.dp).testTag("map"),
            overlay = {
              Box(Modifier.matchParentSize().testTag("full"))
              DefaultControls(contentWindowInsets = WindowInsets(top = 24.dp)) {
                Box(Modifier.size(10.dp).align(Alignment.TopStart).testTag("control"))
              }
              DefaultControls(
                contentPadding = PaddingValues(0.dp),
                contentWindowInsets = WindowInsets(0),
              ) {
                Box(Modifier.size(10.dp).align(Alignment.BottomStart).testTag("override"))
              }
            },
          )
        }
      }
      waitForIdle()
      val bounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
      assertEquals(bounds, onNodeWithTag("full").getUnclippedBoundsInRoot())
      assertEquals(bounds.left + 48.dp, onNodeWithTag("control").getUnclippedBoundsInRoot().left)
      assertEquals(bounds.top + 32.dp, onNodeWithTag("control").getUnclippedBoundsInRoot().top)
      assertEquals(bounds.left + 8.dp, onNodeWithTag("override").getUnclippedBoundsInRoot().left)
      runOnIdle {
        rtl = true
        padding = PaddingValues(start = 70.dp, top = 35.dp)
      }
      waitForIdle()
      assertEquals(bounds.right - 78.dp, onNodeWithTag("control").getUnclippedBoundsInRoot().right)
      assertEquals(bounds.top + 43.dp, onNodeWithTag("control").getUnclippedBoundsInRoot().top)
      assertEquals(bounds, onNodeWithTag("full").getUnclippedBoundsInRoot())
      map.close()
      runtime.close()
    }

  @Test
  fun viewport_insets_are_map_relative_when_a_parent_consumes_system_insets() = runComposeUiTest {
    val runtime = mapRuntimeForTest()
    val map = runtime.createMapState(BaseStyle.Empty)
    setUnitDensityContent {
      Box(Modifier.padding(20.dp).consumeWindowInsets(PaddingValues(20.dp))) {
        MapOverlayHost(
          mapState = map,
          viewportInsets = PaddingValues(80.dp),
          modifier = Modifier.size(300.dp).testTag("map"),
          overlay = {
            DefaultControls(
              contentWindowInsets =
                WindowInsets(left = 60.dp, top = 60.dp, right = 60.dp, bottom = 60.dp),
            ) {
              Box(Modifier.size(10.dp).testTag("camera"))
            }
            DefaultControls(
              contentPadding = PaddingValues(0.dp),
              contentWindowInsets =
                WindowInsets(left = 60.dp, top = 60.dp, right = 60.dp, bottom = 60.dp),
            ) {
              Box(Modifier.size(10.dp).testTag("system"))
            }
          },
        )
      }
    }
    waitForIdle()
    val mapBounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
    assertEquals(mapBounds.left + 88.dp, onNodeWithTag("camera").getUnclippedBoundsInRoot().left)
    assertEquals(mapBounds.left + 48.dp, onNodeWithTag("system").getUnclippedBoundsInRoot().left)
    map.close()
    runtime.close()
  }

  @Test
  fun geographic_placement_converts_nested_coordinates_when_the_parent_moves() = runComposeUiTest {
    val runtime = mapRuntimeForTest()
    val map = runtime.createMapState(BaseStyle.Empty)
    map.setViewportForTest(
      projectingViewport(DpSize(300.dp, 300.dp)) { position ->
        DpOffset(position.longitude.dp, position.latitude.dp)
      },
    )
    var offset by mutableStateOf(20.dp)
    val towards = PlacedTowardsState()
    setUnitDensityContent {
      MapOverlayHost(
        mapState = map,
        modifier = Modifier.size(300.dp).testTag("map"),
        overlay = {
          GeographicLayout(
            Modifier.absoluteOffset(x = offset, y = offset).size(200.dp).padding(10.dp),
          ) {
            Box(Modifier.placedAt(Position(100.0, 100.0)).size(10.dp).testTag("at"))
            Box(
              Modifier.placedTowards(Position(1000.0, 100.0), state = towards)
                .size(10.dp)
                .testTag("towards"),
            )
          }
        },
      )
    }
    waitForIdle()
    val bounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
    val before = onNodeWithTag("at").getUnclippedBoundsInRoot()
    assertEquals(bounds.left + 95.dp, before.left)
    assertEquals(bounds.top + 95.dp, before.top)
    val beforePin = onNodeWithTag("towards").getUnclippedBoundsInRoot()
    runOnIdle { offset = 50.dp }
    waitForIdle()
    assertEquals(before, onNodeWithTag("at").getUnclippedBoundsInRoot())
    val afterPin = onNodeWithTag("towards").getUnclippedBoundsInRoot()
    kotlin.test.assertTrue(afterPin.left > beforePin.left)
    kotlin.test.assertTrue(afterPin.right <= bounds.left + 240.dp)
    kotlin.test.assertTrue(towards.isPlaced)
    map.close()
    runtime.close()
  }

  @Test
  fun placement_is_parent_data_and_child_modifier_order_does_not_change_the_region() =
    runComposeUiTest {
      val runtime = mapRuntimeForTest()
      val map = runtime.createMapState(BaseStyle.Empty)
      map.setViewportForTest(
        projectingViewport(DpSize(300.dp, 300.dp)) { position -> DpOffset(100.dp, 100.dp) },
      )
      setUnitDensityContent {
        MapOverlayHost(
          mapState = map,
          modifier = Modifier.size(300.dp).testTag("map"),
          overlay = {
            val position = Position(0.0, 0.0)
            Box(Modifier.placedAt(position).padding(10.dp).size(20.dp)) {
              Box(Modifier.size(20.dp).testTag("placement-first"))
            }
            Box(Modifier.padding(10.dp).size(20.dp).placedAt(position)) {
              Box(Modifier.size(20.dp).testTag("placement-last"))
            }
            Column(Modifier.placedAt(position, Alignment.TopStart).testTag("compound")) {
              Box(Modifier.size(10.dp))
              Box(Modifier.size(20.dp))
            }
            // A saved geographic modifier on a grandchild is not interpreted by an ordinary Box.
            val misplaced = Modifier.placedAt(position)
            Box(Modifier.size(50.dp).align(Alignment.BottomEnd).testTag("ordinary-parent")) {
              Box(misplaced.size(10.dp).testTag("ordinary-child"))
            }
          },
        )
      }
      waitForIdle()
      val mapBounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
      val first = onNodeWithTag("placement-first").getUnclippedBoundsInRoot()
      assertEquals(first, onNodeWithTag("placement-last").getUnclippedBoundsInRoot())
      assertEquals(mapBounds.left + 90.dp, first.left)
      assertEquals(mapBounds.top + 90.dp, first.top)
      val compound = onNodeWithTag("compound").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.left + 100.dp, compound.left)
      assertEquals(20.dp, compound.right - compound.left)
      assertEquals(30.dp, compound.bottom - compound.top)
      val ordinary = onNodeWithTag("ordinary-parent").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.right - 50.dp, ordinary.left)
      val ordinaryChild = onNodeWithTag("ordinary-child").getUnclippedBoundsInRoot()
      assertEquals(ordinary.left, ordinaryChild.left)
      assertEquals(ordinary.top, ordinaryChild.top)
      map.close()
      runtime.close()
    }

  @Test
  fun overlay_composes_before_the_map_attaches() = runComposeUiTest {
    val mapState = mapRuntimeForTest().createMapState(baseStyle = BaseStyle.Empty)
    setUnitDensityContent {
      MapOverlayHost(
        overlay = {
          Box(Modifier.placedAt(Position(0.0, 0.0)).size(8.dp).testTag("at"))
          Box(Modifier.placedTowards(Position(90.0, 0.0)).size(8.dp).testTag("towards"))
          Box(Modifier.size(8.dp).testTag("aligned").align(Alignment.TopStart))
        },
        mapState = mapState,
      )
    }
    waitForIdle()
    onNodeWithTag("aligned").assertIsDisplayed()
    onNodeWithTag("at").assertIsNotDisplayed()
    onNodeWithTag("towards").assertIsNotDisplayed()
    mapState.close()
  }

  @Test
  fun placed_towards_updates_and_releases_state_without_removing_the_child() = runComposeUiTest {
    val runtime = mapRuntimeForTest()
    val map = runtime.createMapState(BaseStyle.Empty)
    map.setViewportForTest(
      projectingViewport(DpSize(300.dp, 300.dp)) { position ->
        DpOffset(position.longitude.dp, position.latitude.dp)
      },
    )
    val first = PlacedTowardsState()
    val second = PlacedTowardsState()
    var state by mutableStateOf(first)
    var target by mutableStateOf(Position(1000.0, 150.0))
    var placed by mutableStateOf(true)
    setUnitDensityContent {
      MapOverlayHost(
        mapState = map,
        modifier = Modifier.size(300.dp),
        overlay = {
          Box(
            (if (placed) Modifier.placedTowards(target, state) else Modifier)
              .size(10.dp)
              .testTag("pin"),
          )
        },
      )
    }
    waitForIdle()
    assertTrue(first.isPlaced)
    onNodeWithTag("pin").assertIsDisplayed()
    runOnIdle { state = second }
    waitForIdle()
    assertFalse(first.isPlaced)
    assertTrue(second.isPlaced)
    runOnIdle { target = Position(150.0, 150.0) }
    waitForIdle()
    assertFalse(second.isPlaced)
    onNodeWithTag("pin").assertIsNotDisplayed()
    runOnIdle { target = Position(1000.0, 150.0) }
    waitForIdle()
    assertTrue(second.isPlaced)
    runOnIdle { placed = false }
    waitForIdle()
    assertFalse(second.isPlaced)
    onNodeWithTag("pin").assertIsDisplayed()
    map.close()
    runtime.close()
  }

  @Test
  fun scale_bar_recomputes_labels_only_when_stops_change() = runComposeUiTest {
    var scale by mutableDoubleStateOf(1.0)
    var labelRequests = 0
    val measure =
      object : ScaleBarMeasure {
        override val stops: List<Length> = listOf(50.meters, 100.meters, 200.meters, 500.meters)

        @Composable
        override fun getText(stop: Length): String {
          labelRequests++
          return "${stop.toDouble(Meters).toInt()} m"
        }
      }
    setUnitDensityContent {
      BasicScaleBar(
        metersPerDp = { scale },
        measures = ScaleBarMeasures(primary = measure),
        modifier = Modifier.testTag("scale-bar"),
      )
    }
    waitForIdle()
    onNodeWithTag("scale-bar").assertIsDisplayed()
    val initialLabels = labelRequests
    assertTrue(initialLabels > 0)

    // A tiny scale change keeps the same rounded pixel bar length and the same stop.
    runOnIdle { scale = 1.0001 }
    waitForIdle()
    assertEquals(initialLabels, labelRequests)

    // A larger scale change within the same stop updates the bar without recomposing labels.
    runOnIdle { scale = 1.15 }
    waitForIdle()
    assertEquals(initialLabels, labelRequests)

    // Crossing a stop threshold updates the displayed label.
    runOnIdle { scale = 5.0 }
    waitForIdle()
    assertTrue(labelRequests > initialLabels)
  }

  @Test
  fun disappearing_scale_bar_stays_visible_while_zooming_and_hides_after_quiet() =
    runComposeUiTest {
      mainClock.autoAdvance = false
      var zoom by mutableDoubleStateOf(10.0)
      setUnitDensityContent {
        BasicDisappearingScaleBar(
          metersPerDp = { 1.0 },
          zoom = { zoom },
          visibilityDuration = 200.milliseconds,
          exitTransition = ExitTransition.None,
          modifier = Modifier.testTag("disappearing-scale-bar"),
        )
      }
      mainClock.advanceTimeByFrame()
      onNodeWithTag("disappearing-scale-bar").assertIsDisplayed()

      // Still visible just before expiry, then hidden once quiet exceeds visibilityDuration.
      mainClock.advanceTimeBy(150)
      onNodeWithTag("disappearing-scale-bar").assertIsDisplayed()

      mainClock.advanceTimeBy(100)
      onNodeWithTag("disappearing-scale-bar").assertDoesNotExist()

      zoom = 12.0
      mainClock.advanceTimeByFrame()
      onNodeWithTag("disappearing-scale-bar").assertIsDisplayed()
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun disappearing_timer_extends_and_shortens_deadlines_on_shared_clock() = runTest {
    var zoom by mutableDoubleStateOf(10.0)
    var duration by mutableStateOf(200.milliseconds)
    var visible = false

    val job = launch {
      runDisappearingTimer(
        value = { zoom },
        visibilityDuration = { duration },
        timeSource = testScheduler.timeSource,
      ) {
        visible = it
      }
    }
    runCurrent()
    assertTrue(visible)

    // Extending via rapid zoom updates keeps the bar visible until 200ms after the last change.
    advanceTimeBy(150)
    runCurrent()
    assertTrue(visible)
    zoom = 10.5
    Snapshot.sendApplyNotifications()
    runCurrent()

    advanceTimeBy(199)
    runCurrent()
    assertTrue(visible)
    advanceTimeBy(1)
    runCurrent()
    assertFalse(visible)

    // Shortening duration from 3s to 200ms wakes earlier rather than waiting 3s.
    duration = 3.seconds
    zoom = 11.0
    Snapshot.sendApplyNotifications()
    runCurrent()
    assertTrue(visible)

    advanceTimeBy(50)
    duration = 200.milliseconds
    zoom = 11.5
    Snapshot.sendApplyNotifications()
    runCurrent()
    advanceTimeBy(199)
    runCurrent()
    assertTrue(visible)
    advanceTimeBy(1)
    runCurrent()
    assertFalse(visible)

    // Transitioning from Duration.INFINITE to a finite duration hides after the finite duration.
    duration = Duration.INFINITE
    zoom = 12.0
    Snapshot.sendApplyNotifications()
    runCurrent()
    advanceTimeBy(10_000)
    runCurrent()
    assertTrue(visible)

    duration = 200.milliseconds
    zoom = 12.5
    Snapshot.sendApplyNotifications()
    runCurrent()
    advanceTimeBy(199)
    runCurrent()
    assertTrue(visible)
    advanceTimeBy(1)
    runCurrent()
    assertFalse(visible)

    job.cancel()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun disappearing_timer_still_hides_after_zero_duration_on_immediate_dispatcher() = runTest {
    var zoom by mutableDoubleStateOf(10.0)
    var duration by mutableStateOf(Duration.ZERO)
    var visible = true

    val job =
      launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
        runDisappearingTimer(
          value = { zoom },
          visibilityDuration = { duration },
          timeSource = testScheduler.timeSource,
        ) {
          visible = it
        }
      }
    assertFalse(visible)

    duration = 20.milliseconds
    zoom = 11.0
    Snapshot.sendApplyNotifications()
    assertTrue(visible)

    advanceTimeBy(19)
    runCurrent()
    assertTrue(visible)
    advanceTimeBy(1)
    runCurrent()
    assertFalse(visible)

    job.cancel()
  }

  @Test
  fun projectionOnlyViewportChangeRecomposesChildTakingViewport() = runComposeUiTest {
    val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
    val map = runtime.createMapState(baseStyle = BaseStyle.Empty)
    val camera = CameraPosition(center = Position(0.0, 0.0), zoom = 4.0)
    val size = DpSize(300.dp, 300.dp)
    val observed = mutableListOf<Any?>()
    map.setViewportForTest(Viewport(camera, size, transformKey = "perspective"))
    setUnitDensityContent {
      MapOverlayHost(
        overlay = {
          val viewport = LocalViewport.current
          if (viewport != null) ViewportKeyObserver(viewport) { observed += it }
        },
        mapState = map,
        modifier = Modifier.size(300.dp),
      )
    }
    waitForIdle()
    assertEquals(listOf<Any?>("perspective"), observed)

    runOnIdle { map.setViewportForTest(Viewport(camera, size, transformKey = "oblique")) }
    waitForIdle()
    assertEquals(listOf<Any?>("perspective", "oblique"), observed)
    map.close()
    runtime.close()
  }

  @Test
  fun geographic_layout_places_mixed_aligned_placed_at_and_placed_towards_children_together() =
    runComposeUiTest {
      val runtime = mapRuntimeForTest()
      val map = runtime.createMapState(BaseStyle.Empty)
      val occludedTarget = Position(180.0, 150.0)
      val occludedOutsideTarget = Position(1000.0, 250.0)
      map.setViewportForTest(
        projectingViewport(
          size = DpSize(300.dp, 300.dp),
          isOccluded = { it == occludedTarget || it == occludedOutsideTarget },
        ) { position ->
          DpOffset(position.longitude.dp, position.latitude.dp)
        },
      )
      val outsideState = PlacedTowardsState()
      val occludedTowardsState = PlacedTowardsState()
      val insideState = PlacedTowardsState()

      setUnitDensityContent {
        MapOverlayHost(
          mapState = map,
          modifier = Modifier.size(300.dp).testTag("map"),
          overlay = {
            Box(Modifier.size(12.dp).align(Alignment.TopStart).testTag("aligned-start"))
            Box(
              Modifier.placedAt(Position(60.0, 80.0), Alignment.Center).size(10.dp).testTag("at-1"),
            )
            Box(
              Modifier.placedAt(occludedTarget, Alignment.Center)
                .size(10.dp)
                .testTag("at-occluded"),
            )
            Box(
              Modifier.placedTowards(Position(1000.0, 150.0), outsideState)
                .size(10.dp)
                .testTag("towards-outside"),
            )
            Box(
              Modifier.placedAt(Position(200.0, 220.0), Alignment.TopStart)
                .size(16.dp)
                .testTag("at-2"),
            )
            Box(
              Modifier.placedTowards(occludedOutsideTarget, occludedTowardsState)
                .size(10.dp)
                .testTag("towards-occluded"),
            )
            Box(
              Modifier.placedTowards(Position(150.0, 150.0), insideState)
                .size(10.dp)
                .testTag("towards-inside"),
            )
            Box(Modifier.size(14.dp).align(Alignment.BottomEnd).testTag("aligned-end"))
          },
        )
      }
      waitForIdle()

      val mapBounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
      val alignedStart = onNodeWithTag("aligned-start").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.left, alignedStart.left)
      assertEquals(mapBounds.top, alignedStart.top)

      val alignedEnd = onNodeWithTag("aligned-end").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.right, alignedEnd.right)
      assertEquals(mapBounds.bottom, alignedEnd.bottom)

      val at1 = onNodeWithTag("at-1").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.left + 55.dp, at1.left)
      assertEquals(mapBounds.top + 75.dp, at1.top)

      val at2 = onNodeWithTag("at-2").getUnclippedBoundsInRoot()
      assertEquals(mapBounds.left + 200.dp, at2.left)
      assertEquals(mapBounds.top + 220.dp, at2.top)

      onNodeWithTag("at-occluded").assertIsNotDisplayed()
      onNodeWithTag("towards-outside").assertIsDisplayed()
      assertTrue(outsideState.isPlaced)
      assertEquals(90f, outsideState.angleDegrees, 1f)

      // placedTowards is not hidden by globe occlusion.
      onNodeWithTag("towards-occluded").assertIsDisplayed()
      assertTrue(occludedTowardsState.isPlaced)

      onNodeWithTag("towards-inside").assertIsNotDisplayed()
      assertFalse(insideState.isPlaced)

      map.close()
      runtime.close()
    }

  @Test
  fun a_position_behind_the_camera_hides_placed_at_and_points_placed_towards_away_from_its_mirror() =
    runComposeUiTest {
      val runtime = mapRuntimeForTest()
      val map = runtime.createMapState(BaseStyle.Empty)
      val behind = Position(200.0, 150.0)
      map.setViewportForTest(
        projectingViewport(size = DpSize(300.dp, 300.dp), isInFront = { it != behind }) {
          DpOffset(it.longitude.dp, it.latitude.dp)
        },
      )
      val towards = PlacedTowardsState()
      setUnitDensityContent {
        MapOverlayHost(
          mapState = map,
          modifier = Modifier.size(300.dp),
          overlay = {
            Box(Modifier.placedAt(behind).size(10.dp).testTag("at"))
            Box(Modifier.placedTowards(behind, towards).size(10.dp).testTag("towards"))
          },
        )
      }
      waitForIdle()

      onNodeWithTag("at").assertIsNotDisplayed()
      onNodeWithTag("towards").assertIsDisplayed()
      assertEquals(270f, towards.angleDegrees, 1f)
      map.close()
      runtime.close()
    }

  @Test
  fun placed_at_with_match_parent_size_still_enters_the_projection_batch() = runComposeUiTest {
    val runtime = mapRuntimeForTest()
    val map = runtime.createMapState(BaseStyle.Empty)
    map.setViewportForTest(
      projectingViewport(DpSize(300.dp, 300.dp)) { position ->
        DpOffset(position.longitude.dp, position.latitude.dp)
      },
    )
    setUnitDensityContent {
      MapOverlayHost(
        mapState = map,
        modifier = Modifier.size(300.dp).testTag("map"),
        overlay = {
          Box(
            Modifier.matchParentSize()
              .placedAt(Position(10.0, 20.0), Alignment.TopStart)
              .testTag("full-placed"),
          )
          Box(
            Modifier.placedAt(Position(80.0, 90.0), Alignment.TopStart)
              .size(10.dp)
              .testTag("second-placed"),
          )
        },
      )
    }
    waitForIdle()
    val mapBounds = onNodeWithTag("map").getUnclippedBoundsInRoot()
    val fullBounds = onNodeWithTag("full-placed").getUnclippedBoundsInRoot()
    assertEquals(mapBounds.left + 10.dp, fullBounds.left)
    assertEquals(mapBounds.top + 20.dp, fullBounds.top)
    assertEquals(300.dp, fullBounds.right - fullBounds.left)
    val secondBounds = onNodeWithTag("second-placed").getUnclippedBoundsInRoot()
    assertEquals(mapBounds.left + 80.dp, secondBounds.left)
    assertEquals(mapBounds.top + 90.dp, secondBounds.top)
    map.close()
    runtime.close()
  }
}

@Composable
private fun ViewportKeyObserver(viewport: Viewport, onObserved: (Any?) -> Unit) {
  SideEffect { onObserved(viewport.transformKey) }
}

/**
 * Sets [content] at a density of 1, so every dp is a whole pixel and the 300 dp maps still fit a
 * small test window. At a fractional density, Compose places each node on a whole pixel, so its
 * bounds can differ by a fraction of a dp from the dp sums these tests expect.
 */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.setUnitDensityContent(content: @Composable () -> Unit) = setContent {
  CompositionLocalProvider(LocalDensity provides Density(1f), content = content)
}

@Composable
private fun ViewportReader(onWidth: (Dp) -> Unit) {
  val width = LocalViewport.current?.size?.width
  SideEffect { onWidth(requireNotNull(width)) }
}
