package org.maplibre.compose.gljs

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.promise
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.maplibre.compose.layers.LocationPuckLayer
import org.maplibre.compose.layers.PuckAnimation
import org.maplibre.compose.layers.PuckPaint
import org.maplibre.compose.layers.PuckPoint
import org.maplibre.compose.layers.PuckSwitch
import org.maplibre.compose.layers.puckIntersects
import org.maplibre.compose.map.MapExtent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.GlJsStyleBinding
import org.maplibre.compose.style.LayerPropertyKind
import org.maplibre.compose.testing.GlJsMapFixture
import org.maplibre.compose.testing.declare
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.meters

class BrowserLocationPuckTest {
  @Test
  fun measurements_snap_initially_and_retarget_from_the_animated_value() {
    val channel = PuckAnimation(179.0)
    assertEquals(179.0, channel.value(0.0))
    channel.retarget(-179.0, 0.0, 100.0, 200.0, wrap = true)
    assertEquals(179.0, channel.value(100.0))
    // Native's cubic-bezier(0, 0, .25, 1), evaluated independently at half duration.
    val easedHalf = 0.8230854637602085
    val interrupted = channel.value(200.0)
    assertEquals(179.0 + 2 * easedHalf, interrupted, 0.0001)
    channel.retarget(-175.0, 200.0, 0.0, 200.0, wrap = true)
    assertEquals(interrupted, channel.value(200.0))
    assertEquals(interrupted + (185.0 - interrupted) * easedHalf, channel.value(300.0), 0.0001)
    assertEquals(185.0, channel.value(400.0))
    assertFalse(channel.active(400.0))
    val north = PuckAnimation(350.0)
    north.retarget(10.0, 0.0, 0.0, 100.0, wrap = true)
    assertEquals(350.0 + 20 * easedHalf, north.value(50.0), 0.0001)
    north.finish()
    assertEquals(370.0, north.value(50.0))
    assertFalse(north.active(50.0))
    val delayedSnap = PuckAnimation(0.0)
    delayedSnap.retarget(1.0, 0.0, 100.0, 0.0)
    assertEquals(0.0, delayedSnap.value(99.0))
    assertTrue(delayedSnap.active(99.0))
    assertEquals(1.0, delayedSnap.value(100.0))
  }

  @Test
  fun a_switch_keeps_its_old_value_until_its_transition_ends() {
    val visible = PuckSwitch(false)
    visible.retarget(true, 0.0, 100.0, 200.0)
    assertEquals(false, visible.value(299.0))
    assertTrue(visible.active(299.0))
    assertEquals(true, visible.value(300.0))
    assertFalse(visible.active(300.0))
    visible.retarget(false, 400.0, 0.0, 100.0)
    visible.finish()
    assertEquals(false, visible.value(400.0))
  }

  @Test
  fun paint_evaluates_zoom_at_both_transition_ends_and_interrupts_continuously() {
    val radius = PuckPaint("puck-bearing-accuracy-radius", JsonPrimitive(20))
    radius.retarget(
      Json.parseToJsonElement("""["interpolate",["linear"],["zoom"],0,40,10,80]"""),
      0.0,
      100.0,
      200.0,
    )
    assertEquals(20.0, radius.value(10.0, 100.0)[0])
    val easedHalf = 0.8230854637602085
    assertEquals(20 + 60 * easedHalf, radius.value(10.0, 200.0)[0], 0.0001)
    assertEquals(20 + 20 * easedHalf, radius.value(0.0, 200.0)[0], 0.0001)
    val interrupted = radius.value(10.0, 200.0)[0]
    radius.retarget(JsonPrimitive(100), 200.0, 0.0, 200.0)
    assertEquals(interrupted, radius.value(10.0, 200.0)[0], 0.0001)
    assertEquals(80 + 20 * easedHalf, radius.value(10.0, 300.0)[0], 0.0001)
    assertEquals(100.0, radius.value(10.0, 400.0)[0])
    assertFalse(radius.active(400.0))
    val color =
      PuckPaint("puck-bearing-accuracy-color", JsonPrimitive("rgba(255,0,0,0.5)"), color = true)
    color.retarget(JsonPrimitive("rgba(0,0,255,0.5)"), 0.0, 0.0, 100.0)
    val rgba = color.value(0.0, 50.0)
    assertEquals(0.5 * (1 - easedHalf), rgba[0], 0.0001)
    assertEquals(0.5 * easedHalf, rgba[2], 0.0001)
    assertEquals(0.5, rgba[3])
    color.finish()
    assertEquals(0.5, color.value(0.0, 50.0)[2])
    assertFalse(color.active(50.0))
  }

  @Test
  fun paint_reads_the_map_global_state() {
    val radius =
      PuckPaint(
        "puck-bearing-accuracy-radius",
        Json.parseToJsonElement("""["coalesce",["global-state","radius"],5]"""),
      )
    assertEquals(5.0, radius.value(0.0, 0.0)[0])
    assertEquals(30.0, radius.value(0.0, 0.0, js("({radius: 30})"))[0])
  }

  @Test
  fun rotated_outlines_reject_bounding_box_corners_and_accept_padding() {
    val diamond =
      listOf(
        PuckPoint(0.0, -10.0),
        PuckPoint(10.0, 0.0),
        PuckPoint(0.0, 10.0),
        PuckPoint(-10.0, 0.0),
      )
    assertTrue(puckIntersects(diamond, 0.0, 0.0, 0.0, 0.0))
    assertFalse(puckIntersects(diamond, 9.0, 9.0, 9.0, 9.0))
    assertTrue(puckIntersects(diamond, 4.0, 4.0, 14.0, 14.0))
  }

  @Test
  fun animations_settle_and_context_loss_restores_the_puck() =
    MainScope().promise {
      browserGpu()
      GlJsMapFixture(MapExtent.fromLogical(256, 256, 1.0)).use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        fixture.awaitMapReady()
        fixture.declare {
          LocationPuckLayer(
            id = "puck",
            location = Position(0.0, 0.0),
            accuracyRadius = 60.meters,
            bearing = Bearing.North,
            bearingAccuracy = 15.degrees,
          )
        }
        fixture.pumpUntil("the puck") {
          (fixture.style as? GlJsStyleBinding)?.puck("puck")?.hitTest(128.0, 128.0, 128.0, 128.0) ==
            true
        }
        val style = fixture.style as GlJsStyleBinding
        val renderer = assertNotNull(style.puck("puck"))
        style.addLayer(
          Json.parseToJsonElement(
              """{"id":"above","type":"background","paint":{"background-opacity":0}}""",
            )
            .jsonObject,
          "",
        )
        fixture.pump(1)
        val order = style.layerIds()
        val timing = buildJsonObject {
          put("duration", 100)
          put("delay", 20)
        }
        for (name in
          listOf(
            "puck-position",
            "puck-bearing-accuracy",
            "puck-bearing-accuracy-radius",
            "puck-bearing-accuracy-color",
          )) {
          style.setLayerProperty("puck", "$name-transition", timing, LayerPropertyKind.Paint)
        }
        style.setLayerProperty(
          "puck",
          "puck-position",
          JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(0))),
          LayerPropertyKind.Paint,
        )
        style.setLayerProperty(
          "puck",
          "puck-bearing-accuracy",
          JsonPrimitive(60),
          LayerPropertyKind.Paint,
        )
        style.setLayerProperty(
          "puck",
          "puck-bearing-accuracy-radius",
          JsonPrimitive(72),
          LayerPropertyKind.Paint,
        )
        style.setLayerProperty(
          "puck",
          "puck-bearing-accuracy-color",
          JsonPrimitive("lime"),
          LayerPropertyKind.Paint,
        )
        fixture.settle()
        val sectorPixel = fixture.readPixel(128, 98)
        assertTrue(
          sectorPixel.green > 100 && sectorPixel.blue < 5,
          "the sector's color transition reaches the framebuffer: $sectorPixel",
        )
        fixture.settle()
        assertEquals(1.0, renderer.renderedPosition!!.longitude)
        val count = renderer.renderCount
        fixture.settle()
        assertEquals(count, renderer.renderCount, "settled values must stop requesting frames")
        val map = style.withMap { it }!!
        val gl = map.getCanvas().asDynamic().getContext("webgl2")
        val extension = gl.getExtension("WEBGL_lose_context")
        assertNotNull(extension)
        var lost = false
        var restored = false
        val lostSubscription = map.subscribe("webglcontextlost") { lost = true }
        val restoredSubscription = map.subscribe("webglcontextrestored") { restored = true }
        extension.loseContext()
        fixture.pumpUntil("context loss") { lost }
        assertFalse(renderer.hitTest(128.0, 128.0, 128.0, 128.0))
        extension.restoreContext()
        fixture.pumpUntil("context restoration") { restored }
        fixture.pumpUntil("restored puck") { renderer.hitTest(128.0, 128.0, 128.0, 128.0) }
        assertEquals(order, style.layerIds(), "context recovery preserves layer order")
        assertEquals(0, gl.getError() as Int)
        lostSubscription.cancel()
        restoredSubscription.cancel()
      }
    }

  @Test
  fun parts_draw_in_order_in_logical_pixels_and_only_the_puck_and_arrow_hit() =
    MainScope().promise {
      val gpu = browserGpu()
      val gl = gpu.gl.asDynamic()
      browserRenderTarget(gpu, 512, 512).use { target ->
        CompositedMap(BaseStyle.Empty, scaleFactor = 2.0).use { host ->
          host.drawUntil(target, "loaded style") { host.loadedBinding != null }
          val style = host.loadedBinding as GlJsStyleBinding
          style.addLayer(
            Json.parseToJsonElement(
                """{
            "id":"puck","type":"org.maplibre.location-puck",
            "paint":{"puck-position":[0,0],"puck-bearing":90,"puck-bearing-visible":true,
              "puck-perspective-compensation":0,
              "puck-radius":10,"puck-color":"red","puck-border-width":2,"puck-border-color":"lime",
              "puck-bearing-radius":30,"puck-bearing-arrow-color":"blue",
              "puck-shadow-radius":40,"puck-shadow-color":"white"}
          }""",
              )
              .jsonObject,
            "",
          )
          val puck = assertNotNull(style.puck("puck"))
          host.drawOnce(target)
          val pixels = readFramebuffer(gl, target.framebuffer, 512, 512)
          fun rgb(x: Int, y: Int): List<Int> {
            val offset = ((511 - y) * 512 + x) * 4
            return (0..2).map { pixels[offset + it].toInt() and 255 }
          }
          assertEquals(listOf(255, 0, 0), rgb(256, 256), "the puck's fill")
          assertEquals(listOf(0, 255, 0), rgb(256, 234), "the border lies outside the fill")
          assertEquals(listOf(0, 0, 255), rgb(296, 256), "the arrow turns east, over the shadow")
          val shadow = rgb(256, 206)
          assertTrue(shadow.all { it in 40..120 }, "the soft shadow under the puck: $shadow")
          assertTrue(puck.hitTest(128.0, 128.0, 128.0, 128.0), "the puck hits")
          assertTrue(puck.hitTest(148.0, 128.0, 148.0, 128.0), "the arrow hits")
          assertFalse(puck.hitTest(128.0, 103.0, 128.0, 103.0), "the shadow doesn't hit")
          style.setLayerProperty(
            "puck",
            "puck-bearing-visible-transition",
            buildJsonObject { put("duration", 0) },
            LayerPropertyKind.Paint,
          )
          style.setLayerProperty(
            "puck",
            "puck-bearing-visible",
            JsonPrimitive(false),
            LayerPropertyKind.Paint,
          )
          host.drawOnce(target)
          assertFalse(puck.hitTest(148.0, 128.0, 148.0, 128.0), "a hidden arrow doesn't hit")
          assertEquals(0, gl.getError() as Int)
        }
      }
    }

  @Test
  fun the_puck_renders_and_hits_at_zoom_22_and_during_the_globe_transition() =
    MainScope().promise {
      val gpu = browserGpu()
      val gl = gpu.gl.asDynamic()
      browserRenderTarget(gpu, 256, 256).use { target ->
        CompositedMap(BaseStyle.Empty).use { host ->
          host.drawUntil(target, "loaded style") { host.loadedBinding != null }
          val style = host.loadedBinding as GlJsStyleBinding
          style.addLayer(
            Json.parseToJsonElement(
                """{
            "id":"puck","type":"org.maplibre.location-puck",
            "paint":{"puck-position":[-180.0001,35],"puck-radius":12,"puck-border-width":0,
              "puck-color":"red","puck-tilt-displacement":12}
          }""",
              )
              .jsonObject,
            "",
          )
          val puck = assertNotNull(style.puck("puck"))
          for ((projection, zoom) in listOf("mercator" to 22.0, "globe" to 11.5)) {
            style.setProjection(buildJsonObject { put("type", projection) })
            style.withMap { map ->
              map.jumpTo(
                js.objects.unsafeJso {
                  center = LngLat(179.9999, 35.0)
                  this.zoom = zoom
                  pitch = 55.0
                  bearing = 30.0
                },
              )
            }
            // The pinned engine's globe default interpolates from zoom 11 to 12.
            repeat(5) {
              host.drawOnce(target)
              yieldToBrowser()
            }
            val pixels = readFramebuffer(gl, target.framebuffer, 256, 256)
            var redPixels = 0
            var redX = 0.0
            var redY = 0.0
            for (y in 80..175) for (x in 80..175) {
              val offset = ((255 - y) * 256 + x) * 4
              if (
                (pixels[offset].toInt() and 255) == 255 &&
                  (pixels[offset + 1].toInt() and 255) == 0 &&
                  (pixels[offset + 2].toInt() and 255) == 0
              ) {
                redPixels++
                redX += x + 0.5
                redY += y + 0.5
              }
            }
            assertTrue(redPixels > 100, "$projection zoom $zoom: the tile-local puck stays visible")
            val x = redX / redPixels
            val y = redY / redPixels
            assertTrue(puck.hitTest(x, y, x, y), "$projection zoom $zoom: the puck's centroid hits")
            assertFalse(puck.hitTest(0.0, 0.0, 0.0, 0.0))
            assertEquals(0, gl.getError() as Int)
          }
        }
      }
    }

  @Test
  fun the_custom_layer_restores_the_gl_bindings_it_changes() =
    MainScope().promise {
      val gpu = browserGpu()
      val gl = gpu.gl.asDynamic()
      browserRenderTarget(gpu, 256, 256).use { target ->
        CompositedMap(BaseStyle.Empty).use { host ->
          host.drawUntil(target, "loaded style") { host.loadedBinding != null }
          val style = host.loadedBinding as GlJsStyleBinding
          style.addLayer(
            Json.parseToJsonElement(
                """{
            "id":"puck","type":"org.maplibre.location-puck",
            "paint":{"puck-position":[0,0],"puck-bearing-visible":true}
          }""",
              )
              .jsonObject,
            "",
          )
          val puck = assertNotNull(style.puck("puck"))
          val render = puck.layer.render
          val vao = gl.createVertexArray()
          val feedback = gl.createTransformFeedback()
          var checked = false
          puck.layer.render = { context, input ->
            gl.bindVertexArray(vao)
            gl.bindTransformFeedback(gl.TRANSFORM_FEEDBACK, feedback)
            render(context, input)
            assertTrue(gl.getParameter(gl.VERTEX_ARRAY_BINDING) === vao)
            assertTrue(gl.getParameter(gl.TRANSFORM_FEEDBACK_BINDING) === feedback)
            assertFalse(gl.isEnabled(gl.RASTERIZER_DISCARD) as Boolean)
            checked = true
          }
          try {
            host.drawOnce(target)
            assertTrue(
              checked,
              "state is checked immediately after the custom layer, before engine reset",
            )
            assertEquals(0, gl.getError() as Int)
          } finally {
            puck.layer.render = render
            gl.bindVertexArray(null)
            gl.bindTransformFeedback(gl.TRANSFORM_FEEDBACK, null)
            gl.deleteVertexArray(vao)
            gl.deleteTransformFeedback(feedback)
          }
        }
      }
    }

  @Test
  fun the_puck_renders_and_hits_in_the_shared_compositor() =
    MainScope().promise {
      val gpu = browserGpu()
      val gl = gpu.gl.asDynamic()
      browserRenderTarget(gpu, 256, 256).use { target ->
        CompositedMap(BaseStyle.Empty).use { host ->
          host.drawUntil(target, "loaded style") { host.loadedBinding != null }
          val style = host.loadedBinding as GlJsStyleBinding
          style.addLayer(
            Json.parseToJsonElement(
                """{
          "id":"puck","type":"org.maplibre.location-puck",
          "paint":{"puck-position":[0,0],"puck-radius":14,"puck-border-width":0,
            "puck-color":"red","puck-accuracy-radius":3000000,
            "puck-accuracy-color":"rgba(0,0,255,0.15)","puck-accuracy-border-width":1,
            "puck-accuracy-border-color":"blue"}
        }""",
              )
              .jsonObject,
            "",
          )
          val puck = assertNotNull(style.puck("puck"))
          host.drawOnce(target)
          assertEquals(0, gl.getError() as Int, "custom rendering must not leave a WebGL error")
          assertTrue(puck.hitTest(128.0, 128.0, 128.0, 128.0), "the center hits the puck")
          assertFalse(puck.hitTest(150.0, 128.0, 150.0, 128.0), "accuracy is not interactive")
          val pixels = readFramebuffer(gl, target.framebuffer, 256, 256)
          assertTrue(
            histogram(pixels).getOrElse("#ff0000") { 0 } > 400,
            "the red puck reaches the map framebuffer: ${histogram(pixels)}",
          )
          style.addSource(
            "query-point",
            Json.parseToJsonElement(
                """{"type":"geojson","data":{"type":"Feature","properties":{"name":"source"},"geometry":{"type":"Point","coordinates":[0,0]}}}""",
              )
              .jsonObject,
          )
          for (id in listOf("lower", "upper")) {
            style.addLayer(
              Json.parseToJsonElement(
                  """{"id":"$id","type":"circle","source":"query-point","paint":{"circle-radius":1}}""",
                )
                .jsonObject,
              "puck",
            )
          }
          suspend fun names() =
            host.session.queryRenderedFeatures(DpOffset(128.dp, 128.dp), null).map {
              it.properties?.get("name")?.jsonPrimitive?.content
            }
          host.drawUntil(target, "source and puck hits") { names().size == 3 }
          assertEquals(listOf(null, "source", "source"), names())
          style.moveLayer("puck", "upper")
          host.drawOnce(target)
          assertEquals(listOf("source", null, "source"), names())
          style.removeLayer("upper")
          style.removeLayer("lower")
          style.removeSource("query-point")
          style.withMap { map ->
            map.jumpTo(
              js.objects.unsafeJso {
                pitch = 60.0
                bearing = 35.0
                zoom = 3.0
              },
            )
          }
          // Without a transition, every frame draws the puck where the hit test finds it.
          style.setLayerProperty(
            "puck",
            "puck-tilt-displacement-transition",
            buildJsonObject { put("duration", 0) },
            LayerPropertyKind.Paint,
          )
          style.setLayerProperty(
            "puck",
            "puck-tilt-displacement",
            JsonPrimitive(8),
            LayerPropertyKind.Paint,
          )
          host.drawOnce(target)
          val pitched = readFramebuffer(gl, target.framebuffer, 256, 256)
          var redPixels = 0
          for (y in 90..160) for (x in 90..160) {
            val offset = ((255 - y) * 256 + x) * 4
            val red =
              (pitched[offset].toInt() and 255) == 255 &&
                (pitched[offset + 1].toInt() and 255) == 0 &&
                (pitched[offset + 2].toInt() and 255) == 0
            if (red) {
              redPixels++
              assertTrue(
                puck.hitTest(x + 0.49, y + 0.49, x + 0.51, y + 0.51),
                "rendered pixel $x,$y must hit",
              )
            }
          }
          assertTrue(redPixels > 100, "the pitched puck remains visible")
          assertEquals(
            1,
            host.session
              .queryRenderedFeatures(DpRect(90.dp, 90.dp, 160.dp, 160.dp), setOf("puck"))
              .size,
          )
          style.withMap { map ->
            map.jumpTo(
              js.objects.unsafeJso {
                pitch = 0.0
                bearing = 0.0
                zoom = 0.0
              },
            )
          }
          style.setLayerProperty(
            "puck",
            "visibility",
            JsonPrimitive("none"),
            LayerPropertyKind.Layout,
          )
          assertFalse(puck.hitTest(128.0, 128.0, 128.0, 128.0))
          host.drawOnce(target)
          style.setLayerProperty(
            "puck",
            "visibility",
            JsonPrimitive("visible"),
            LayerPropertyKind.Layout,
          )
          style.setProjection(buildJsonObject { put("type", "globe") })
          repeat(5) {
            host.drawOnce(target)
            yieldToBrowser()
          }
          assertTrue(puck.hitTest(128.0, 128.0, 128.0, 128.0), "the globe's center hits")
          assertEquals(0, gl.getError() as Int, "globe rendering must not leave a WebGL error")
          // The far side of the globe must not produce either pixels or hits.
          style.withMap { map -> map.jumpTo(js.objects.unsafeJso { center = LngLat(180.0, 0.0) }) }
          repeat(50) {
            host.drawOnce(target)
            yieldToBrowser()
          }
          assertFalse(puck.hitTest(0.0, 0.0, 256.0, 256.0), "the far side is clipped")
          assertEquals(
            0,
            histogram(readFramebuffer(gl, target.framebuffer, 256, 256)).getOrElse("#ff0000") { 0 },
          )
          style.setProjection(buildJsonObject { put("type", "mercator") })
          style.withMap { map -> map.jumpTo(js.objects.unsafeJso { center = LngLat(360.0, 0.0) }) }
          repeat(50) {
            host.drawOnce(target)
            yieldToBrowser()
          }
          assertTrue(puck.hitTest(128.0, 128.0, 128.0, 128.0), "a wrapped world copy hits")
          browserRenderTarget(gpu, 128, 192).use { resized ->
            host.drawOnce(resized)
            assertTrue(
              puck.hitTest(64.0, 96.0, 64.0, 96.0),
              "a resized viewport updates hit coordinates",
            )
          }
          style.removeLayer("puck")
          assertFalse(puck.hitTest(128.0, 128.0, 128.0, 128.0))
        }
      }
    }
}
