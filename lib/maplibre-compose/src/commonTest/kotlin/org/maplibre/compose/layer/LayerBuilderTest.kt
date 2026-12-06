package org.maplibre.compose.layer

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.LayerBlend
import org.maplibre.compose.expression.value.SymbolOverlap
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.Terrain
import org.maplibre.compose.style.TransitionOptions

class LayerBuilderTest {
  @Test
  fun fill_layer_builder_cascades_outline_color_and_transition() {
    val t = TransitionOptions(duration = 500.milliseconds)
    val inherited =
      FillLayerBuilder().apply {
        color = const(Color.Red)
        colorTransition = t
      }
    assertEquals(const(Color.Red), inherited.outlineColor)
    assertEquals(t, inherited.outlineColorTransition)

    val clearedTransition =
      FillLayerBuilder().apply {
        color = const(Color.Red)
        colorTransition = t
        outlineColor = const(Color.Blue)
        outlineColorTransition = null
      }
    assertEquals(const(Color.Blue), clearedTransition.outlineColor)
    assertNull(clearedTransition.outlineColorTransition)
  }

  @Test
  fun generated_layer_builders_expose_blend_modes_rounded_corners_and_typed_enums() {
    val fill =
      FillLayerBuilder().apply {
        layerBlend = const(LayerBlend.Multiply)
        roundedCornerDistance = const(4f)
      }
    assertEquals(const(LayerBlend.Multiply), fill.layerBlend)
    assertEquals(const(4f), fill.roundedCornerDistance)

    val line = LineLayerBuilder().apply { layerBlend = const(LayerBlend.Screen) }
    assertEquals(const(LayerBlend.Screen), line.layerBlend)

    val raster = RasterLayerBuilder().apply { layerBlend = const(LayerBlend.SoftLight) }
    assertEquals(const(LayerBlend.SoftLight), raster.layerBlend)

    val symbol = SymbolLayerBuilder().apply { iconOverlap = const(SymbolOverlap.Cooperative) }
    assertEquals(const(SymbolOverlap.Cooperative), symbol.iconOverlap)

    val hillshade =
      HillshadeLayerBuilder().apply {
        shadowColor = const(listOf(Color.Black, Color.DarkGray))
        highlightColor = const(listOf(Color.White, Color.LightGray))
      }
    assertEquals(const(335f), hillshade.illuminationDirection)
    assertEquals(const(listOf(Color.Black, Color.DarkGray)), hillshade.shadowColor)
  }

  @Test
  fun location_puck_builder_cascades_transitions() {
    val loc = TransitionOptions(duration = 300.milliseconds)
    val bear = TransitionOptions(duration = 150.milliseconds)

    val inherited = LocationPuckLayerBuilder().apply { locationTransition = loc }
    assertEquals(loc, inherited.bearingTransition)
    assertEquals(loc, inherited.accuracyRadiusTransition)
    assertEquals(loc, inherited.bearingAccuracyTransition)

    val partial =
      LocationPuckLayerBuilder().apply {
        locationTransition = loc
        bearingTransition = bear
      }
    assertEquals(bear, partial.bearingTransition)
    assertEquals(loc, partial.accuracyRadiusTransition)
    assertEquals(bear, partial.bearingAccuracyTransition)
  }

  @Test
  fun light_sky_terrain_and_style_options_builders_preserve_standard_none_and_from_values() {
    val baseLight = Light {
      color = const(Color.Red)
      intensity = const(0.25f)
    }
    val derivedLight = Light(from = baseLight) { intensity = null }
    assertEquals(const(Color.Red), derivedLight.color)
    assertNull(derivedLight.intensity)
    assertEquals(Light.Standard.anchor, derivedLight.anchor)

    val baseSky = Sky {
      skyColor = null
      atmosphereBlend = const(0.4f)
    }
    val derivedSky = Sky(from = baseSky) { fogColor = const(Color.Black) }
    assertNull(derivedSky.skyColor)
    assertEquals(const(0.4f), derivedSky.atmosphereBlend)
    assertEquals(const(Color.Black), derivedSky.fogColor)
    assertEquals(Sky.None, Sky.None)
    assertEquals(Sky.Standard.skyColor, Sky(from = Sky.None) {}.skyColor)

    val defaultTerrain = Terrain("dem")
    assertEquals("dem", defaultTerrain.sourceId)
    assertEquals(1f, defaultTerrain.exaggeration)
    val tallTerrain = Terrain("dem") { exaggeration = 2.5f }
    assertEquals(2.5f, tallTerrain.exaggeration)
    assertNull(Terrain.None.sourceId)
    assertFailsWith<IllegalArgumentException> { Terrain("") }
    assertFailsWith<IllegalArgumentException> { Terrain("dem") { exaggeration = -0.1f } }
    assertFailsWith<IllegalArgumentException> { Terrain("dem") { exaggeration = Float.NaN } }

    val options = StyleOptions {
      light = derivedLight
      sky = Sky.None
      terrain = Terrain.None
      globalState = mapOf("theme" to JsonPrimitive("dark"))
    }
    assertEquals(derivedLight, options.light)
    assertEquals(Sky.None, options.sky)
    assertEquals(Terrain.None, options.terrain)
    assertEquals(mapOf("theme" to JsonPrimitive("dark")), options.globalState)
    assertFailsWith<IllegalArgumentException> {
      StyleOptions { globalState = mapOf("maplibre-compose:reserved" to JsonPrimitive(1)) }
    }
  }
}
