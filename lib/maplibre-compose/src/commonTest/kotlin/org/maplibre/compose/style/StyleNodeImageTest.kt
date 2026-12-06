package org.maplibre.compose.style

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.internal.BitmapLiteral
import org.maplibre.compose.expression.internal.PainterLiteral
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.layer.asLayerProperty
import org.maplibre.compose.layer.internal.LayerProperty
import org.maplibre.compose.map.FakeImageBitmap
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.internal.BaseStyleContext
import org.maplibre.compose.style.internal.LayerNode
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.compose.style.internal.StyleImageRequest
import org.maplibre.compose.style.internal.StyleNode
import org.maplibre.compose.style.internal.StyleProperty
import org.maplibre.compose.style.internal.StyleSnapshot

@OptIn(ExperimentalCoroutinesApi::class)
class StyleNodeImageTest {
  @Test
  fun pending_painter_keeps_the_old_image_without_blocking_other_changes() = runTest {
    val first = painter(Color.Red)
    val replacement = painter(Color.Blue)
    val ready = CompletableDeferred<Unit>()
    val root =
      StyleNode(
        BaseStyleContext(),
        backgroundScope,
        prepareImage = { request ->
          if (request == replacement) ready.await()
          content(if (request == replacement) 2 else 1)
        },
      )
    val source =
      GeoJsonSource(
        "points",
        data(1),
      )
    val retained = imageLayer("retained", first, source)
    val removed = imageLayer("removed", first, source)
    root.children += listOf(retained, removed)
    root.commit()
    runCurrent()
    val original = assertNotNull(root.takeRevision()).images.single()

    val updatedSource =
      GeoJsonSource(
        "points",
        data(2),
      )
    retained.source = updatedSource
    retained.definition =
      TestLayer("retained", "fill", updatedSource)
        .apply {
          paint("fill-opacity", const(0.5f).asLayerProperty())
        }
        .definition()
    retained.imageProperties = imageProperty(replacement)
    root.children.remove(removed)
    root.commit()
    runCurrent()
    val pending = assertNotNull(root.takeRevision())
    assertTrue(pending.imagesPending)
    assertEquals(data(2), (pending.sources.single() as SourceDefinition.GeoJson).data)
    assertEquals(listOf("retained"), pending.layers.map { it.definition.id })
    assertEquals(JsonPrimitive(0.5f), paint(pending)["fill-opacity"])
    assertEquals(listOf(original), pending.images)
    assertEquals(JsonPrimitive(original.id), paint(pending)["fill-pattern"])

    ready.complete(Unit)
    runCurrent()
    val completed = assertNotNull(root.takeRevision())
    assertFalse(completed.imagesPending)
    assertEquals(2, completed.images.single().image.width)
    assertEquals(JsonPrimitive(completed.images.single().id), paint(completed)["fill-pattern"])
    root.close()
  }

  @Test
  fun inline_painter_completion_cannot_produce_a_partially_ready_revision() = runTest {
    val root =
      StyleNode(
        BaseStyleContext(),
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        prepareImage = { content(1) },
      )
    try {
      root.children +=
        listOf(imageLayer("red", painter(Color.Red)), imageLayer("blue", painter(Color.Blue)))
      root.commit()
      val ready = assertNotNull(root.takeRevision())
      assertFalse(ready.imagesPending)
      val imageIds = ready.images.map { JsonPrimitive(it.id) }
      assertEquals(2, ready.layers.size)
      assertTrue(
        ready.layers.all {
          (it.definition.value["paint"] as JsonObject)["fill-pattern"] in imageIds
        },
      )
    } finally {
      root.close()
    }
  }

  @Test
  fun removed_images_and_closed_compositions_cancel_their_preparation() = runTest {
    var started = 0
    var cancelled = 0
    val root =
      StyleNode(
        BaseStyleContext(),
        backgroundScope,
        prepareImage = {
          started++
          try {
            awaitCancellation()
          } finally {
            cancelled++
          }
        },
      )
    val request = painter(Color.Red)
    val layer = imageLayer("pending", request)
    root.children += layer
    root.commit()
    runCurrent()
    assertEquals(1, started)
    root.children.clear()
    root.commit()
    runCurrent()
    assertEquals(1, cancelled)
    root.children += layer
    root.commit()
    runCurrent()
    assertEquals(2, started)
    root.close()
    runCurrent()
    assertEquals(2, cancelled)
  }

  @Test
  fun bitmap_literals_are_read_in_the_image_scope_not_during_commit() = runTest {
    val bitmap = FakeImageBitmap(2, 1)
    val changes = Channel<Unit>(Channel.CONFLATED)
    val root =
      StyleNode(BaseStyleContext(), backgroundScope, invalidated = { changes.trySend(Unit) })
    root.children +=
      imageLayer("bitmap", StyleImageRequest.Bitmap(BitmapLiteral.of(bitmap, false, null)))
    root.commit()

    changes.receive()
    val pending = assertNotNull(root.takeRevision())
    assertEquals(0, bitmap.reads)
    assertTrue(pending.imagesPending)
    assertEquals(
      null,
      (pending.layers.single().definition.value["paint"] as? JsonObject)?.get("fill-pattern"),
    )

    changes.receive()
    assertFalse(assertNotNull(root.takeRevision()).imagesPending)
    assertEquals(1, bitmap.reads)
    root.close()
  }

  @Test
  fun painters_that_draw_identical_pixels_share_one_style_image() = runTest {
    val root = StyleNode(BaseStyleContext(), backgroundScope, prepareImage = { content(1) })
    root.children +=
      listOf(imageLayer("red", painter(Color.Red)), imageLayer("blue", painter(Color.Blue)))
    root.commit()
    runCurrent()

    val ready = assertNotNull(root.takeRevision())
    assertFalse(ready.imagesPending)
    assertEquals(1, ready.images.size)
    root.close()
  }

  @Test
  fun separate_styles_never_reuse_an_image_name() = runTest {
    // A snapshotter fills one native style from a new StyleNode for each capture.
    val names =
      listOf(1, 2).map { width ->
        val root = StyleNode(BaseStyleContext(), backgroundScope, prepareImage = { content(width) })
        root.children += imageLayer("pattern", painter(Color.Red))
        root.commit()
        runCurrent()
        assertNotNull(root.takeRevision()).images.single().id.also { root.close() }
      }

    assertEquals(2, names.toSet().size)
  }

  @Test
  fun images_prepared_while_the_consumer_is_busy_produce_one_revision() = runTest {
    val requests = listOf(painter(Color.Red), painter(Color.Green), painter(Color.Blue))
    val ready = CompletableDeferred<Unit>()
    var invalidations = 0
    val root =
      StyleNode(
        BaseStyleContext(),
        backgroundScope,
        prepareImage = { request ->
          ready.await()
          content(requests.indexOf(request) + 1)
        },
        invalidated = { invalidations++ },
      )
    root.children += requests.mapIndexed { index, request -> imageLayer("layer-$index", request) }
    root.commit()
    runCurrent()
    assertTrue(assertNotNull(root.takeRevision()).imagesPending)

    ready.complete(Unit)
    runCurrent()
    assertEquals(2, invalidations)
    val completed = assertNotNull(root.takeRevision())
    assertFalse(completed.imagesPending)
    assertEquals(3, completed.images.size)
    assertNull(root.takeRevision())
    root.close()
  }

  private fun imageLayer(id: String, request: StyleImageRequest, source: Source? = null) =
    LayerNode(TestLayer(id, "fill", source).definition(), Anchor.Top).apply {
      this.source = source
      imageProperties = imageProperty(request)
    }

  private fun imageProperty(request: StyleImageRequest) =
    mapOf(
      StyleProperty("paint", "fill-pattern") to
        LayerProperty<ImageValue>(setOf(request)) { JsonPrimitive(it.getValue(request)) },
    )

  private fun data(value: Int) =
    GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[],"value":$value}""")

  private fun paint(revision: StyleSnapshot) =
    revision.layers.first().definition.value["paint"] as JsonObject

  private fun content(width: Int) =
    ResolvedStyleImage(PreparedImage.fromBitmap(FakeImageBitmap(width, 1)), false, null)

  private fun painter(color: Color) =
    StyleImageRequest.Painter(
      PainterLiteral.of(ColorPainter(color), DpSize(2.dp, 2.dp), false, null),
      graphics,
      Density(1f),
      LayoutDirection.Ltr,
    )

  private val graphics =
    object : GraphicsContext {
      override fun createGraphicsLayer(): GraphicsLayer =
        error("Preparation is controlled by the test")

      override fun releaseGraphicsLayer(layer: GraphicsLayer) = Unit
    }
}
