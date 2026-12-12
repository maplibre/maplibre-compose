@file:OptIn(DelicateMaplibreComposeApi::class, ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.maplibre.compose.DelicateMaplibreComposeApi
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.withMapHandle

internal suspend fun MapFixture.readLayerIds(): List<String> =
  state.withMapHandle { map.listStyleLayers() }.await().map { it.id }

internal suspend fun MapFixture.readSourceIds(): List<String> =
  Json.parseToJsonElement(state.withMapHandle { map.listStyleSources() }.await())
    .jsonObject
    .keys
    .toList()

internal suspend fun MapFixture.readLayerProperty(
  layerId: String,
  name: String,
): JsonElement? =
  when (name) {
    "minzoom",
    "maxzoom" -> {
      val layer =
        state.withMapHandle { map.listStyleLayers() }.await().firstOrNull { it.id == layerId }
      (if (name == "minzoom") layer?.minZoom else layer?.maxZoom)
        ?.takeIf(Double::isFinite)
        ?.let(::JsonPrimitive)
    }
    else ->
      state
        .withMapHandle { map.getStyleLayerProperty(layerId, name) }
        .await()
        ?.let { Json.parseToJsonElement(it) }
  }

internal suspend fun MapFixture.readGlobalState(): JsonObject? =
  Json.parseToJsonElement(state.withMapHandle { map.getGlobalState() }.await()).jsonObject
