package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.style.internal.ClearedTransition
import org.maplibre.compose.style.internal.LayerPropertyWrite
import org.maplibre.compose.style.internal.layerPropertyWrites

class LayerPropertyWritesTest {
  @Test
  fun only_changed_properties_are_written() {
    val previous = background(color = "red", opacity = 0.5)
    val next = background(color = "green", opacity = 0.5)

    assertEquals(
      listOf(LayerPropertyWrite("a", "background-color", JsonPrimitive("green"))),
      layerPropertyWrites("a", previous, next),
    )
    assertEquals(emptyList(), layerPropertyWrites("a", next, next))
  }

  @Test
  fun a_transition_writes_before_the_value_it_times() {
    val previous = background(color = "red")
    val next = background(color = "green", transition = timing(300))

    assertEquals(
      listOf("background-color-transition", "background-color"),
      layerPropertyWrites("a", previous, next).map { it.name },
    )
  }

  @Test
  fun layout_paint_and_root_properties_are_written_in_that_order() {
    val previous = background(color = "red")
    val next =
      JsonObject(
        background(color = "green") +
          mapOf(
            "layout" to buildJsonObject { put("visibility", "none") },
            "filter" to JsonPrimitive(false),
          ),
      )

    assertEquals(
      listOf("visibility", "background-color", "filter"),
      layerPropertyWrites("a", previous, next).map { it.name },
    )
  }

  @Test
  fun a_removed_property_writes_the_value_that_clears_it() {
    val previous =
      JsonObject(
        background(color = "red", opacity = 0.5, transition = timing(300)) +
          mapOf(
            "minzoom" to JsonPrimitive(4),
            "maxzoom" to JsonPrimitive(12),
            "filter" to JsonPrimitive(true),
          ),
      )
    val next = background(color = "red")

    assertEquals(
      mapOf(
        "background-color-transition" to ClearedTransition,
        "background-opacity" to JsonNull,
        "minzoom" to JsonPrimitive(0),
        "maxzoom" to JsonPrimitive(24),
        "filter" to JsonNull,
      ),
      layerPropertyWrites("a", previous, next).associate { it.name to it.value },
    )
  }

  @Test
  fun clearing_rules_stay_local_to_layout_paint_and_root_sections() {
    val previous = buildJsonObject {
      put("id", "a")
      put("type", "background")
      putJsonObject("layout") {
        put("minzoom", 4)
        put("maxzoom", 12)
        put("custom-transition", timing(100))
      }
      putJsonObject("paint") {
        put("minzoom", 4)
        put("maxzoom", 12)
        put("background-color-transition", timing(200))
      }
    }
    val next = buildJsonObject {
      put("id", "a")
      put("type", "background")
    }

    assertEquals(
      listOf(
        LayerPropertyWrite("a", "custom-transition", JsonNull),
        LayerPropertyWrite("a", "minzoom", JsonNull),
        LayerPropertyWrite("a", "maxzoom", JsonNull),
        LayerPropertyWrite("a", "background-color-transition", ClearedTransition),
        LayerPropertyWrite("a", "minzoom", JsonNull),
        LayerPropertyWrite("a", "maxzoom", JsonNull),
      ),
      layerPropertyWrites("a", previous, next),
    )
  }

  private fun timing(durationMs: Int) = buildJsonObject {
    put("duration", durationMs)
    put("delay", 0)
  }

  private fun background(
    color: String,
    opacity: Double? = null,
    transition: JsonObject? = null,
  ): JsonObject = buildJsonObject {
    put("id", "a")
    put("type", "background")
    putJsonObject("paint") {
      put("background-color", color)
      opacity?.let { put("background-opacity", it) }
      transition?.let { put("background-color-transition", it) }
    }
  }
}
