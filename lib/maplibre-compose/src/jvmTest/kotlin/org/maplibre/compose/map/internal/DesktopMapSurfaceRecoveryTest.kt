package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.ProjectedPosition
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.spatialk.geojson.Position

@OptIn(ExperimentalTestApi::class)
class DesktopMapSurfaceRecoveryTest {

  @Test
  fun rearmed_desktop_frames_observe_maximum_fps() = runFfiComposeUiTest {
    // The cap holds on the frame clock, whose time this test's clock advances by whole frames.
    val starts = mutableListOf<Long>()
    val capped =
      RecordingRenderer(
        maximumFps = 10,
        additionalFrameRequests = 3,
        onRender = { _, _, _ -> starts += mainClock.currentTime },
      )
    val factory = FakeMapHostFactory()
    val result = factory.create(factory.bridges.single())
    setContent { TextureMapSurface(capped, result, Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) { starts.size == 4 }
    waitForIdle()
    for ((previous, next) in starts.zipWithNext()) {
      val interval = (next - previous).milliseconds
      assertTrue(interval >= 90.milliseconds, "A rearmed frame bypassed maximumFps: $interval")
    }
  }

  @Test
  fun a_completed_frame_is_presented_before_the_next_capped_render() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val starts = mutableListOf<Long>()
    var presentedAt: Long? = null
    lateinit var session: MapHostSession
    val renderer =
      RecordingRenderer(
        maximumFps = 10,
        onRender = { host, frame, _ ->
          session = host
          if (frame.allowRender) starts += mainClock.currentTime
        },
        createProjection = { RecordingProjection(it.target.extent, 1) },
        onPresent = { if (it != null) presentedAt = mainClock.currentTime },
      )
    // The first demand returns before its image is ready.
    renderer.skipNextRender = true
    val width = mutableStateOf(64.dp)
    val factory = FakeMapHostFactory()
    val result = factory.create(factory.bridges.single())
    setContent { TextureMapSurface(renderer, result, Modifier.size(width.value, 64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) {
      mainClock.advanceTimeByFrame()
      starts.isNotEmpty()
    }
    val original = renderer.renderTargets.single().extent
    width.value = 96.dp
    mainClock.advanceTimeBy(48)
    session.frameReady()
    mainClock.advanceTimeByFrame()
    assertEquals(mainClock.currentTime, presentedAt)
    assertEquals(original, renderer.renderTargets.last().extent)
    assertEquals(1, starts.size)
    mainClock.advanceTimeBy(48)
    assertNotEquals(original, renderer.renderTargets.last().extent)
    assertEquals(2, starts.size)
    assertTrue(starts[1] - starts[0] >= 90)
  }

  @Test
  fun resizing_a_desktop_surface_observes_maximum_fps() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val starts = mutableListOf<Long>()
    val capped =
      RecordingRenderer(
        maximumFps = 10,
        onRender = { _, _, _ -> starts += mainClock.currentTime },
      )
    val factory = FakeMapHostFactory()
    val result = factory.create(factory.bridges.single())
    val width = mutableStateOf(64.dp)
    setContent { TextureMapSurface(capped, result, Modifier.size(width.value, 64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) {
      mainClock.advanceTimeByFrame()
      starts.size == 1
    }
    // Rapid resizes on consecutive display frames must not bypass the 10 fps cap.
    repeat(3) { step ->
      width.value = (65 + step).dp
      mainClock.advanceTimeByFrame()
    }
    assertEquals(1, starts.size, "Resizing on consecutive frames bypassed maximumFps: $starts")
    waitUntil(timeoutMillis = TimeoutMillis) {
      mainClock.advanceTimeByFrame()
      starts.size == 2
    }
    val interval = (starts[1] - starts[0]).milliseconds
    assertTrue(interval >= 90.milliseconds, "Resized frame bypassed maximumFps: $interval")
  }

  @Test
  fun detaching_disconnects_scheduling_without_touching_the_host_and_reattaching_resumes() {
    val renderer = RecordingRenderer()
    val host = FakeMapHost()
    var consumerAccesses = 0
    val throwingHost =
      object : MapHost by host {
        override fun completeConsumerAccess() {
          consumerAccesses++
          throw MapHostException("Compose renderer does not match the map host")
        }
      }
    val controller = TextureSurfaceController(renderer, MapHostResult.Created(throwingHost))
    var firstWakeCount = 0
    controller.attach { firstWakeCount++ }
    assertEquals(1, firstWakeCount)

    controller.detach()
    assertEquals(0, consumerAccesses)
    assertEquals(0, renderer.closeCount)
    renderer.requestFrame()
    assertEquals(1, firstWakeCount)

    var secondWakeCount = 0
    controller.attach { secondWakeCount++ }
    assertEquals(1, secondWakeCount)
    renderer.requestFrame()
    assertEquals(2, secondWakeCount)

    controller.close()
    assertTrue(host.closed)
  }

  @Test
  fun surface_attachment_runs_on_the_host_renderer() {
    val renderer = RecordingRenderer()
    val host = FakeMapHost()
    val queued = ArrayDeque<() -> Unit>()
    val queuedHost =
      object : MapHost by host {
        override fun enqueueRenderer(action: () -> Unit): Boolean {
          queued.addLast(action)
          return true
        }
      }
    val controller = TextureSurfaceController(renderer, MapHostResult.Created(queuedHost))
    controller.attach {}
    assertTrue(renderer.lifecycle.isEmpty())
    queued.removeFirst()()
    assertEquals(listOf("onSurfaceAvailable"), renderer.lifecycle)
    controller.close()
    assertTrue(host.closed)
  }

  @Test
  fun failed_renderer_release_still_closes_the_host() {
    val renderer = RecordingRenderer(failingSurfaceLosses = 1)
    val host = FakeMapHost()
    val controller = TextureSurfaceController(renderer, MapHostResult.Created(host))
    controller.attach {}
    controller.close()
    assertEquals(1, renderer.surfaceLostCount)
    assertTrue(host.closed)
  }

  @Test
  fun hiding_a_surface_clears_its_projection_without_waiting_for_a_capped_frame() =
    runFfiComposeUiTest {
      var published = false
      val projectingRenderer =
        RecordingRenderer(
          maximumFps = 1,
          createProjection = { frame -> RecordingProjection(frame.target.extent, 1) },
          onPresent = { projection -> published = projection != null },
        )
      val factory = FakeMapHostFactory()
      val result = factory.create(factory.bridges.single())
      val visible = mutableStateOf(true)
      setContent {
        TextureMapSurface(
          projectingRenderer,
          result,
          Modifier.size(64.dp),
          presentFrames = visible.value,
        )
      }
      waitUntil(timeoutMillis = TimeoutMillis) { published }
      runOnIdle { visible.value = false }
      waitForIdle()
      assertFalse(published)
    }

  @Test
  fun an_unsuccessful_draw_does_not_reset_the_recovery_budget() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory()
    val host = (factory.create(factory.bridges.single()) as MapHostResult.Created).host
    var draws = 0
    val failingHost =
      object : MapHost by host {
        override fun draw(
          scope: DrawScope,
          target: MapRenderTarget,
          slot: Int,
          destination: MapDestination,
        ): Boolean {
          draws++
          if (draws % 2 == 1) throw RecoverableFrameException("deliberate draw failure", null)
          return false
        }
      }
    val result = MapHostResult.Created(failingHost)
    setContent { TextureMapSurface(renderer, result, Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }
    assertEquals(7, draws)
    assertEquals(MaxRecoveryAttempts, renderer.surfaceLostCount)
  }

  @Test
  fun disposal_cancels_a_queued_frame_and_rejects_late_requests() = runFfiComposeUiTest {
    mainClock.autoAdvance = false
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory()
    val result = factory.create(factory.bridges.single())
    val show = mutableStateOf(true)
    setContent { if (show.value) TextureMapSurface(renderer, result, Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) {
      mainClock.advanceTimeByFrame()
      renderer.renderedFrames > 0
    }
    runOnIdle {
      renderer.requestFrame()
      show.value = false
    }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    val host = factory.created.single()
    val acquired = host.acquireCount
    assertTrue(host.closed)
    renderer.requestFrame()
    repeat(3) { mainClock.advanceTimeByFrame() }
    waitForIdle()
    assertEquals(acquired, host.acquireCount)
  }

  @Test
  fun requests_coalesce_and_unrelated_measurement_does_not_acquire_a_target() =
    runFfiComposeUiTest {
      val renderer = RecordingRenderer()
      val factory = FakeMapHostFactory()
      val result = factory.create(factory.bridges.single())
      val measureTick = mutableStateOf(0)
      setContent {
        TextureMapSurface(
          renderer,
          result,
          Modifier.size(64.dp).layout { measurable, constraints ->
            val child =
              measurable.measure(
                constraints.copy(maxWidth = constraints.maxWidth + measureTick.value),
              )
            layout(child.width, child.height) { child.place(0, 0) }
          },
        )
      }
      waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames > 0 }
      waitForIdle()
      val host = factory.created.single()
      val acquired = host.acquireCount
      measureTick.value++
      waitForIdle()
      assertEquals(acquired, host.acquireCount)
      runOnIdle { repeat(20) { renderer.requestFrame() } }
      waitUntil(timeoutMillis = TimeoutMillis) { host.acquireCount > acquired }
      waitForIdle()
      assertEquals(acquired + 1, host.acquireCount)
    }

  @Test
  fun requests_during_preparation_produce_one_later_attempt() = runFfiComposeUiTest {
    val renderer = RecordingRenderer(additionalFrameRequests = 1)
    val factory = FakeMapHostFactory()
    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames == 2 }
    waitForIdle()
    assertEquals(2, factory.created.single().acquireCount)
  }

  @Test
  fun preparation_publishes_before_overlay_placement_and_retains_skipped_projections() =
    runFfiComposeUiTest {
      val factory = FakeMapHostFactory()
      val host = (factory.create(factory.bridges.single()) as MapHostResult.Created).host
      var placedProjection = 0
      val drawnProjections = mutableListOf<Int>()
      val placementsAtDraw = mutableListOf<Pair<Int, Int>>()
      val published = mutableStateOf(0)
      var nextProjection = 0
      val renderer =
        RecordingRenderer(
          createProjection = { frame ->
            val id = ++nextProjection
            RecordingProjection(frame.target.extent, id)
          },
          onPresent = { projection ->
            published.value = (projection as? RecordingProjection)?.id ?: 0
          },
        )
      val recordingHost =
        object : MapHost by host {
          override fun draw(
            scope: DrawScope,
            target: MapRenderTarget,
            slot: Int,
            destination: MapDestination,
          ): Boolean {
            placementsAtDraw += published.value to placedProjection
            drawnProjections += placedProjection
            return host.draw(scope, target, slot, destination)
          }
        }
      val show = mutableStateOf(true)
      setContent {
        if (show.value)
          Box(Modifier.size(64.dp)) {
            TextureMapSurface(
              renderer,
              MapHostResult.Created(recordingHost),
              Modifier.size(64.dp),
            )
            Box(
              Modifier.size(64.dp).layout { measurable, constraints ->
                val child = measurable.measure(constraints)
                layout(child.width, child.height) {
                  placedProjection = published.value
                  child.place(0, 0)
                }
              },
            )
          }
      }
      waitUntil(timeoutMillis = TimeoutMillis) { drawnProjections.isNotEmpty() }
      waitForIdle()
      val retained = published.value
      renderer.skipAllRenders = true
      renderer.requestFrame()
      waitUntil(timeoutMillis = TimeoutMillis) { renderer.skippedFrames > 0 }
      waitForIdle()
      assertEquals(retained, published.value)
      renderer.skipAllRenders = false
      renderer.requestFrame()
      waitUntil(timeoutMillis = TimeoutMillis) { published.value > retained }
      waitForIdle()
      assertTrue(
        placementsAtDraw.all { it.first == it.second },
        "published versus placed: $placementsAtDraw",
      )
    }

  @Test
  fun a_host_creation_failure_closes_the_renderer_once() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val showSurface = mutableStateOf(true)
    val failure =
      MapHostResult.Failed(
        "could not create the deliberate test host",
        IllegalStateException("deliberate host creation failure"),
      )

    setContent {
      if (showSurface.value) {
        TextureMapSurface(renderer, failure, Modifier.size(64.dp))
      }
    }
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }
    showSurface.value = false
    waitForIdle()
    assertEquals(1, renderer.closeCount)
  }

  @Test
  fun a_host_that_fails_one_acquire_recovers_and_renders_a_later_frame() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory(configureHost = { it.failingAcquires = 1 })

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames > 0 }

    val host = factory.created.single()
    assertEquals(1, renderer.surfaceLostCount)
    assertEquals(
      listOf("onSurfaceAvailable", "onSurfaceLost", "onSurfaceAvailable"),
      renderer.lifecycle,
    )
    assertTrue(host.acquireCount >= 2)
    assertEquals(0, renderer.closeCount)
  }

  @Test
  fun a_skipped_frame_keeps_drawing_the_last_rendered_target() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory(configureHost = { it.rotateTargetsOnAcquire = true })
    setSurfaceContent(renderer, factory)
    val host = factory.created.single()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawnTargets.isNotEmpty() }
    waitForIdle()
    val renderedTarget = host.drawnTargets.last()
    val drawsBeforeSkip = host.drawnTargets.size

    renderer.skipAllRenders = true
    renderer.requestFrame()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawnTargets.size > drawsBeforeSkip }
    waitForIdle()

    val skippedTarget = renderer.renderTargets.last()
    assertNotEquals(renderedTarget, skippedTarget)
    assertEquals(renderer.renderedFrames - renderer.skippedFrames, host.completedFrames)
    assertTrue(host.drawnTargets.drop(drawsBeforeSkip).all { it == renderedTarget })
    assertFalse(skippedTarget in host.drawnTargets)
    assertTrue(host.leakedFrames.isEmpty())
  }

  @Test
  fun a_wider_texture_is_drawn_into_the_requested_map_bounds() = runFfiComposeUiTest {
    val host = FakeMapHost()
    val renderer =
      RecordingRenderer(
        onRender = { _, frame, _ ->
          val extent = frame.target.extent
          val width = extent.physicalWidth + 42
          val slot = (frame.target as VulkanImageTarget).copy(imageWidth = width)
          frame.target = TextureRingTarget(listOf(slot))
          frame.renderedExtent =
            MapExtent.fromPhysical(width, extent.physicalHeight, extent.scaleFactor)
        },
      )
    setContent { TextureMapSurface(renderer, MapHostResult.Created(host), Modifier.size(64.dp)) }
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
    val draw = host.drawRecords.last()
    assertEquals(0, draw.destinationLeft)
    assertEquals(draw.scopeWidth, draw.destinationWidth)
  }

  @Test
  fun resizes_acquire_targets_for_the_current_draw_size() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory()
    val size = mutableStateOf(64.dp)
    val hostResult = factory.create(factory.bridges.single())

    setContent { TextureMapSurface(renderer, hostResult, Modifier.size(size.value)) }
    val host = factory.created.single()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
    for (nextSize in listOf(96.dp, 48.dp, 80.dp)) {
      val drawsBeforeResize = host.drawRecords.size
      renderer.skipNextRender = true
      size.value = nextSize
      waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.size > drawsBeforeResize }
      waitForIdle()

      for (draw in host.drawRecords.drop(drawsBeforeResize)) {
        assertEquals(draw.destinationWidth, draw.target.extent.physicalWidth)
        assertEquals(draw.destinationHeight, draw.target.extent.physicalHeight)
      }
    }
  }

  @Test
  fun a_frame_completed_at_the_previous_size_is_centered_in_the_new_bounds() = runFfiComposeUiTest {
    val host = FakeMapHost()
    var previous: MapRenderTarget? = null
    val renderer =
      RecordingRenderer(
        onRender = { _, frame, _ ->
          val requested = frame.target
          previous?.let { frame.target = it }
          previous = requested
        },
      )
    val size = mutableStateOf(64.dp)
    setContent {
      TextureMapSurface(renderer, MapHostResult.Created(host), Modifier.size(size.value))
    }
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
    val first = host.drawRecords.last().target
    size.value = 96.dp
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames >= 2 }
    waitForIdle()

    val draw = host.drawRecords.last()
    assertEquals(first, draw.target)
    assertEquals((draw.scopeWidth - draw.destinationWidth) / 2, draw.destinationLeft)
    assertEquals((draw.scopeHeight - draw.destinationHeight) / 2, draw.destinationTop)
  }

  @Test
  fun resize_keeps_presenting_when_the_new_frame_is_skipped() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory()
    val size = mutableStateOf(64.dp)
    val hostResult = factory.create(factory.bridges.single())

    setContent { TextureMapSurface(renderer, hostResult, Modifier.size(size.value)) }
    val host = factory.created.single()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
    val lastRenderedTarget = host.drawRecords.last().target
    val drawsBeforeResize = host.drawRecords.size

    renderer.skipAllRenders = true
    size.value = 257.dp
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.skippedFrames > 0 }
    waitForIdle()

    val resizeDraws = host.drawRecords.drop(drawsBeforeResize)
    assertTrue(resizeDraws.isNotEmpty())
    assertTrue(resizeDraws.all { it.target == lastRenderedTarget })
    for (draw in resizeDraws) {
      assertEquals(draw.target.extent.physicalWidth, draw.destinationWidth)
      assertEquals(draw.target.extent.physicalHeight, draw.destinationHeight)
      assertEquals((draw.scopeWidth - draw.destinationWidth) / 2, draw.destinationLeft)
      assertEquals((draw.scopeHeight - draw.destinationHeight) / 2, draw.destinationTop)
    }
  }

  @Test
  fun resize_aligns_the_completed_frames_camera_anchor_with_the_current_anchor() =
    runFfiComposeUiTest {
      val renderer = RecordingRenderer()
      val factory = FakeMapHostFactory()
      val size = mutableStateOf(64.dp)
      val hostResult = factory.create(factory.bridges.single())
      renderer.presentationAnchorOffsetX = 12
      renderer.presentationAnchorOffsetY = -4

      setContent { TextureMapSurface(renderer, hostResult, Modifier.size(size.value)) }
      val host = factory.created.single()
      waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
      val completedTarget = host.drawRecords.last().target
      val drawsBeforeResize = host.drawRecords.size

      renderer.presentationAnchorOffsetX = 24
      renderer.presentationAnchorOffsetY = 8
      renderer.skipAllRenders = true
      size.value = 96.dp
      waitUntil(timeoutMillis = TimeoutMillis) { renderer.skippedFrames > 0 }
      waitForIdle()

      val resizeDraws = host.drawRecords.drop(drawsBeforeResize)
      assertTrue(resizeDraws.isNotEmpty())
      assertTrue(resizeDraws.all { it.target == completedTarget })
      // Once prepare runs at the new size, the completed frame aligns with the current anchor
      // (shifted by the anchor's move of 12 pixels on each axis).
      val alignedDraw = resizeDraws.last()
      assertEquals(
        (alignedDraw.scopeWidth - alignedDraw.destinationWidth) / 2 + 12,
        alignedDraw.destinationLeft,
      )
      assertEquals(
        (alignedDraw.scopeHeight - alignedDraw.destinationHeight) / 2 + 12,
        alignedDraw.destinationTop,
      )
    }

  @Test
  fun resize_preserves_completed_frame_anchor_before_first_prepare_at_new_size() =
    runFfiComposeUiTest {
      val renderer = RecordingRenderer()
      val factory = FakeMapHostFactory()
      val size = mutableStateOf(64.dp)
      val hostResult = factory.create(factory.bridges.single())
      renderer.presentationAnchorOffsetX = 12
      renderer.presentationAnchorOffsetY = -4

      setContent { TextureMapSurface(renderer, hostResult, Modifier.size(size.value)) }
      val host = factory.created.single()
      waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.isNotEmpty() }
      val completedTarget = host.drawRecords.last().target
      val drawsBeforeResize = host.drawRecords.size

      renderer.presentationAnchorOffsetX = 24
      renderer.presentationAnchorOffsetY = 8
      renderer.skipAllRenders = true
      host.notReadyAcquires = 2
      size.value = 96.dp
      waitUntil(timeoutMillis = TimeoutMillis) { host.drawRecords.size > drawsBeforeResize }

      // Before prepare succeeds at the new size, measurement preserves the completed frame's own
      // anchor offset rather than jumping to the renderer's cached anchor.
      val interimDraw = host.drawRecords[drawsBeforeResize]
      assertEquals(completedTarget, interimDraw.target)
      assertEquals(
        (interimDraw.scopeWidth - interimDraw.destinationWidth) / 2,
        interimDraw.destinationLeft,
      )
      assertEquals(
        (interimDraw.scopeHeight - interimDraw.destinationHeight) / 2,
        interimDraw.destinationTop,
      )

      waitUntil(timeoutMillis = TimeoutMillis) { renderer.skippedFrames > 0 }
      waitForIdle()
      val alignedDraw = host.drawRecords.last()
      assertEquals(completedTarget, alignedDraw.target)
      assertEquals(
        (alignedDraw.scopeWidth - alignedDraw.destinationWidth) / 2 + 12,
        alignedDraw.destinationLeft,
      )
      assertEquals(
        (alignedDraw.scopeHeight - alignedDraw.destinationHeight) / 2 + 12,
        alignedDraw.destinationTop,
      )
    }

  @Test
  fun extended_not_ready_does_not_consume_recovery() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory =
      FakeMapHostFactory(configureHost = { it.notReadyAcquires = MaxRecoveryAttempts + 20 })

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames > 0 }

    assertEquals(0, renderer.surfaceLostCount)
    assertEquals(MaxRecoveryAttempts + 21, factory.created.single().acquireCount)
    assertEquals(0, renderer.closeCount)
  }

  @Test
  fun not_ready_between_failures_neither_spends_nor_resets_recovery() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory =
      FakeMapHostFactory(
        configureHost = { host ->
          repeat(MaxRecoveryAttempts) {
            host.acquireOutcomes += FakeMapHost.AcquireOutcome.Failure
            host.acquireOutcomes += FakeMapHost.AcquireOutcome.NotReady
          }
          host.acquireOutcomes += FakeMapHost.AcquireOutcome.Failure
        },
      )

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    assertEquals(MaxRecoveryAttempts * 2 + 1, factory.created.single().acquireCount)
    assertEquals(MaxRecoveryAttempts, renderer.surfaceLostCount)
  }

  @Test
  fun a_successfully_presented_frame_resets_recovery() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory(configureHost = { it.failingAcquires = 1 })
    setSurfaceContent(renderer, factory)
    val host = factory.created.single()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawnTargets.isNotEmpty() }
    runOnIdle {
      host.failingAcquires = MaxRecoveryAttempts + 1
      renderer.requestFrame()
    }
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    assertEquals(MaxRecoveryAttempts + 1, renderer.surfaceLostCount)
    assertEquals(MaxRecoveryAttempts + 3, host.acquireCount)
  }

  @Test
  fun repeated_device_changes_each_recover_after_presenting() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory()
    setSurfaceContent(renderer, factory)
    val host = factory.created.single()
    waitUntil(timeoutMillis = TimeoutMillis) { host.drawnTargets.isNotEmpty() }

    // Desktop hosts fail one acquire per graphics-device change; each rebuild presents again.
    repeat(MaxRecoveryAttempts * 2) { change ->
      val before = runOnIdle {
        host.failingAcquires = 1
        renderer.requestFrame()
        host.drawnTargets.last()
      }
      waitUntil(timeoutMillis = TimeoutMillis) {
        renderer.surfaceLostCount == change + 1 && host.drawnTargets.last() !== before
      }
    }

    assertEquals(0, renderer.closeCount)
  }

  @Test
  fun a_renderer_that_fails_one_frame_recovers() = runFfiComposeUiTest {
    val renderer = RecordingRenderer(failingRenders = 1)
    val factory = FakeMapHostFactory()

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames > 0 }

    assertEquals(1, renderer.surfaceLostCount)
    assertEquals(0, renderer.closeCount)
  }

  @Test
  fun a_renderer_that_cannot_release_the_lost_surface_stops_recovery() = runFfiComposeUiTest {
    val renderer = RecordingRenderer(failingSurfaceLosses = 1)
    val factory = FakeMapHostFactory(configureHost = { it.failingAcquires = 1 })

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    assertEquals(1, renderer.surfaceLostCount)
    assertEquals(1, factory.created.single().acquireCount)
    assertEquals(listOf("onSurfaceAvailable", "onSurfaceLost"), renderer.lifecycle)
  }

  @Test
  fun repeated_acquire_failure_stops_at_the_bound() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory = FakeMapHostFactory(configureHost = { it.failingAcquires = Int.MAX_VALUE })

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    val host = factory.created.single()
    assertEquals(MaxRecoveryAttempts + 1, host.acquireCount)
    assertEquals(MaxRecoveryAttempts, renderer.surfaceLostCount)
    waitForIdle()
    assertEquals(MaxRecoveryAttempts + 1, host.acquireCount)
    assertEquals(1, renderer.closeCount)
  }

  @Test
  fun unexpected_renderer_failure_stops_without_retrying() = runFfiComposeUiTest {
    val renderer = RecordingRenderer(failingRenders = 1, unexpectedFailure = true)
    val factory = FakeMapHostFactory()

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    assertEquals(0, renderer.surfaceLostCount)
    assertEquals(1, factory.created.single().acquireCount)
  }

  @Test
  fun unexpected_host_failure_stops_without_retrying() = runFfiComposeUiTest {
    val renderer = RecordingRenderer()
    val factory =
      FakeMapHostFactory(
        configureHost = { host ->
          host.acquireOutcomes += FakeMapHost.AcquireOutcome.UnexpectedFailure
        },
      )

    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.closeCount == 1 }

    assertEquals(0, renderer.surfaceLostCount)
    assertEquals(1, factory.created.single().acquireCount)
  }

  @Test
  fun host_producer_sync_kinds_and_waits_pass_through_surface_session() = runFfiComposeUiTest {
    val expectedKinds = GpuSyncKindFlag.VULKAN_TIMELINE_SEMAPHORE or GpuSyncKindFlag.CPU_COMPLETE
    val sync = GpuSync(kind = GpuSyncKind.VULKAN_TIMELINE_SEMAPHORE, handle = 42uL, value = 7uL)
    var observedKinds: GpuSyncKindFlag? = null
    val renderer =
      RecordingRenderer(
        onRender = { host, _, _ ->
          observedKinds = host.producerSyncKinds
          host.awaitProducerSync(sync)
        },
      )
    val factory = FakeMapHostFactory(configureHost = { it.producerSyncKinds = expectedKinds })
    setSurfaceContent(renderer, factory)
    waitUntil(timeoutMillis = TimeoutMillis) { renderer.renderedFrames > 0 }
    waitForIdle()

    assertEquals(expectedKinds, observedKinds)
    assertEquals(
      listOf(sync.kind to sync.value),
      factory.created.single().awaitedProducerSyncs.map { it.kind to it.value },
    )

    val defaultHost = FakeMapHost()
    defaultHost.awaitProducerSync(GpuSync(GpuSyncKind.CPU_COMPLETE))
    assertFailsWith<IllegalStateException> { defaultHost.awaitProducerSync(sync) }
  }

  private fun ComposeUiTest.setSurfaceContent(
    renderer: MapRenderer,
    factory: FakeMapHostFactory,
  ) {
    val hostResult = factory.create(factory.bridges.single())
    setContent {
      TextureMapSurface(
        renderer = renderer,
        hostResult = hostResult,
        modifier = Modifier.size(64.dp),
      )
    }
  }

  private class RecordingProjection(
    override val extent: MapExtent,
    val id: Int,
  ) : MapFrameProjection {
    override val anchor = extent.centerPresentationAnchor()

    override fun project(positions: List<Position>): List<ProjectedPosition> =
      List(positions.size) { ProjectedPosition(DpOffset.Zero) }
  }

  private class RecordingRenderer(
    override val maximumFps: Int? = null,
    private var failingRenders: Int = 0,
    private val unexpectedFailure: Boolean = false,
    private var additionalFrameRequests: Int = 0,
    private var failingSurfaceLosses: Int = 0,
    private val onRender: ((MapHostSession, MapFrame, Boolean) -> Unit)? = null,
    private val createProjection: ((MapFrame) -> MapFrameProjection)? = null,
    private val onPresent: ((MapFrameProjection?) -> Unit)? = null,
  ) : MapRenderer {
    val lifecycle: MutableList<String> = mutableListOf()
    val renderTargets: MutableList<MapRenderTarget> = mutableListOf()
    var renderedFrames = 0
      private set

    var surfaceLostCount = 0
      private set

    var closeCount = 0
      private set

    var skipNextRender = false
    var skipAllRenders = false
    var presentationAnchorOffsetX = 0
    var presentationAnchorOffsetY = 0
    var skippedFrames = 0
      private set

    private var hostSession: MapHostSession? = null

    fun requestFrame() {
      hostSession?.requestFrame()
    }

    override fun onSurfaceAvailable(session: MapHostSession) {
      lifecycle += "onSurfaceAvailable"
      hostSession = session
    }

    override fun onSurfaceLost(session: MapHostSession) {
      surfaceLostCount++
      lifecycle += "onSurfaceLost"
      if (failingSurfaceLosses > 0) {
        failingSurfaceLosses--
        throw IllegalStateException("deliberate surface loss failure")
      }
    }

    override fun render(
      host: MapHostSession,
      frame: MapFrame,
      captureProjection: Boolean,
    ): FrameResult {
      onRender?.invoke(host, frame, captureProjection)
      if (failingRenders > 0) {
        failingRenders--
        val error = "renderer lost its device on generation ${frame.target.generation}"
        throw if (unexpectedFailure) IllegalStateException(error)
        else RecoverableFrameException(error, null)
      }
      frame.renderRequested = frame.allowRender
      renderedFrames++
      renderTargets += frame.target
      if (additionalFrameRequests > 0) {
        additionalFrameRequests--
        hostSession?.requestFrame()
      }
      if (skipNextRender || skipAllRenders) {
        skipNextRender = false
        skippedFrames++
        return FrameResult.AwaitUpdate
      }
      return FrameResult.Rendered(createProjection?.invoke(frame))
    }

    override fun presentFrame(
      projection: MapFrameProjection?,
      destination: MapDestination,
      scaleFactor: Double,
    ) {
      onPresent?.invoke(projection)
    }

    override fun presentationAnchor(extent: MapExtent): MapPresentationAnchor {
      val center = extent.centerPresentationAnchor()
      return MapPresentationAnchor(
        x = center.x + presentationAnchorOffsetX,
        y = center.y + presentationAnchorOffsetY,
      )
    }

    override fun close() {
      closeCount++
    }
  }

  private companion object {
    const val MaxRecoveryAttempts = 3
    const val TimeoutMillis = 10_000L
  }
}
