package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.FeatureClickHandler
import org.maplibre.compose.interaction.FeatureInteractionsBuilder
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.map.internal.FeatureQuery
import org.maplibre.compose.style.internal.StyleSnapshot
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
              val handler = FeatureClickHandler {
                delivered += id
                fixture.revision = StyleSnapshot.Empty
                ClickResult.Pass
              }
              fixture.nodeWith(id) {
                onClick(handler = handler)
                onDoubleClick(handler)
                onLongClick(handler)
              }
            }
          fixture.revision = StyleSnapshot(emptyList(), nodes, emptyList())
          val path = checkNotNull(fixture.dispatcher.capture(family))
          // The engine moves "back" to the top before the click is delivered.
          fixture.target.layers = listOf("front", "back")
          val _ = path.deliver(fixture.event)
          assertEquals(listOf("back"), delivered, family.name)
        }
      }
    }

  @Test
  fun a_tap_waits_for_the_layer_order() = runTest {
    for (mapRow in listOf(false, true)) Fixture().use { fixture ->
      // The style has loaded, but the read that publishes its layer order has not finished.
      fixture.target.layerOrderGate = CompletableDeferred()
      var handled = 0
      var unhandled = 0
      fixture.revision =
        if (mapRow) StyleSnapshot.Empty
        else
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
          if (mapRow) {
            // A map row alone also waits, since only the published handles say which layers
            // exist.
            features {
              layers("front") {
                onClick {
                  handled++
                  ClickResult.Consume
                }
              }
            }
          }
          onUnhandledClick {
            unhandled++
            ClickResult.Pass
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
      fixture.revision =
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
          onUnhandledClick {
            unhandled++
            ClickResult.Pass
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

  @Test
  fun a_tap_is_an_instant_click_when_a_second_tap_could_do_nothing() = runTest {
    Fixture().use { fixture ->
      val touch = fixture.eventWith(setOf(PointerType.Touch))
      val mouse = fixture.eventWith(setOf(PointerType.Mouse))
      assertNull(fixture.dispatcher.confirmInstantClick(touch), "a second tap zooms")

      fixture.gestureOptions = GestureOptions { doubleTap { enabled = false } }
      assertNull(fixture.dispatcher.confirmInstantClick(touch), "a second touch quick zooms")
      assertNotNull(fixture.dispatcher.confirmInstantClick(mouse), "a mouse does not quick zoom")

      fixture.gestureOptions = GestureOptions.None
      assertNotNull(fixture.dispatcher.confirmInstantClick(touch), "no gesture zooms")

      fixture.configure(MapInteractions { onUnhandledDoubleClick { ClickResult.Pass } })
      assertNull(fixture.dispatcher.confirmInstantClick(touch), "a second tap is a double click")

      fixture.configure(MapInteractions.None)
      val layer = fixture.nodeWith("front") { onDoubleClick { ClickResult.Pass } }
      fixture.revision = StyleSnapshot(emptyList(), listOf(layer), emptyList())
      assertNull(fixture.dispatcher.confirmInstantClick(touch), "a layer takes double clicks")
      fixture.target.featureOffsets["front"] = DpOffset(100.dp, 100.dp)
      assertNotNull(
        fixture.dispatcher.confirmInstantClick(touch),
        "the layer has no feature at the tap",
      )
    }
  }

  @Test
  fun the_front_row_with_hits_decides_whether_a_tap_is_an_instant_click() = runTest {
    Fixture().use { fixture ->
      val click = FeatureClickHandler { ClickResult.Consume }
      val instant: FeatureInteractionsBuilder.() -> Unit = { onClick(handler = click) }
      val deferred: FeatureInteractionsBuilder.() -> Unit = {
        onClick(secondTapGestures = true, handler = click)
      }

      suspend fun isInstant(
        front: FeatureInteractionsBuilder.() -> Unit,
        back: FeatureInteractionsBuilder.() -> Unit,
      ): Boolean {
        val layers = listOf(fixture.nodeWith("back", back), fixture.nodeWith("front", front))
        fixture.revision = StyleSnapshot(emptyList(), layers, emptyList())
        return fixture.dispatcher.confirmInstantClick(fixture.event) != null
      }

      assertTrue(isInstant(front = instant, back = deferred))
      assertFalse(isInstant(front = deferred, back = instant))
      val withDoubleClick: FeatureInteractionsBuilder.() -> Unit = {
        onClick(handler = click)
        onDoubleClick(click)
      }
      assertFalse(isInstant(front = withDoubleClick, back = instant), "the row takes double clicks")
      assertFalse(isInstant(front = { onDoubleClick(click) }, back = instant), "only double clicks")
      assertFalse(isInstant(front = instant, back = withDoubleClick), "a row behind takes them")
      fixture.configure(MapInteractions { onDoubleClick { ClickResult.Pass } })
      assertFalse(isInstant(front = instant, back = deferred), "the map takes double clicks")
      fixture.configure(MapInteractions.None)

      // The front layer has no feature at the tap, so the back row is the front row with hits.
      fixture.target.featureOffsets["front"] = DpOffset(100.dp, 100.dp)
      assertTrue(isInstant(front = deferred, back = instant))
      assertFalse(isInstant(front = instant, back = deferred))
      fixture.target.featureOffsets["back"] = DpOffset(100.dp, 100.dp)
      assertFalse(isInstant(front = instant, back = instant), "the tap hits no feature")
    }
  }

  @Test
  fun instant_click_delivery_reuses_the_confirmation_feature_query() = runTest {
    Fixture().use { fixture ->
      val order = mutableListOf<String>()
      val layers =
        listOf(
          fixture.nodeWith("back") {
            onClick {
              order += "back"
              ClickResult.Pass
            }
          },
          fixture.nodeWith("front") {
            onClick {
              order += "front"
              ClickResult.Pass
            }
          },
        )
      fixture.revision = StyleSnapshot(emptyList(), layers, emptyList())
      fixture.configure(
        MapInteractions {
          onUnhandledClick {
            order += "unhandled"
            ClickResult.Consume
          }
        },
      )

      val path = assertNotNull(fixture.dispatcher.confirmInstantClick(fixture.event))
      assertEquals(1, fixture.target.layerQueries.size)
      assertTrue(path.deliver(fixture.event).consumed)
      assertEquals(1, fixture.target.layerQueries.size)
      assertEquals(listOf("front", "back", "unhandled"), order)
    }
  }

  @Test
  fun instant_click_defers_when_rows_change_during_confirmation_query() = runTest {
    // Shrinking a layer's hitPadding during the confirmation query defers to the recognizer.
    Fixture().use { fixture ->
      fixture.target.featureOffsets["front"] = DpOffset(18.dp, 20.dp)
      val front =
        fixture.nodeWith("front") {
          hitPadding = 12.dp
          onClick { ClickResult.Consume }
        }
      fixture.revision = StyleSnapshot(emptyList(), listOf(front), emptyList())
      fixture.target.gate = CompletableDeferred()
      val confirm = async { fixture.dispatcher.confirmInstantClick(fixture.event) }
      fixture.target.entered.await()

      fixture.revision =
        StyleSnapshot(
          emptyList(),
          listOf(
            front.copy(
              interactions =
                featureInteractions {
                  hitPadding = 0.dp
                  onClick { ClickResult.Consume }
                },
            ),
          ),
          emptyList(),
        )
      fixture.target.gate!!.complete(Unit)
      assertNull(confirm.await())
    }

    // Adding a row during the confirmation query defers to the recognizer.
    Fixture().use { fixture ->
      fixture.revision =
        StyleSnapshot(emptyList(), listOf(fixture.node("front") { ClickResult.Pass }), emptyList())
      fixture.target.gate = CompletableDeferred()
      val confirm = async { fixture.dispatcher.confirmInstantClick(fixture.event) }
      fixture.target.entered.await()

      fixture.configure(
        MapInteractions {
          features { layers("back") { onDoubleClick { ClickResult.Consume } } }
        },
      )
      fixture.target.gate!!.complete(Unit)
      assertNull(confirm.await())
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
        fixture.node("back") { event ->
          assertEquals(JsonPrimitive("back"), event.hits.single().feature.properties?.get("id"))
          order += "back"
          ClickResult.Pass
        }
      val front =
        fixture.nodeWith("front") {
          hitPadding = 5.dp
          onClick { event ->
            assertEquals(JsonPrimitive("front"), event.hits.single().feature.properties?.get("id"))
            order += "front"
            ClickResult.Pass
          }
        }
      fixture.revision = StyleSnapshot(emptyList(), listOf(front, back), emptyList())
      fixture.configure(
        MapInteractions {
          onUnhandledClick {
            order += "unhandled"
            ClickResult.Pass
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
      fixture.revision = StyleSnapshot(emptyList(), listOf(back, front), emptyList())
      fixture.target.gate = CompletableDeferred()
      val path = fixture.dispatcher.capture(TapFamily.Tap)!!
      val delivery = async { path.deliver(fixture.event) }
      fixture.target.entered.await()
      fixture.revision =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("back") {
              order += "new back"
              ClickResult.Pass
            },
            front.copy(
              interactions =
                featureInteractions {
                  onClick {
                    order += "latest front"
                    ClickResult.Pass
                  }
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
      fixture.revision =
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
      val _ = fixture.dispatcher.capture(TapFamily.DoubleTap)!!.deliver(fixture.event)
      var unhandled = 0
      fixture.configure(
        MapInteractions {
          onUnhandledClick {
            unhandled++
            ClickResult.Consume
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
      fixture.configure(MapInteractions { onUnhandledClick { error("old unhandled") } })
      fixture.revision =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              calls += "layer"
              fixture.revision = StyleSnapshot(emptyList(), emptyList(), emptyList())
              fixture.configure(
                MapInteractions {
                  onUnhandledClick {
                    calls += "current unhandled"
                    ClickResult.Pass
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
        fixture.node("back") { event ->
          offsets += event.screenOffset
          ClickResult.Pass
        }
      val front =
        fixture.nodeWith("front") {
          hitPadding = 5.dp
          onClick { event ->
            offsets += event.screenOffset
            ClickResult.Pass
          }
        }
      fixture.revision = StyleSnapshot(emptyList(), listOf(back, front), emptyList())

      val _ = fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event)

      assertEquals(
        listOf(setOf(FeatureQuery("front", 5.dp), FeatureQuery("back", 0.dp))),
        fixture.target.layerQueries,
      )
      assertEquals(listOf(fixture.event.screenOffset, fixture.event.screenOffset), offsets)
    }
  }

  @Test
  fun map_rows_pool_base_layers_and_run_before_the_layers_own_row() = runTest {
    Fixture().use { fixture ->
      val calls = mutableListOf<String>()
      fixture.revision =
        StyleSnapshot(
          emptyList(),
          listOf(
            fixture.node("front") {
              calls += "layer"
              ClickResult.Pass
            },
          ),
          emptyList(),
        )
      fixture.configure(
        MapInteractions {
          features {
            layers("back") {
              onClick {
                calls += "back"
                ClickResult.Pass
              }
            }
            layers("back", "front", "missing") {
              onClick { event ->
                assertEquals(listOf("front", "back"), event.hits.map { it.layerId })
                assertEquals(
                  listOf(JsonPrimitive("front"), JsonPrimitive("back")),
                  event.hits.map { it.feature.properties?.get("id") },
                )
                calls += "group"
                ClickResult.Pass
              }
            }
            layers("front") {
              onClick {
                calls += "front"
                ClickResult.Pass
              }
            }
          }
          onUnhandledClick {
            calls += "unhandled"
            ClickResult.Pass
          }
        },
      )
      val _ = fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event)
      assertEquals(listOf("group", "front", "layer", "back", "unhandled"), calls)
      assertEquals(
        listOf(setOf(FeatureQuery("front", 0.dp), FeatureQuery("back", 0.dp))),
        fixture.target.layerQueries,
      )
    }
  }

  @Test
  fun expanding_search_selects_a_lower_layer_before_a_farther_front_layer() = runTest {
    Fixture().use { fixture ->
      fixture.target.featureOffsets["front"] = DpOffset(12.dp, 20.dp)
      val selected = mutableListOf<String>()
      fixture.configure(
        MapInteractions {
          features {
            for (padding in listOf(0.dp, 8.dp, 16.dp)) {
              layers("front", "back") {
                hitPadding = padding
                onClick { event ->
                  selected += event.hits.first().layerId
                  ClickResult.Consume
                }
              }
            }
          }
        },
      )
      assertTrue(fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event).consumed)
      assertEquals(listOf("back"), selected)
      assertEquals(
        setOf(0.dp, 8.dp, 16.dp),
        fixture.target.layerQueries.single().map { it.hitPadding }.toSet(),
      )
    }
  }

  @Test
  fun rows_keep_their_topmost_layer_priority_when_only_a_lower_layer_has_hits() = runTest {
    Fixture(listOf("back", "middle", "front")).use { fixture ->
      fixture.target.featureOffsets["front"] = DpOffset.Zero
      var selected = ""
      fixture.configure(
        MapInteractions {
          features {
            layers("middle") { onClick { error("the grouped row should consume first") } }
            layers("back", "front") {
              onClick { event ->
                assertEquals(listOf("back"), event.hits.map { it.layerId })
                selected = "group"
                ClickResult.Consume
              }
            }
          }
        },
      )
      val _ = fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event)
      assertEquals("group", selected)
    }
  }

  @Test
  fun suspended_map_query_uses_latest_rows_skips_removed_rows_and_ignores_new_rows() = runTest {
    Fixture().use { fixture ->
      fixture.configure(
        MapInteractions {
          features {
            layers("front") { onClick { error("old callback") } }
            layers("back") { onClick { error("removed row") } }
          }
        },
      )
      fixture.target.gate = CompletableDeferred()
      val delivery = async { fixture.dispatcher.capture(TapFamily.Tap)!!.deliver(fixture.event) }
      fixture.target.entered.await()
      var calls = 0
      fixture.configure(
        MapInteractions {
          features {
            layers("missing") { onClick { error("new row") } }
            layers("front") {
              onClick {
                calls++
                ClickResult.Pass
              }
            }
            layers("back") {
              hitPadding = 4.dp
              onClick { error("a different query") }
            }
          }
        },
      )
      fixture.target.gate!!.complete(Unit)
      delivery.await()
      assertEquals(1, calls)
    }
  }

  @Test
  fun every_click_family_skips_rows_without_hits_and_can_consume_unhandled() = runTest {
    Fixture().use { fixture ->
      var emptyCalls = 0
      val handler = FeatureClickHandler {
        emptyCalls++
        ClickResult.Pass
      }
      fixture.configure(
        MapInteractions {
          features {
            layers("missing") {
              onClick(handler = handler)
              onDoubleClick(handler)
              onLongClick(handler)
            }
          }
          onUnhandledClick { ClickResult.Consume }
          onUnhandledDoubleClick { ClickResult.Consume }
          onUnhandledLongClick { ClickResult.Consume }
        },
      )
      for (family in
        listOf(TapFamily.Tap, TapFamily.DoubleTap, TapFamily.LongPress, TapFamily.SecondaryClick)) {
        assertTrue(
          fixture.dispatcher.capture(family)!!.deliver(fixture.event).consumed,
          family.name,
        )
      }
      assertEquals(0, emptyCalls)
      assertTrue(fixture.target.layerQueries.isEmpty())
    }
  }

  @Test
  fun event_rows_and_unhandled_run_in_order_for_every_click_family() = runTest {
    for (family in
      listOf(TapFamily.Tap, TapFamily.DoubleTap, TapFamily.LongPress, TapFamily.SecondaryClick)) {
      Fixture().use { fixture ->
        val calls = mutableListOf<String>()
        val done = CompletableDeferred<Unit>()
        val eventHandler = ClickHandler {
          calls += "event"
          ClickResult.Pass
        }
        val unhandled = ClickHandler {
          calls += "unhandled"
          done.complete(Unit)
          ClickResult.Pass
        }
        val rowHandler = FeatureClickHandler {
          calls += "row"
          ClickResult.Pass
        }
        val layerHandler = FeatureClickHandler {
          calls += "layer"
          ClickResult.Pass
        }
        fixture.revision =
          StyleSnapshot(
            emptyList(),
            listOf(
              fixture.nodeWith("front") {
                onClick(handler = layerHandler)
                onDoubleClick(layerHandler)
                onLongClick(layerHandler)
              },
            ),
            emptyList(),
          )
        fixture.configure(
          MapInteractions {
            onClick(eventHandler)
            onUnhandledClick(unhandled)
            onDoubleClick(eventHandler)
            onUnhandledDoubleClick(unhandled)
            onLongClick(eventHandler)
            onUnhandledLongClick(unhandled)
            features {
              layers("front") {
                onClick(handler = rowHandler)
                onDoubleClick(rowHandler)
                onLongClick(rowHandler)
              }
            }
          },
        )
        val taps =
          TapDispatcher(backgroundScope, fixture.dispatcher::capture) {
            fixture.gestures.callbacks
          }
        taps.dispatch(family, fixture.event)
        done.await()
        assertEquals(listOf("event", "row", "layer", "unhandled"), calls, family.name)
      }
    }
  }

  private class Fixture(layerIds: List<String> = listOf("back", "front")) : AutoCloseable {
    val target = FakeClickTarget(layerIds)
    var presented = true
    var gestures = MapInteractions.None
    var gestureOptions = GestureOptions.Standard

    fun configure(options: MapInteractions) {
      gestures = options
    }

    var revision: StyleSnapshot? = null
    val dispatcher =
      FeatureClickDispatcher(
        { target.takeIf { presented } },
        { revision },
        { gestures },
        { gestureOptions },
      )
    val event = eventWith(emptySet())

    fun eventWith(pointerTypes: Set<PointerType>) =
      ClickEvent(10, DpOffset(10.dp, 20.dp), Position(0.0, 0.0), pointerTypes)

    fun node(id: String, handler: FeatureClickHandler) = nodeWith(id) { onClick(handler = handler) }

    fun nodeWith(id: String, block: FeatureInteractionsBuilder.() -> Unit) =
      StyleSnapshot.Layer(
        layer(id).definition(),
        Anchor.Top,
        featureInteractions(block),
        registration = Any(),
      )

    override fun close() = Unit
  }

  /**
   * A map whose loaded style has [layers], bottom to top, with one feature under each layer at
   * (10, 20) unless [featureOffsets] moves it.
   */
  private class FakeClickTarget(var layers: List<String>) : MapClickTarget {
    override var isCurrent = true
    var layerOrderGate: CompletableDeferred<Unit>? = null
    val featureOffsets = mutableMapOf<String, DpOffset>()
    val entered = CompletableDeferred<Unit>()
    var gate: CompletableDeferred<Unit>? = null
    val layerQueries = mutableListOf<Set<FeatureQuery>>()

    override suspend fun layerOrder(): List<String> {
      layerOrderGate?.await()
      return layers
    }

    override suspend fun queryRenderedFeaturesByLayer(
      offset: DpOffset,
      queries: Set<FeatureQuery>,
    ): Map<FeatureQuery, List<Feature<Geometry, JsonObject?>>> {
      layerQueries += queries
      entered.complete(Unit)
      gate?.await()
      return queries.associateWith { (id, padding) ->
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

    private fun featureInteractions(block: FeatureInteractionsBuilder.() -> Unit) =
      FeatureInteractionsBuilder().apply(block).build()
  }
}
