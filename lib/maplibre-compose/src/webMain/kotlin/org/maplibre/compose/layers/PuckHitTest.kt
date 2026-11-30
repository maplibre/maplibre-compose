package org.maplibre.compose.layers

internal data class PuckPoint(val x: Double, val y: Double)

/**
 * Clips a convex polygon of clip-space [vertices] to the viewport and the globe horizon, and
 * returns where what is left shows on a [width] by [height] screen.
 */
internal fun puckClipPolygon(
  vertices: List<DoubleArray>,
  width: Double,
  height: Double,
): List<PuckPoint> {
  var polygon = vertices
  val planes: List<(DoubleArray) -> Double> =
    listOf(
      { it[3] + it[0] },
      { it[3] - it[0] },
      { it[3] + it[1] },
      { it[3] - it[1] },
      { it[3] + it[2] },
      { it[3] - it[2] },
      { it[3] - 1e-9 },
    )
  for (distance in planes) {
    val output = mutableListOf<DoubleArray>()
    if (polygon.isEmpty()) return emptyList()
    var previous = polygon.last()
    var pd = distance(previous)
    for (current in polygon) {
      val cd = distance(current)
      if ((pd >= 0) != (cd >= 0)) {
        val t = pd / (pd - cd)
        output += DoubleArray(4) { previous[it] + (current[it] - previous[it]) * t }
      }
      if (cd >= 0) output += current
      previous = current
      pd = cd
    }
    polygon = output
  }
  return polygon.map {
    PuckPoint((it[0] / it[3] + 1) * width / 2, (1 - it[1] / it[3]) * height / 2)
  }
}

/** Separating-axis test, including degenerate point queries and padded rectangular queries. */
internal fun puckIntersects(
  polygon: List<PuckPoint>,
  left: Double,
  top: Double,
  right: Double,
  bottom: Double,
): Boolean {
  if (polygon.size < 3) return false
  val box =
    listOf(
      PuckPoint(left, top),
      PuckPoint(right, top),
      PuckPoint(right, bottom),
      PuckPoint(left, bottom),
    )
  val axes = mutableListOf(PuckPoint(1.0, 0.0), PuckPoint(0.0, 1.0))
  polygon.indices.forEach { i ->
    val a = polygon[i]
    val b = polygon[(i + 1) % polygon.size]
    axes += PuckPoint(a.y - b.y, b.x - a.x)
  }
  return axes.all { axis ->
    val p = polygon.map { it.x * axis.x + it.y * axis.y }
    val q = box.map { it.x * axis.x + it.y * axis.y }
    p.max() >= q.min() && q.max() >= p.min()
  }
}
