package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.map.FakeImageBitmap
import org.maplibre.compose.map.internal.runPlainComposeUiTest
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.Source
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.internal.BaseStyleContext
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.rememberStyleComposition

@OptIn(ExperimentalTestApi::class)
class GenericLayerCompositionTest {
  @Test
  fun state_reads_in_the_properties_block_trigger_updates() = runPlainComposeUiTest {
    var opacity by mutableStateOf(0.5f)
    lateinit var revision: State<StyleSnapshot?>
    setContent {
      revision =
        rememberStyleComposition(
          maybeStyle = Style,
          baseStyle = { it },
          content = { Layer("plugin", "plugin") { paint("plugin-opacity", const(opacity)) } },
        )
    }
    waitForIdle()
    runOnIdle { opacity = 0.25f }
    waitForIdle()
    assertEquals(JsonPrimitive(0.25f), revision.value?.paint("plugin")?.get("plugin-opacity"))
  }

  @Test
  fun json_properties_pass_through_to_the_layer_definition() = runPlainComposeUiTest {
    val original =
      Json.parseToJsonElement(
          """{"type":"plugin-mesh","metadata":{"custom":true},"custom":null,"paint":{"mesh-opacity":0.5,"mesh-opacity-transition":{"duration":400,"delay":20}},"minzoom":4}""",
        )
        .jsonObject
    var json by mutableStateOf(original)
    var visible by mutableStateOf(true)
    lateinit var revision: State<StyleSnapshot?>
    setContent {
      revision =
        rememberStyleComposition(
          maybeStyle = Style,
          baseStyle = { it },
          content = {
            if (visible) {
              Layer("mesh", "plugin-mesh") {
                root("metadata", json.getValue("metadata"))
                root("custom", json.getValue("custom"))
                json["minzoom"]?.let { root("minzoom", it) }
                (json["paint"] as? JsonObject)?.forEach { (name, value) -> paint(name, value) }
              }
            }
          },
        )
    }
    waitForIdle()
    assertEquals(
      JsonObject(original + ("id" to JsonPrimitive("mesh"))),
      revision.value?.layer("mesh"),
    )
    runOnIdle { json = JsonObject(original - "paint" - "minzoom") }
    waitForIdle()
    assertEquals(
      JsonObject(original - "paint" - "minzoom" + ("id" to JsonPrimitive("mesh"))),
      revision.value?.layer("mesh"),
    )
    runOnIdle { json = JsonObject(json + ("metadata" to JsonObject(emptyMap()))) }
    waitForIdle()
    assertEquals(JsonObject(emptyMap()), revision.value?.layer("mesh")?.get("metadata"))
    runOnIdle { visible = false }
    waitForIdle()
    assertEquals(emptyList(), revision.value?.layers)
  }

  @Test
  fun a_typed_plugin_wrapper_owns_sources_and_removes_conditional_properties() =
    runPlainComposeUiTest {
      var opacity by mutableStateOf<Expression<FloatValue>?>(const(0.5f))
      var shown by mutableStateOf(true)
      lateinit var revision: State<StyleSnapshot?>
      setContent {
        revision =
          rememberStyleComposition(
            maybeStyle = Style,
            baseStyle = { it },
            content = {
              if (shown) {
                val source =
                  rememberGeoJsonSource(
                    GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""),
                  )
                PluginLayer("plugin", source, opacity)
              }
            },
          )
      }
      // The image is prepared on Dispatchers.Default, which waitForIdle does not wait for.
      waitUntil(timeoutMillis = 5_000) { revision.value?.images?.size == 1 }
      assertEquals(1, revision.value?.sources?.size)
      assertEquals(JsonPrimitive(0.5f), revision.value?.paint("plugin")?.get("plugin-opacity"))
      runOnIdle { opacity = null }
      waitForIdle()
      assertEquals(null, revision.value?.paint("plugin")?.get("plugin-opacity"))
      runOnIdle { shown = false }
      waitForIdle()
      assertTrue(revision.value?.sources.orEmpty().isEmpty())
      assertTrue(revision.value?.images.orEmpty().isEmpty())
      assertTrue(revision.value?.layers.orEmpty().isEmpty())
    }

  private companion object {
    /** A loaded style with no base layers or sources. */
    val Style = BaseStyleContext()

    /** The layer object that the revision declares for [id]. */
    fun StyleSnapshot.layer(id: String): JsonObject? =
      layers.firstOrNull { it.definition.id == id }?.definition?.value

    /** The paint properties that the revision declares for the layer [id]. */
    fun StyleSnapshot.paint(id: String): JsonObject? = layer(id)?.get("paint") as? JsonObject
  }
}

private val pluginBitmap = FakeImageBitmap(2, 2)

// Uses only public layer APIs, as a separately published plugin would.
@Composable
private fun PluginLayer(id: String, source: Source, opacity: Expression<FloatValue>?) {
  Layer(id, "plugin", source) {
    if (opacity != null) paint("plugin-opacity", opacity)
    layout("plugin-image", image(pluginBitmap))
  }
}
