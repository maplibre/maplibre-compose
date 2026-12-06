package org.maplibre.compose.expression.dsl

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertFailsWith
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.internal.ExpressionContext

class TextOffsetTest {
  @Test
  fun text_offsets_require_matching_units() {
    assertFailsWith<IllegalArgumentException> { textOffset(1.sp, 1.em) }
  }

  @Test
  fun dp_offsets_require_specified_values_and_a_text_compilation_context() {
    assertFailsWith<IllegalArgumentException> { textOffset(Dp.Unspecified, 1.dp) }
    assertFailsWith<IllegalArgumentException> { textOffset(1.dp, Dp.Unspecified) }
    assertFailsWith<IllegalArgumentException> {
      textOffset(0.dp, 12.dp).compile(ExpressionContext.None)
    }
  }
}
