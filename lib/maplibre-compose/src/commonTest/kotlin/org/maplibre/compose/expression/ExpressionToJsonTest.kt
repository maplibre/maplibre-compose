package org.maplibre.compose.expression

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import org.maplibre.compose.expression.dsl.Feature
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.image
import org.maplibre.compose.expression.dsl.textOffset
import org.maplibre.compose.map.FakeImageBitmap

class ExpressionToJsonTest {
  @Test
  fun encodes_a_filter_without_a_map() {
    assertEquals(
      Json.parseToJsonElement("""["==",["string",["get","kind"]],"park"]"""),
      (Feature["kind"].asString() eq const("park")).toJson(),
    )
  }

  @Test
  fun encodes_images_named_by_a_string() {
    assertEquals(
      Json.parseToJsonElement("""["image","marker"]"""),
      image("marker").toJson(),
    )
  }

  @Test
  fun rejects_values_that_a_map_resolves() {
    assertFailsWith<IllegalArgumentException> { const(12.sp).toJson() }
    assertFailsWith<IllegalArgumentException> { textOffset(1.dp, 2.dp).toJson() }
    assertFailsWith<IllegalArgumentException> { image(FakeImageBitmap(1, 1)).toJson() }
  }
}
