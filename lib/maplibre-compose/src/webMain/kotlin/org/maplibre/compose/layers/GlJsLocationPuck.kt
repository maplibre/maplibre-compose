package org.maplibre.compose.layers

import js.objects.unsafeJso
import kotlin.js.JsAny
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.tan
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.gljs.CustomLayerInterface
import org.maplibre.compose.gljs.CustomProjectionOptions
import org.maplibre.compose.gljs.CustomRenderMethodInput
import org.maplibre.compose.gljs.CustomShaderData
import org.maplibre.compose.gljs.GlJsSubscription
import org.maplibre.compose.gljs.LngLat
import org.maplibre.compose.gljs.MaplibreMap
import org.maplibre.compose.gljs.subscribe
import org.maplibre.compose.style.LayerPropertyKind
import org.maplibre.compose.style.StyleMutationException
import org.maplibre.spatialk.geojson.Position

/**
 * Draws an `org.maplibre.location-puck` layer in a GL JS custom layer, as MapLibre Native draws it.
 *
 * Each part is a shape that the fragment shader draws over a square on the ground: from the bottom
 * up, the accuracy circle, the bearing's sector, the shadow, the arrow, and the puck. Queries hit
 * the puck and the arrow where the last frame drew them.
 */
internal class GlJsLocationPuck(initial: JsonObject, private val map: MaplibreMap) {
  var definition = initial
    private set

  private val id = initial.getValue("id").jsonPrimitive.content

  private fun property(name: String): JsonElement? =
    (definition[name]
        ?: definition["paint"]?.jsonObject?.get(name)
        ?: definition["layout"]?.jsonObject?.get(name))
      ?.takeUnless { it is JsonNull }

  private fun number(name: String, fallback: Double = 0.0) =
    property(name)?.jsonPrimitive?.doubleOrNull ?: fallback

  private fun boolean(name: String) = property(name)?.jsonPrimitive?.booleanOrNull ?: false

  private var shown = true
  private var minZoom = 0.0
  private var maxZoom = 24.0

  private fun readLayout() {
    shown = (property("visibility") as? JsonPrimitive)?.contentOrNull != "none"
    minZoom = number("minzoom")
    maxZoom = number("maxzoom", 24.0)
  }

  init {
    readLayout()
  }

  private val initialPosition = parsePosition(property("puck-position"))
  private val longitude = PuckAnimation(initialPosition.first)
  private val latitude = PuckAnimation(initialPosition.second)
  private val bearing = PuckAnimation(number("puck-bearing"))
  private val bearingVisible = PuckSwitch(boolean("puck-bearing-visible"))
  private val paints = PuckPaintDefaults.mapValues { (name, default) ->
    PuckPaint(name, property(name) ?: default, color = default.isString)
  }

  private var context: PuckGl? = null
  private val gl: PuckGl
    get() = checkNotNull(context)

  private var vao: JsAny? = null
  private var shapeBuffer: JsAny? = null
  private var feedback: JsAny? = null
  private var feedbackBuffer: JsAny? = null
  private var feedbackCapacity = 0

  private inner class Program(val handle: JsAny?) {
    private val uniforms = mutableMapOf<String, JsAny?>()

    fun uniform(name: String): JsAny? =
      uniforms.getOrPut(name) { gl.getUniformLocation(handle, name) }
  }

  private val programs = mutableMapOf<String, Program>()
  private var subscriptions = emptyList<GlJsSubscription>()
  private var lost = false
  private var removed = false

  /** Where the last frame captured the outline of a part that queries hit, in the feedback. */
  private class Capture(val offset: Int, val vertices: Int)

  private val captures = mutableListOf<Capture>()
  private var captureBytes = 0
  private var polygons: List<List<PuckPoint>>? = null
  private var hitWidth = 0.0
  private var hitHeight = 0.0
  var renderedPosition: Position? = null
    private set

  internal var renderCount = 0
    private set

  val layer: CustomLayerInterface = unsafeJso {
    this.id = this@GlJsLocationPuck.id
    type = "custom"
    renderingMode = "2d"
    onAdd = { _, context ->
      this@GlJsLocationPuck.context = context.unsafeCast<PuckGl>()
      removed = false
      subscriptions =
        listOf(
          map.subscribe("webglcontextlost") {
            lost = true
            release(false)
          },
          map.subscribe("webglcontextrestored") {
            lost = false
            map.triggerRepaint()
          },
        )
    }
    onRemove = { _, _ -> close() }
    render = { context, input ->
      this@GlJsLocationPuck.context = context.unsafeCast<PuckGl>()
      if (!lost && !removed && !gl.isContextLost()) render(input)
    }
  }

  fun update(name: String, value: JsonElement, kind: LayerPropertyKind) {
    val old = property(name)
    val next = value.takeUnless { it is JsonNull }
    val timing = property("$name-transition") as? JsonObject
    val delay = timing?.get("delay")?.jsonPrimitive?.doubleOrNull ?: 0.0
    val duration = timing?.get("duration")?.jsonPrimitive?.doubleOrNull ?: DefaultTransitionDuration
    val now = now()
    val changed = next != old
    // Check the value before publishing the definition, so that a rejected one keeps the old.
    val position = if (changed && name == "puck-position") parsePosition(next) else null
    if (changed) {
      paints[name]?.retarget(next ?: PuckPaintDefaults.getValue(name), now, delay, duration)
    }
    val section =
      when (kind) {
        LayerPropertyKind.Root -> null
        LayerPropertyKind.Paint -> "paint"
        LayerPropertyKind.Layout -> "layout"
      }
    definition =
      if (section == null) JsonObject(definition + (name to value))
      else {
        val values = definition[section]?.jsonObject.orEmpty() + (name to value)
        JsonObject(definition + (section to JsonObject(values)))
      }
    if (!changed) return
    readLayout()
    if (
      name.endsWith("-transition") &&
        next is JsonObject &&
        next["duration"]?.jsonPrimitive?.doubleOrNull == 0.0 &&
        (next["delay"]?.jsonPrimitive?.doubleOrNull ?: 0.0) == 0.0
    ) {
      finish(name.removeSuffix("-transition"))
    }
    when (name) {
      "puck-position" -> {
        val (lng, lat) = position!!
        longitude.retarget(lng, now, delay, duration, wrap = true)
        latitude.retarget(lat, now, delay, duration)
      }
      "puck-bearing" -> bearing.retarget(number(name), now, delay, duration, wrap = true)
      "puck-bearing-visible" -> bearingVisible.retarget(boolean(name), now, delay, duration)
    }
    map.triggerRepaint()
  }

  private fun finish(property: String) {
    when (property) {
      "puck-position" -> {
        longitude.finish()
        latitude.finish()
      }
      "puck-bearing" -> bearing.finish()
      "puck-bearing-visible" -> bearingVisible.finish()
      else -> paints[property]?.finish()
    }
  }

  fun propertyValue(name: String): JsonElement? = property(name)

  /** Whether the puck or the arrow, as the last frame drew them, meets the rectangle. */
  fun hitTest(left: Double, top: Double, right: Double, bottom: Double): Boolean {
    if (lost || removed || context == null || gl.isContextLost() || !visible()) return false
    if (captures.isEmpty()) return false
    if (polygons == null) {
      // Read only on interaction, never on the render path. The feedback keeps the last frame's
      // outlines until the next draw, and every query of that frame shares them.
      val previous = gl.getParameter(gl.COPY_READ_BUFFER_BINDING)
      try {
        gl.bindBuffer(gl.COPY_READ_BUFFER, feedbackBuffer)
        polygons = captures.map { capture ->
          val corners = floatArray(capture.vertices * 4)
          gl.getBufferSubData(gl.COPY_READ_BUFFER, capture.offset, corners)
          val vertices =
            (0 until capture.vertices).map { i ->
              DoubleArray(4) { j -> floatAt(corners, i * 4 + j) }
            }
          puckClipPolygon(vertices, hitWidth, hitHeight)
        }
      } finally {
        gl.bindBuffer(gl.COPY_READ_BUFFER, previous)
      }
    }
    return polygons.orEmpty().any { puckIntersects(it, left, top, right, bottom) }
  }

  private fun visible() = shown && map.getZoom() >= minZoom && map.getZoom() < maxZoom

  fun close() {
    if (removed) return
    removed = true
    subscriptions.forEach { it.cancel() }
    subscriptions = emptyList()
    release(!lost)
  }

  private fun release(delete: Boolean) {
    if (delete && context != null) {
      programs.values.forEach { gl.deleteProgram(it.handle) }
      gl.deleteBuffer(shapeBuffer)
      gl.deleteBuffer(feedbackBuffer)
      gl.deleteTransformFeedback(feedback)
      gl.deleteVertexArray(vao)
    }
    programs.clear()
    vao = null
    shapeBuffer = null
    feedback = null
    feedbackBuffer = null
    feedbackCapacity = 0
    clearCaptures()
    renderedPosition = null
  }

  private fun clearCaptures() {
    captures.clear()
    captureBytes = 0
    polygons = null
  }

  /** One of the shapes the layer draws, as mln-rs's `parts.rs` describes it. */
  private class Part(
    val shape: Int,
    /** 0 at the position, 1 lifted up the screen under pitch, -1 dropped down it. */
    val place: Int,
    /** Logical pixels, or meters on the ground. */
    val radius: Double,
    val inMeters: Boolean = false,
    /** Whether the part turns with the bearing. */
    val turns: Boolean = true,
    /** A disc's border width, in logical pixels or as a share of its radius. */
    val borderWidth: Double = 0.0,
    val borderShare: Boolean = false,
    /** A sector's half width, in radians. */
    val halfWidth: Double = 0.0,
    /** Premultiplied, as the style spec's colors are. */
    val fill: DoubleArray,
    val border: DoubleArray = Transparent,
    /** Whether a query hits the part. */
    val hit: Boolean = false,
  ) {
    val shows =
      (fill[3] > 0 || (border[3] > 0 && borderWidth > 0)) && radius > 0 && radius.isFinite()
  }

  /** The layer's values, sampled once a frame. */
  private inner class Frame(input: CustomRenderMethodInput) {
    private val time = now()
    val zoom = map.getZoom()
    private val globalState = map.getGlobalState()
    val transition = input.defaultProjectionData.projectionTransition
    val globe = transition > 0.0
    private val latitudeLimit = if (globe) 89.999999 else 85.0511287798066
    val lat = latitude.value(time).coerceIn(-latitudeLimit, latitudeLimit)
    val lng = longitude.value(time)
    val bearingRadians = bearing.value(time) * PI / 180

    private fun current(name: String) = paints.getValue(name).value(zoom, time, globalState)

    private fun size(name: String) = current(name)[0].coerceAtLeast(0.0)

    val compensation = current("puck-perspective-compensation")[0].coerceIn(0.0, 1.0)
    val tiltDisplacement = size("puck-tilt-displacement")

    /** The parts that show, from the bottom up. */
    val parts: List<Part> = run {
      val heading = bearingVisible.value(time)
      val halfWidth = current("puck-bearing-accuracy")[0].coerceIn(0.0, 180.0) * PI / 180
      val radius = size("puck-radius")
      val border = size("puck-border-width")
      // The border lies outside the fill.
      val outer = if (radius > 0) radius + border else 0.0
      listOfNotNull(
          Part(
            DiscShape,
            place = 0,
            radius = size("puck-accuracy-radius"),
            inMeters = true,
            turns = false,
            borderWidth = size("puck-accuracy-border-width"),
            fill = current("puck-accuracy-color"),
            border = current("puck-accuracy-border-color"),
          ),
          Part(
              SectorShape,
              place = 0,
              radius = if (halfWidth > 0) size("puck-bearing-accuracy-radius") else 0.0,
              halfWidth = halfWidth,
              fill = current("puck-bearing-accuracy-color"),
            )
            .takeIf { heading },
          Part(
            ShadowShape,
            place = -1,
            radius = size("puck-shadow-radius"),
            fill = current("puck-shadow-color"),
          ),
          Part(
              ArrowShape,
              place = 1,
              radius = size("puck-bearing-radius"),
              fill = current("puck-bearing-arrow-color"),
              hit = true,
            )
            .takeIf { heading },
          Part(
            DiscShape,
            place = 1,
            radius = outer,
            borderWidth = if (outer > 0) border / outer else 0.0,
            borderShare = true,
            fill = current("puck-color"),
            border = current("puck-border-color"),
            hit = true,
          ),
        )
        .filter { it.shows }
    }

    val centerX = (lng + 180) / 360
    val centerY = mercatorY(lat)
    val worldPixels = 512 * 2.0.pow(zoom)
    val width = map.getCanvas().clientWidth.toDouble()
    val height = map.getCanvas().clientHeight.toDouble()

    init {
      renderedPosition =
        Position(if (lng in -180.0..180.0) lng else ((lng + 180) % 360 + 360) % 360 - 180, lat)
      if (
        listOf(latitude, longitude, bearing).any { it.active(time) } ||
          bearingVisible.active(time) ||
          paints.values.any { it.active(time) }
      )
        map.triggerRepaint()
    }
  }

  /** The world copies that the position draws in: those the view shows, and one past each end. */
  private fun worldCopies(frame: Frame): IntRange {
    val nearest = round((map.getCenter().lng - frame.lng) / 360).toInt()
    return when {
      frame.globe -> nearest..nearest
      !map.getRenderWorldCopies() -> {
        val canonical = -floor(frame.centerX).toInt()
        canonical..canonical
      }
      else -> {
        val count = ceil(frame.width / frame.worldPixels).toInt() + 1
        (nearest - count)..(nearest + count)
      }
    }
  }

  /**
   * The ground at the position in one world copy, as mln-rs's `Ground` describes it. World
   * coordinates are Mercator fractions; a part's square is in the 8192 units of the tile of the
   * view's integer zoom that holds the position.
   */
  private inner class TileFrame(frame: Frame, copy: Int, input: CustomRenderMethodInput) {
    private val x = frame.centerX + copy
    private val y = frame.centerY
    private val tileZoom = floor(frame.zoom).toInt().coerceIn(0, 22)
    private val tiles = 2.0.pow(tileZoom)
    private val tileX = floor(x * tiles)
    private val tileY = floor(y * tiles).coerceIn(0.0, tiles - 1)
    private val tileUnitsPerWorld = tiles * 8192
    private val projection =
      input.getProjectionData(
        unsafeJso<CustomProjectionOptions> {
          tileID = unsafeJso {
            wrap = floor(tileX / tiles).toInt()
            canonical = unsafeJso {
              this.x = ((tileX % tiles + tiles) % tiles).toInt()
              y = tileY.toInt()
              z = tileZoom
            }
          }
          applyGlobeMatrix = true
        },
      )
    val mainMatrix = floatCopy(projection.mainMatrix)
    val fallbackMatrix = floatCopy(projection.fallbackMatrix)
    val tileMercatorCoords = floatCopy(projection.tileMercatorCoords)
    val clippingPlane = floatCopy(projection.clippingPlane)
    val projectionTransition = projection.projectionTransition
    private val sine = sin(frame.bearingRadians)
    private val cosine = cos(frame.bearingRadians)

    /** World fractions of a logical pixel of a part's radius. */
    private val pixel: Double
    private val meter = 1 / (2 * PI * EarthRadius * cos(frame.lat * PI / 180))
    private val liftX: Double
    private val liftY: Double
    private val inFront: Boolean

    init {
      val center = map.getCenter()
      // On the globe, a tile unit spans as much at the center's latitude as on Mercator.
      val mapAligned =
        1 + frame.transition * (cos(center.lat * PI / 180) / cos(frame.lat * PI / 180) - 1)
      // How much farther the position is from the camera than the center, which perspective
      // shrinks a part on the screen by.
      val farther =
        if (frame.globe) {
          // The globe draws one copy, near the center. A screen pixel there spans the map's
          // pixels that perspective and the globe's curvature make it.
          val location = LngLat(frame.lng + copy * 360, frame.lat)
          val screen = map.project(location)
          val left =
            map.unproject(
              unsafeJso {
                x = screen.x - 1
                y = screen.y
              },
            )
          val longitudeDelta = ((left.lng - location.lng + 180) % 360 + 360) % 360 - 180
          hypot(longitudeDelta / 360, mercatorY(left.lat) - y) * frame.worldPixels / mapAligned
        } else {
          // On Mercator, clip space's w is the distance along the line of sight.
          fun distance(worldX: Double, worldY: Double): Double {
            val m = projection.mainMatrix
            val tileUnitsX = (worldX * tiles - tileX) * 8192
            val tileUnitsY = (worldY * tiles - tileY) * 8192
            return floatAt(m, 3) * tileUnitsX + floatAt(m, 7) * tileUnitsY + floatAt(m, 15)
          }
          distance(x, y) / distance((center.lng + 180) / 360, mercatorY(center.lat))
        }
      inFront = farther > 0
      // From 0, a size on the ground, to 1, a size on the screen.
      pixel =
        (1 - frame.compensation + farther * frame.compensation) * mapAligned / frame.worldPixels
      // Up the screen is the camera's bearing on the ground, whose y goes south.
      val up = map.getBearing() * PI / 180
      val lift = map.getPitch() * PI / 180 * frame.tiltDisplacement * farther * pixel
      liftX = sin(up) * lift
      liftY = -cos(up) * lift
    }

    /** Whether the position is in front of the camera, where the parts can draw. */
    val valid = inFront && pixel.isFinite() && pixel > 0 && liftX.isFinite() && liftY.isFinite()

    /** Where [part]'s unit square lies: its center, and its x and y axes, in tile units. */
    fun square(part: Part): DoubleArray {
      val centerX = (x + liftX * part.place) * tiles - tileX
      val centerY = (y + liftY * part.place) * tiles - tileY
      val radius = part.radius * (if (part.inMeters) meter else pixel) * tileUnitsPerWorld
      // Turned clockwise on the ground.
      val sin = if (part.turns) sine else 0.0
      val cos = if (part.turns) cosine else 1.0
      return doubleArrayOf(
        centerX * 8192,
        centerY * 8192,
        cos * radius,
        sin * radius,
        -sin * radius,
        cos * radius,
      )
    }
  }

  private fun render(input: CustomRenderMethodInput) {
    renderCount++
    clearCaptures()
    if (!visible()) return
    val frame = Frame(input)
    if (frame.parts.isEmpty()) return
    val tiles = worldCopies(frame).map { TileFrame(frame, it, input) }.filter { it.valid }
    if (vao == null) {
      vao = gl.createVertexArray()
      shapeBuffer = gl.createBuffer()
      feedback = gl.createTransformFeedback()
      feedbackBuffer = gl.createBuffer()
      gl.bindBuffer(gl.ARRAY_BUFFER, shapeBuffer)
      gl.bufferData(gl.ARRAY_BUFFER, floats(ShapeVertices), gl.STATIC_DRAW)
    }
    val program = programs.getOrPut(input.shaderData.variantName) { program(input.shaderData) }
    val oldVao = gl.getParameter(gl.VERTEX_ARRAY_BINDING)
    val oldFeedback = gl.getParameter(gl.TRANSFORM_FEEDBACK_BINDING)
    try {
      gl.bindVertexArray(vao)
      gl.bindBuffer(gl.ARRAY_BUFFER, shapeBuffer)
      gl.enableVertexAttribArray(0)
      gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 8, 0)
      gl.useProgram(program.handle)
      gl.disable(gl.DEPTH_TEST)
      gl.disable(gl.CULL_FACE)
      gl.disable(gl.STENCIL_TEST)
      gl.enable(gl.BLEND)
      gl.blendEquation(gl.FUNC_ADD)
      gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA)
      hitWidth = frame.width
      hitHeight = frame.height
      val pixelRatio = viewportWidth(gl) / frame.width
      reserveCaptures(tiles.size * frame.parts.count { it.hit } * DiscOutlineVertices * 16)
      for (part in frame.parts) {
        val borderWidth = if (part.borderShare) part.borderWidth else part.borderWidth * pixelRatio
        gl.uniform4f(
          program.uniform("u_style"),
          part.shape.toDouble(),
          borderWidth,
          part.halfWidth,
          if (part.borderShare) 1.0 else 0.0,
        )
        color(program, "u_fill", part.fill)
        color(program, "u_border", part.border)
        for (tile in tiles) {
          projection(program, tile)
          val square = tile.square(part)
          gl.uniform2f(program.uniform("u_center"), square[0], square[1])
          gl.uniform2f(program.uniform("u_axis_x"), square[2], square[3])
          gl.uniform2f(program.uniform("u_axis_y"), square[4], square[5])
          gl.uniform1f(program.uniform("u_margin"), PuckMargin)
          gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4)
          if (part.hit) capture(program, part)
        }
      }
    } finally {
      gl.disable(gl.RASTERIZER_DISCARD)
      gl.bindTransformFeedback(gl.TRANSFORM_FEEDBACK, oldFeedback)
      gl.bindBuffer(gl.TRANSFORM_FEEDBACK_BUFFER, null)
      gl.bindVertexArray(oldVao)
    }
  }

  private fun reserveCaptures(capacity: Int) {
    if (capacity <= feedbackCapacity) return
    gl.bindBuffer(gl.TRANSFORM_FEEDBACK_BUFFER, feedbackBuffer)
    gl.bufferData(gl.TRANSFORM_FEEDBACK_BUFFER, capacity, gl.DYNAMIC_READ)
    gl.bindBuffer(gl.TRANSFORM_FEEDBACK_BUFFER, null)
    feedbackCapacity = capacity
  }

  /**
   * Captures where the outline that queries hit lies in clip space, through the shader, so that
   * hits follow the globe and its horizon as the pixels do.
   */
  private fun capture(program: Program, part: Part) {
    val first = if (part.shape == ArrowShape) ArrowOutlineFirst else DiscOutlineFirst
    val count = if (part.shape == ArrowShape) ArrowOutlineVertices else DiscOutlineVertices
    gl.uniform1f(program.uniform("u_margin"), 1.0)
    gl.enable(gl.RASTERIZER_DISCARD)
    gl.bindTransformFeedback(gl.TRANSFORM_FEEDBACK, feedback)
    gl.bindBufferRange(gl.TRANSFORM_FEEDBACK_BUFFER, 0, feedbackBuffer, captureBytes, count * 16)
    gl.beginTransformFeedback(gl.POINTS)
    gl.drawArrays(gl.POINTS, first, count)
    gl.endTransformFeedback()
    gl.bindBufferBase(gl.TRANSFORM_FEEDBACK_BUFFER, 0, null)
    gl.bindTransformFeedback(gl.TRANSFORM_FEEDBACK, null)
    gl.disable(gl.RASTERIZER_DISCARD)
    captures += Capture(captureBytes, count)
    captureBytes += count * 16
  }

  private fun color(program: Program, uniform: String, rgba: DoubleArray) {
    gl.uniform4f(program.uniform(uniform), rgba[0], rgba[1], rgba[2], rgba[3])
  }

  private fun projection(program: Program, tile: TileFrame) {
    gl.uniformMatrix4fv(program.uniform("u_projection_matrix"), false, tile.mainMatrix)
    gl.uniformMatrix4fv(program.uniform("u_projection_fallback_matrix"), false, tile.fallbackMatrix)
    gl.uniform4fv(program.uniform("u_projection_tile_mercator_coords"), tile.tileMercatorCoords)
    gl.uniform4fv(program.uniform("u_projection_clipping_plane"), tile.clippingPlane)
    gl.uniform1f(program.uniform("u_projection_transition"), tile.projectionTransition)
  }

  /** mln-rs's `glsl_es.rs`, with the part's values as uniforms and without terrain. */
  private fun program(data: CustomShaderData): Program {
    fun shader(type: Int, source: String): JsAny? {
      val shader = gl.createShader(type)
      gl.shaderSource(shader, source)
      gl.compileShader(shader)
      check(gl.getShaderParameter(shader, gl.COMPILE_STATUS) == true) {
        gl.getShaderInfoLog(shader).orEmpty()
      }
      return shader
    }
    val vertex =
      shader(
        gl.VERTEX_SHADER,
        """#version 300 es
${data.vertexShaderPrelude}
${data.define}
layout(location=0) in vec2 a_pos;
uniform vec2 u_center;
uniform vec2 u_axis_x;
uniform vec2 u_axis_y;
// How much of the quad lies past the shape's unit square, where its edge fades out.
uniform float u_margin;
// Where the fragment is in the shape's unit square.
out vec2 v_point;
out vec4 v_clip;
void main() {
  vec2 point = a_pos * u_margin;
  gl_Position = projectTile(u_center + u_axis_x * point.x + u_axis_y * point.y);
  v_point = point;
  v_clip = gl_Position;
}
""",
      )
    val fragment =
      shader(
        gl.FRAGMENT_SHADER,
        """#version 300 es
precision highp float;
in vec2 v_point;
// The shape, then a disc's border width, in device pixels or, where w is 1, as a share of its
// radius, and a sector's half width in radians.
uniform vec4 u_style;
uniform vec4 u_fill;
uniform vec4 u_border;
out vec4 fragColor;

vec4 puck_shape() {
  vec2 p = v_point;
  int shape = int(u_style.x + 0.5);
  float radius = length(p);

  // The arrow's signed distance: a triangle's, negative inside.
  vec2 a = vec2(0.0, -1.0);
  vec2 b = vec2(0.39, -0.28);
  vec2 d = vec2(-0.39, -0.28);
  vec2 e0 = b - a;
  vec2 e1 = d - b;
  vec2 e2 = a - d;
  vec2 v0 = p - a;
  vec2 v1 = p - b;
  vec2 v2 = p - d;
  vec2 q0 = v0 - e0 * clamp(dot(v0, e0) / dot(e0, e0), 0.0, 1.0);
  vec2 q1 = v1 - e1 * clamp(dot(v1, e1) / dot(e1, e1), 0.0, 1.0);
  vec2 q2 = v2 - e2 * clamp(dot(v2, e2) / dot(e2, e2), 0.0, 1.0);
  float s = sign(e0.x * e2.y - e0.y * e2.x);
  vec2 q = min(min(vec2(dot(q0, q0), s * (v0.x * e0.y - v0.y * e0.x)),
                   vec2(dot(q1, q1), s * (v1.x * e1.y - v1.y * e1.x))),
                   vec2(dot(q2, q2), s * (v2.x * e2.y - v2.y * e2.x)));
  float arrow = -sqrt(q.x) * sign(q.y);

  // The distance from the edge, in device pixels, so that each edge fades over one, and the
  // angle from north, both with their rates.
  float edge = shape == 3 ? arrow : radius - 1.0;
  float pixel = max(length(vec2(dFdx(edge), dFdy(edge))), 0.000001);
  float pixels = edge / pixel;
  float angle = atan(max(abs(p.x), 0.000001), -p.y);
  float angle_pixel = max(length(vec2(dFdx(angle), dFdy(angle))), 0.000001);
  float inside = 1.0 - smoothstep(-0.5, 0.5, pixels);

  if (shape == 0) {
    // A disc with a border inside its edge.
    float width = u_style.w > 0.0 ? u_style.y / pixel : u_style.y;
    float ring = width > 0.0 ? smoothstep(-width - 0.5, -width + 0.5, pixels) : 0.0;
    return mix(u_fill, u_border, ring) * inside;
  }
  float coverage = 1.0;
  if (shape == 1) {
    // A sector about north, fading outward.
    float half_width = u_style.z;
    if (half_width < 3.1415926) {
      coverage = 1.0 - smoothstep(half_width - angle_pixel, half_width + angle_pixel, angle);
    }
    coverage *= 1.0 - smoothstep(0.0, 1.0, radius);
  } else if (shape == 2) {
    // A soft disc.
    coverage = exp(-3.0 * radius * radius) * (1.0 - smoothstep(0.7, 1.0, radius));
  }
  return u_fill * coverage * inside;
}

void main() {
  fragColor = puck_shape();
}
""",
      )
    val program = gl.createProgram()
    gl.attachShader(program, vertex)
    gl.attachShader(program, fragment)
    gl.transformFeedbackVaryings(program, feedbackVaryings(), gl.INTERLEAVED_ATTRIBS)
    gl.linkProgram(program)
    gl.deleteShader(vertex)
    gl.deleteShader(fragment)
    check(gl.getProgramParameter(program, gl.LINK_STATUS) == true) {
      gl.getProgramInfoLog(program).orEmpty()
    }
    return Program(program)
  }

  private companion object {
    private fun parsePosition(value: JsonElement?): Pair<Double, Double> {
      if (value == null) return 0.0 to 0.0
      val coordinates = (value as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
      val lng = coordinates?.getOrNull(0)
      val lat = coordinates?.getOrNull(1)
      if (coordinates?.size != 2 || lng == null || lat == null) {
        throw StyleMutationException(
          "puck-position must be [longitude, latitude], was $value",
          null,
        )
      }
      return lng to lat
    }
  }
}

/** mln-rs's defaults of the numbers and colors that transition. */
private val PuckPaintDefaults: Map<String, JsonPrimitive> =
  mapOf(
    "puck-bearing-radius" to JsonPrimitive(18),
    "puck-bearing-arrow-color" to JsonPrimitive("white"),
    "puck-bearing-accuracy" to JsonPrimitive(0),
    "puck-bearing-accuracy-radius" to JsonPrimitive(64),
    "puck-bearing-accuracy-color" to JsonPrimitive("rgba(43,138,240,0.3)"),
    "puck-accuracy-radius" to JsonPrimitive(0),
    "puck-accuracy-color" to JsonPrimitive("rgba(43,138,240,0.15)"),
    "puck-accuracy-border-width" to JsonPrimitive(0),
    "puck-accuracy-border-color" to JsonPrimitive("rgba(43,138,240,0.4)"),
    "puck-radius" to JsonPrimitive(8),
    "puck-color" to JsonPrimitive("rgb(43,138,240)"),
    "puck-border-width" to JsonPrimitive(2),
    "puck-border-color" to JsonPrimitive("white"),
    "puck-shadow-radius" to JsonPrimitive(0),
    "puck-shadow-color" to JsonPrimitive("rgba(0,0,0,0.25)"),
    "puck-perspective-compensation" to JsonPrimitive(0.85),
    "puck-tilt-displacement" to JsonPrimitive(0),
  )

/** The style's default transition, in milliseconds. */
private const val DefaultTransitionDuration = 300.0

/** mln-rs's `EARTH_RADIUS_M`, by which it measures the accuracy circle on Mercator. */
private const val EarthRadius = 6378137.0

private const val DiscShape = 0
private const val SectorShape = 1
private const val ShadowShape = 2
private const val ArrowShape = 3

/** How much of a shape's quad lies past its unit square, where its edge fades out. */
private const val PuckMargin = 1.15

private const val DiscOutlineFirst = 4
private const val DiscOutlineVertices = 24
private const val ArrowOutlineFirst = DiscOutlineFirst + DiscOutlineVertices
private const val ArrowOutlineVertices = 3

/**
 * The unit square's corners as a triangle strip, then where queries hit a disc, a polygon inside
 * it, and the arrow's triangle.
 */
private val ShapeVertices: List<Double> =
  listOf(-1.0, -1.0, 1.0, -1.0, -1.0, 1.0, 1.0, 1.0) +
    (0 until DiscOutlineVertices).flatMap { i ->
      val angle = i * 2 * PI / DiscOutlineVertices
      listOf(cos(angle), sin(angle))
    } +
    listOf(0.0, -1.0, 0.39, -0.28, -0.39, -0.28)

private val Transparent = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

private fun now(): Double = js("performance.now()")

private fun floatArray(length: Int): JsAny = js("new Float32Array(length)")

private fun setFloat(values: JsAny, index: Int, value: Double): Unit =
  js("{ values[index] = value }")

private fun floatAt(values: JsAny, index: Int): Double = js("values[index]")

private fun floatCopy(values: JsAny): JsAny = js("new Float32Array(values)")

private fun floats(values: List<Double>): JsAny =
  floatArray(values.size).also { array -> values.forEachIndexed { i, v -> setFloat(array, i, v) } }

private fun feedbackVaryings(): JsAny = js("['v_clip']")

private fun viewportWidth(gl: PuckGl): Double = js("gl.getParameter(gl.VIEWPORT)[2]")

private fun mercatorY(latitude: Double): Double {
  val lat = latitude.coerceIn(-89.999999, 89.999999) * PI / 180
  return (1 - ln(tan(PI / 4 + lat / 2)) / PI) / 2
}
