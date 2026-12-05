package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.FeaturesClickHandler
import org.maplibre.compose.layers.TestLayer
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.PresentationTestAdapter
import org.maplibre.compose.map.UnconfinedMain
import org.maplibre.compose.map.mapRuntimeForTest
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleBinding
import org.maplibre.compose.style.StyleSnapshot
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

class MapClickDispatcherTest {
  @Test
  fun click_families_follow_current_layer_order_and_skip_handlers_removed_by_an_earlier_callback() =
    runTest {
      for (family in
        listOf(TapFamily.Tap, TapFamily.DoubleTap, TapFamily.SecondaryClick, TapFamily.LongPress)) {
        Fixture().use { fixture ->
          val delivered = mutableListOf<String>()
          val nodes =
            listOf("back", "front").map { id ->
              val handler: FeaturesClickHandler = {
                delivered += id
                fixture.revision.value = StyleSnapshot.Empty
                ClickResult.Pass
              }
              fixture
                .node(id, handler)
                .copy(
                  onDoubleClick = handler,
                  onLongClick = handler,
                )
            }
          fixture.revision.value = StyleSnapshot(emptyList(), nodes, emptyList())
          val path = checkNotNull(fixture.dispatcher.capture(family))
          // The engine moves "back" to the top before the click is delivered.
          fixture.target.layers = listOf("front", "back")
          path.deliver(ClickEvent(fixture.sample))
          assertEquals(listOf("back"), delivered, family.name)
        }
      }
    }

  @Test
  fun a_tap_waits_for_the_layer_order() = runTest {
    Fixture().use { fixture ->
      // The style has loaded, but the read that publishes its layer order has not finished.
      fixture.target.layerOrderGate = CompletableDeferred()
      var handled = 0
      var unhandled = 0
      fixture.revision.value =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              handled++
              ClickResult.Consume
            },
          ),
          emptyList(),
        )
      fixture.configure(
        MapInteractions {
          callbacks {
            click {
              onUnhandled {
                unhandled++
                ClickResult.Pass
              }
            }
          }
        },
      )

      val path = checkNotNull(fixture.dispatcher.capture(TapFamily.Tap))
      val delivery = async(start = CoroutineStart.UNDISPATCHED) { path.deliver(fixture.event) }
      assertFalse(delivery.isCompleted, "the tap waits for the layer order")
      assertEquals(0, unhandled)
      fixture.target.layerOrderGate!!.complete(Unit)

      assertTrue(delivery.await().consumed)
      assertEquals(1, handled)
      assertEquals(0, unhandled)
    }
  }

  @Test
  fun a_waiting_tap_is_dropped_when_the_target_stops_being_current() = runTest {
    Fixture().use { fixture ->
      fixture.target.layerOrderGate = CompletableDeferred()
      var handled = 0
      var unhandled = 0
      fixture.revision.value =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              handled++
              ClickResult.Consume
            },
          ),
          emptyList(),
        )
      fixture.configure(
        MapInteractions {
          callbacks {
            click {
              onUnhandled {
                unhandled++
                ClickResult.Pass
              }
            }
          }
        },
      )
      val path = checkNotNull(fixture.dispatcher.capture(TapFamily.Tap))
      val delivery = async(start = CoroutineStart.UNDISPATCHED) { path.deliver(fixture.event) }
      assertFalse(delivery.isCompleted, "the tap waits for the layer order")

      // The presentation detaches before its style finishes loading.
      fixture.target.isCurrent = false
      fixture.target.layerOrderGate!!.complete(Unit)

      assertTrue(delivery.await().consumed)
      assertFalse(path.isValid())
      assertEquals(0, handled)
      assertEquals(0, unhandled)
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun a_waiting_click_target_cancels_promptly_when_the_presentation_detaches() = runTest {
    val runtime = mapRuntimeForTest(mainDispatcher = UnconfinedMain)
    val state = runtime.createMapState(BaseStyle.Empty)
    val adapter = PresentationTestAdapter()
    val token = state.reservePresentation(MapPresentationOwnerToken())
    state.publishPresentation(token, adapter)
    val loadedStyle = mutableStateOf<StyleBinding?>(null)
    try {
      val target = checkNotNull(state.captureClickTarget(loadedStyle))
      val waiting = async(start = CoroutineStart.UNDISPATCHED) { target.layerOrder() }
      runCurrent()
      assertFalse(waiting.isCompleted, "layerOrder waits while the style has not loaded")

      state.releasePresentation(token, adapter)
      runCurrent()

      assertTrue(waiting.isCompleted, "detaching cancels a waiting click immediately")
      assertFailsWith<CancellationException> { waiting.await() }
      assertFalse(target.isCurrent)
    } finally {
      state.close()
      runtime.close()
      runtime.awaitClosed()
    }
  }

  @Test
  fun no_click_is_captured_while_no_map_is_presented() = runTest {
    Fixture().use { fixture ->
      fixture.presented = false
      assertNull(fixture.dispatcher.capture(TapFamily.Tap))
    }
  }

  @Test
  fun layers_and_unhandled_follow_loaded_order_and_padding() = runTest {
    Fixture().use { fixture ->
      val order = mutableListOf<String>()
      fixture.target.featureOffsets["front"] = DpOffset(12.dp, 20.dp)
      val back =
        fixture.node("back") { features ->
          assertEquals(JsonPrimitive("back"), features.single().properties?.get("id"))
          order += "back"
          ClickResult.Pass
        }
      val front =
        fixture
          .node("front") { features ->
            assertEquals(JsonPrimitive("front"), features.single().properties?.get("id"))
            order += "front"
            ClickResult.Pass
          }
          .copy(hitPadding = 5.dp)
      fixture.revision.value = StyleSnapshot(emptyList(), listOf(front, back), emptyList())
      fixture.configure(
        MapInteractions {
          callbacks {
            click {
              onUnhandled {
                order += "unhandled"
                ClickResult.Pass
              }
            }
          }
        },
      )
      assertEquals(
        ClickResult.Pass,
        fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event),
      )
      assertEquals(listOf("front", "back", "unhandled"), order)
    }
  }

  @Test
  fun suspended_query_uses_latest_surviving_handler_and_skips_replaced_registration() = runTest {
    Fixture().use { fixture ->
      val order = mutableListOf<String>()
      val back =
        fixture.node("back") {
          order += "old back"
          ClickResult.Pass
        }
      val front =
        fixture.node("front") {
          order += "old front"
          ClickResult.Pass
        }
      fixture.revision.value = StyleSnapshot(emptyList(), listOf(back, front), emptyList())
      fixture.target.gate = CompletableDeferred()
      val path = fixture.dispatcher.capture(TapFamily.Tap)!!
      val delivery = async { path.deliver(fixture.event) }
      fixture.target.entered.await()
      fixture.revision.value =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("back") {
              order += "new back"
              ClickResult.Pass
            },
            front.copy(
              onClick = {
                order += "latest front"
                ClickResult.Pass
              },
            ),
          ),
          emptyList(),
        )
      fixture.target.gate!!.complete(Unit)
      delivery.await()
      assertEquals(listOf("latest front"), order)
    }
  }

  @Test
  fun style_invalidation_during_a_query_stops_handlers_and_fallthrough() = runTest {
    Fixture().use { fixture ->
      var calls = 0
      fixture.revision.value =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              calls++
              ClickResult.Pass
            },
          ),
          emptyList(),
        )
      fixture.target.gate = CompletableDeferred()
      val path = fixture.dispatcher.capture(TapFamily.Tap)!!
      val delivery = async { path.deliver(fixture.event) }
      fixture.target.entered.await()
      // The style is replaced while the query runs.
      fixture.target.isCurrent = false
      fixture.target.gate!!.complete(Unit)
      assertTrue(delivery.await().consumed)
      assertTrue(!path.isValid())
      assertEquals(0, calls)
    }
  }

  @Test
  fun unhandled_click_can_consume_without_any_layer_subscribers() = runTest {
    Fixture().use { fixture ->
      fixture.dispatcher.capture(TapFamily.DoubleTap)!!.deliver(fixture.event)
      var unhandled = 0
      fixture.configure(
        MapInteractions {
          callbacks {
            click {
              onUnhandled {
                unhandled++
                ClickResult.Consume
              }
            }
          }
        },
      )
      assertTrue(fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event).consumed)
      assertEquals(1, unhandled)
    }
  }

  @Test
  fun unhandled_callback_reads_replacement_body_after_layer_removes_itself() = runTest {
    Fixture().use { fixture ->
      val calls = mutableListOf<String>()
      fixture.configure(
        MapInteractions {
          callbacks { click { onUnhandled { error("old unhandled") } } }
        },
      )
      fixture.revision.value =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              calls += "layer"
              fixture.revision.value = StyleSnapshot(emptyList(), emptyList(), emptyList())
              fixture.configure(
                MapInteractions {
                  callbacks {
                    click {
                      onUnhandled {
                        calls += "current unhandled"
                        ClickResult.Pass
                      }
                    }
                  }
                },
              )
              ClickResult.Pass
            },
          ),
          emptyList(),
        )
      val path = checkNotNull(fixture.dispatcher.capture(TapFamily.Tap))
      assertEquals(ClickResult.Pass, path.deliver(fixture.event))
      assertEquals(listOf("layer", "current unhandled"), calls)
    }
  }

  @Test
  fun one_query_covers_every_layer_and_handlers_read_the_click() = runTest {
    Fixture().use { fixture ->
      val offsets = mutableListOf<DpOffset>()
      val back =
        fixture.node("back") {
          offsets += screenOffset
          ClickResult.Pass
        }
      val front =
        fixture
          .node("front") {
            offsets += screenOffset
            ClickResult.Pass
          }
          .copy(hitPadding = 5.dp)
      fixture.revision.value = StyleSnapshot(emptyList(), listOf(back, front), emptyList())

      fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event)

      assertEquals(
        listOf(mapOf("front" to 5.dp, "back" to 0.dp)),
        fixture.target.layerQueries,
      )
      assertEquals(listOf(fixture.event.screenOffset, fixture.event.screenOffset), offsets)
    }
  }

  private class Fixture : AutoCloseable {
    val target = FakeClickTarget()
    var presented = true
    val gestures = mutableStateOf(MapInteractions.Standard)

    fun configure(options: MapInteractions) {
      gestures.value = options
    }

    val revision = mutableStateOf<StyleSnapshot?>(null)
    val dispatcher =
      FeatureClickDispatcher(
        { target.takeIf { presented } },
        mutableStateOf<State<StyleSnapshot?>>(revision),
        gestures,
      )
    val sample =
      GesturePointerSample(
        10,
        DpOffset(10.dp, 20.dp),
        Position(0.0, 0.0),
        emptySet(),
        emptySet(),
        emptySet(),
      )
    val event = ClickEvent(sample)

    fun node(id: String, handler: FeaturesClickHandler) =
      StyleSnapshot.Layer(layer(id).definition(), Anchor.Top, handler, null, registration = Any())

    override fun close() = Unit
  }

  /**
   * A map whose loaded style has the layers "back" and "front", bottom to top, with one feature
   * under each layer at (10, 20) unless [featureOffsets] moves it.
   */
  private class FakeClickTarget : MapClickTarget {
    override var isCurrent = true
    var layers = listOf("back", "front")
    var layerOrderGate: CompletableDeferred<Unit>? = null
    val featureOffsets = mutableMapOf<String, DpOffset>()
    val entered = CompletableDeferred<Unit>()
    var gate: CompletableDeferred<Unit>? = null
    val layerQueries = mutableListOf<Map<String, Dp>>()

    override suspend fun layerOrder(): List<String> {
      layerOrderGate?.await()
      return layers
    }

    override suspend fun queryRenderedFeaturesByLayer(
      offset: DpOffset,
      hitPadding: Map<String, Dp>,
    ): Map<String, List<Feature<Geometry, JsonObject?>>> {
      layerQueries += hitPadding
      entered.complete(Unit)
      gate?.await()
      return hitPadding.mapValues { (id, padding) ->
        val point = featureOffsets[id] ?: DpOffset(10.dp, 20.dp)
        val hit =
          point.x in (offset.x - padding)..(offset.x + padding) &&
            point.y in (offset.y - padding)..(offset.y + padding)
        if (hit)
          listOf(Feature(Point(Position(0.0, 0.0)), JsonObject(mapOf("id" to JsonPrimitive(id)))))
        else emptyList()
      }
    }
  }

  companion object {
    private fun layer(id: String) =
      TestLayer(id, JsonObject(mapOf("type" to JsonPrimitive("circle"))))
  }
}
