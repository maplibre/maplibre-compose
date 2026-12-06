package org.maplibre.compose.layer

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.map.internal.runPlainComposeUiTest
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.internal.BaseStyleContext
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.rememberStyleComposition

@OptIn(ExperimentalTestApi::class)
class StyleCompositionLifecycleTest {
  @Test
  fun disposing_content_does_not_wait_for_an_accepted_style_commit() = runPlainComposeUiTest {
    val started = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    var mounted by mutableStateOf(true)
    var effects = 0
    setContent {
      if (mounted) {
        rememberStyleComposition(
          maybeStyle = remember { BaseStyleContext() },
          baseStyle = { it },
          content = {
            DisposableEffect(Unit) {
              effects++
              onDispose { effects-- }
            }
          },
          applyRevision = { _, _ ->
            withContext(NonCancellable) {
              started.complete(Unit)
              finish.await()
            }
          },
        )
      }
    }
    try {
      waitUntil { started.isCompleted }
      assertEquals(1, effects)
      runOnIdle { mounted = false }
      waitForIdle()
      assertEquals(0, effects, "style effects must be disposed while the commit is suspended")
    } finally {
      finish.complete(Unit)
    }
  }

  @Test
  fun source_submission_needs_no_frame_after_the_committing_frame() = runPlainComposeUiTest {
    val initial = GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}""")
    val updated =
      GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[],"updated":true}""")
    var data by mutableStateOf(initial)
    val applied = mutableListOf<StyleSnapshot>()
    setContent {
      rememberStyleComposition(
        maybeStyle = remember { BaseStyleContext() },
        baseStyle = { it },
        content = {
          FillLayer("points", rememberGeoJsonSource(data)) {
            visible = true
          }
        },
        applyRevision = { _, revision -> applied += revision },
      )
    }
    waitForIdle()
    mainClock.autoAdvance = false
    try {
      runOnIdle { data = updated }
      mainClock.advanceTimeByFrame()
      waitUntil(timeoutMillis = 5_000) { applied.lastOrNull()?.geoJsonData() == listOf(updated) }
    } finally {
      mainClock.autoAdvance = true
    }
  }

  @Test
  fun removed_content_releases_its_resources_and_can_be_composed_again() = runPlainComposeUiTest {
    var visible by mutableStateOf(true)
    val applied = mutableListOf<StyleSnapshot>()
    setContent {
      rememberStyleComposition(
        maybeStyle = remember { BaseStyleContext() },
        baseStyle = { it },
        applyRevision = { _, revision -> applied += revision },
        content = {
          if (visible) {
            FillLayer(
              id = "toggled",
              source =
                rememberGeoJsonSource(
                  data = GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""),
                ),
            ) {
              color = const(Color.Red)
            }
          }
        },
      )
    }
    waitForIdle()
    val original = applied.last()
    assertEquals(listOf("toggled"), original.layers.map { it.definition.id })
    assertEquals(
      listOf(original.layers.single().definition.sourceId),
      original.sources.map { it.id },
    )

    runOnIdle { visible = false }
    waitForIdle()
    assertTrue(applied.last().layers.isEmpty())
    assertTrue(applied.last().sources.isEmpty())

    runOnIdle { visible = true }
    waitForIdle()
    val restored = applied.last()
    assertEquals(listOf("toggled"), restored.layers.map { it.definition.id })
    assertEquals(
      listOf(restored.layers.single().definition.sourceId),
      restored.sources.map { it.id },
    )
    assertEquals(
      original.layers.single().definition.value["paint"],
      restored.layers.single().definition.value["paint"],
    )
  }
}

private fun StyleSnapshot.geoJsonData(): List<GeoJsonData> =
  sources.filterIsInstance<SourceDefinition.GeoJson>().map { it.data }
