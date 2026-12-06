package org.maplibre.compose.style

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.compose.style.internal.toBaseStyleContext
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.composeStyle
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest

class StyleTerrainAndRootCompositionTest {
  @Test
  fun terrain_writes_reads_back_and_clears(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(DemStyle)
      val terrain = fixture.state.style.terrain
      assertNull(terrain.getProperty("source"))

      terrain.set(sourceId = "dem") { exaggeration = 1.75f }
      assertEquals(JsonPrimitive("dem"), terrain.getProperty("source"))
      assertEquals(
        1.75,
        assertNotNull(terrain.getProperty("exaggeration")).jsonPrimitive.double,
        1e-6,
      )

      terrain.set(sourceId = "dem")
      assertEquals(
        1.0,
        assertNotNull(terrain.getProperty("exaggeration")).jsonPrimitive.double,
        1e-6,
      )

      terrain.set(Terrain.None)
      assertNull(terrain.getProperty("source"))
      assertNull(terrain.getProperty("exaggeration"))

      terrain.set(Terrain("dem") { exaggeration = 2.0f })
      assertEquals(JsonPrimitive("dem"), terrain.getProperty("source"))
      terrain.clear()
      assertNull(terrain.getProperty("source"))
    }
  }

  @Test
  fun style_options_apply_block_imperative_writes_and_restore_base_style(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyled)
        val style = assertNotNull(fixture.style)
        val dem =
          RasterDemTileSource(
            id = "custom-dem",
            tiles = listOf("https://example.invalid/{z}/{x}/{y}.png"),
          )

        suspend fun apply(options: StyleOptions) {
          val composed =
            composeStyle(style = style.toBaseStyleContext(), styleOptions = { options })
          fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, composed.revision)
        }

        apply(
          StyleOptions {
            terrain = Terrain(dem) { exaggeration = 2.0f }
            sky = Sky { atmosphereBlend = const(0.25f) }
            light = Light {
              anchor = const(IlluminationAnchor.Map)
              intensity = const(0.75f)
            }
            projection = Projection(ProjectionType.Globe)
            transition = TransitionOptions(duration = 600.milliseconds, delay = 100.milliseconds)
            placementTransitions = false
            globalState = mapOf("theme" to JsonPrimitive("dark"), "extra" to JsonPrimitive(42))
          },
        )

        assertEquals(JsonPrimitive("custom-dem"), fixture.state.style.terrain.getProperty("source"))
        assertEquals(
          2.0,
          assertNotNull(fixture.state.style.terrain.getProperty("exaggeration"))
            .jsonPrimitive
            .double,
          1e-6,
        )
        assertEquals(JsonPrimitive(0.25), fixture.state.style.sky.getProperty("atmosphere-blend"))
        assertEquals(JsonPrimitive("map"), fixture.state.style.light.getProperty("anchor"))
        assertEquals(JsonPrimitive(0.75), fixture.state.style.light.getProperty("intensity"))
        assertEquals(JsonPrimitive("globe"), fixture.state.style.projection.getProperty("type"))
        val scale = systemAnimatorDurationScale().toDouble()
        val appliedTransition = assertNotNull(fixture.state.style.transition.get())
        assertEquals(600.0 * scale, appliedTransition.duration.inWholeMilliseconds.toDouble(), 1e-6)
        assertEquals(100.0 * scale, appliedTransition.delay.inWholeMilliseconds.toDouble(), 1e-6)
        assertEquals(false, fixture.state.style.transition.placementTransitions())
        assertEquals(JsonPrimitive("dark"), fixture.state.style.globalState.get()?.get("theme"))
        assertEquals(JsonPrimitive(42), fixture.state.style.globalState.get()?.get("extra"))

        // Imperative writes to declared options/keys must throw.
        assertFailsWith<IllegalStateException> { fixture.state.style.terrain.clear() }
        assertFailsWith<IllegalStateException> { fixture.state.style.sky.clear() }
        assertFailsWith<IllegalStateException> { fixture.state.style.light.set(Light.Standard) }
        assertFailsWith<IllegalStateException> {
          fixture.state.style.projection.set(ProjectionType.Mercator)
        }
        assertFailsWith<IllegalStateException> {
          fixture.state.style.transition.set(TransitionOptions())
        }
        assertFailsWith<IllegalStateException> {
          fixture.state.style.transition.setPlacementTransitions(true)
        }
        assertFailsWith<IllegalStateException> {
          fixture.state.style.globalState.setProperty("theme", JsonPrimitive("light"))
        }

        // Undeclared globalState keys remain freely writable imperatively.
        fixture.state.style.globalState.setProperty("imperativeKey", JsonPrimitive("ok"))
        assertEquals(
          JsonPrimitive("ok"),
          fixture.state.style.globalState.get()?.get("imperativeKey"),
        )

        // Updating options patches changed values and keeps undeclared globalState keys intact.
        apply(
          StyleOptions {
            terrain = Terrain(dem) { exaggeration = 1.25f }
            sky = Sky.None
            globalState = mapOf("theme" to JsonPrimitive("high-contrast"))
          },
        )
        assertEquals(
          1.25,
          assertNotNull(fixture.state.style.terrain.getProperty("exaggeration"))
            .jsonPrimitive
            .double,
          1e-6,
        )
        // Sky.None explicitly removes the base style's sky.
        assertNull(fixture.state.style.sky.getProperty("atmosphere-blend"))
        // Omitted light/projection/transition/placementTransitions restore base style values.
        assertEquals(JsonPrimitive("viewport"), fixture.state.style.light.getProperty("anchor"))
        assertEquals(JsonPrimitive("mercator"), fixture.state.style.projection.getProperty("type"))
        assertEquals(true, fixture.state.style.transition.placementTransitions())
        assertEquals(
          JsonPrimitive("high-contrast"),
          fixture.state.style.globalState.get()?.get("theme"),
        )
        // Undeclared key is untouched; removed key ("extra") is reset.
        assertEquals(
          JsonPrimitive("ok"),
          fixture.state.style.globalState.get()?.get("imperativeKey"),
        )

        // Clearing back to StyleOptions.Standard restores every base-style value.
        apply(StyleOptions.Standard)
        assertNull(fixture.state.style.terrain.getProperty("source"))
        assertEquals(JsonPrimitive(0.5), fixture.state.style.sky.getProperty("atmosphere-blend"))
        assertEquals(JsonPrimitive("light"), fixture.state.style.globalState.get()?.get("theme"))
      }
    }

  @Test
  fun terrain_none_clears_base_style_terrain_and_null_restores_it(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseWithTerrain)
      val style = assertNotNull(fixture.style)
      assertEquals(JsonPrimitive("dem"), fixture.state.style.terrain.getProperty("source"))

      val cleared = composeStyle(styleOptions = { StyleOptions { terrain = Terrain.None } })
      fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, cleared.revision)
      assertNull(fixture.state.style.terrain.getProperty("source"))

      val restored = composeStyle(styleOptions = { StyleOptions.Standard })
      fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, restored.revision)
      assertEquals(JsonPrimitive("dem"), fixture.state.style.terrain.getProperty("source"))
    }
  }

  @Test
  fun empty_base_sky_object_is_preserved_after_sky_none_and_restore(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(DemStyle)
      assertNull(assertNotNull(fixture.style).baseSky)

      fixture.loadStyle(BaseWithEmptySky)
      val style = assertNotNull(fixture.style)
      assertEquals(JsonObject(emptyMap()), style.baseSky)

      val cleared = composeStyle(styleOptions = { StyleOptions { sky = Sky.None } })
      fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, cleared.revision)
      assertNull(fixture.state.style.sky.getProperty("sky-color"))

      val restored = composeStyle(styleOptions = { StyleOptions.Standard })
      fixture.state.styleAuthority.applyStyleRevision(fixture.session, style, restored.revision)
      assertEquals(emptyList(), fixture.errors)

      // An invalid base sky rejected on load must not be cached as baseSky; clearing a valid
      // override over it must clear the sky rather than resubmitting the invalid object.
      fixture.loadStyle(BaseWithInvalidSky)
      val invalidStyle = assertNotNull(fixture.style)
      assertNull(invalidStyle.baseSky)
      val validOverride =
        composeStyle(
          styleOptions = { StyleOptions { sky = Sky { atmosphereBlend = const(0.25f) } } },
        )
      fixture.state.styleAuthority.applyStyleRevision(
        fixture.session,
        invalidStyle,
        validOverride.revision,
      )
      assertEquals(JsonPrimitive(0.25), fixture.state.style.sky.getProperty("atmosphere-blend"))
      val clearInvalid = composeStyle(styleOptions = { StyleOptions.Standard })
      fixture.state.styleAuthority.applyStyleRevision(
        fixture.session,
        invalidStyle,
        clearInvalid.revision,
      )
      assertNull(fixture.state.style.sky.getProperty("atmosphere-blend"))
    }
  }

  @Test
  fun changing_style_options_does_not_recompose_layer_content(): MapTestResult = runMapTest {
    val optionsState =
      mutableStateOf(StyleOptions { projection = Projection(ProjectionType.Mercator) })
    var contentCompositions = 0
    var compositionsBeforeChange = 0
    val updated =
      composeStyle(
        styleOptions = { optionsState.value },
        thenChange = {
          compositionsBeforeChange = contentCompositions
          assertTrue(compositionsBeforeChange >= 1)
          optionsState.value = StyleOptions {
            projection = Projection(ProjectionType.Globe)
            globalState = mapOf("t" to JsonPrimitive(0.5))
          }
        },
      ) {
        contentCompositions++
      }

    assertEquals(compositionsBeforeChange, contentCompositions)
    assertEquals(JsonPrimitive("globe"), updated.revision.projection?.get("type"))
    assertEquals(JsonPrimitive(0.5), updated.revision.globalState["t"])
  }

  @Test
  fun mutable_map_style_state_updates_style_options_symmetrically_with_base_style(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        val mutable = assertNotNull(fixture.state.style.asMutable)
        assertEquals(StyleOptions.Standard, mutable.styleOptions)
        val next = StyleOptions { projection = Projection(ProjectionType.Globe) }
        mutable.styleOptions = next
        assertEquals(next, fixture.state.style.styleOptions)
        assertEquals(next, mutable.styleOptions)
      }
    }

  private companion object {
    val DemStyle =
      BaseStyle.Json(
        """{"version":8,"sources":{"dem":{"type":"raster-dem","tiles":["https://example.invalid/{z}/{x}/{y}.png"]}},"layers":[]}""",
      )
    val BaseWithTerrain =
      BaseStyle.Json(
        """{"version":8,"terrain":{"source":"dem","exaggeration":1.5},"sources":{"dem":{"type":"raster-dem","tiles":["https://example.invalid/{z}/{x}/{y}.png"]}},"layers":[]}""",
      )
    val BaseWithEmptySky = BaseStyle.Json("""{"version":8,"sky":{},"sources":{},"layers":[]}""")
    val BaseWithInvalidSky =
      BaseStyle.Json("""{"version":8,"sky":{"sky-color":5},"sources":{},"layers":[]}""")
    val BaseStyled =
      BaseStyle.Json(
        """{"version":8,"state":{"theme":{"default":"light"}},"light":{"anchor":"viewport"},"sky":{"atmosphere-blend":0.5},"projection":{"type":"mercator"},"sources":{},"layers":[]}""",
      )
  }
}
