package org.maplibre.compose.layer

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.Sky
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
  fun light_and_sky_builders_preserve_standard_and_from_values() {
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
  }
}
