package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.Dp
import kotlin.time.Duration

internal fun requireFinite(value: Double, name: String) {
  require(value.isFinite()) { "$name must be finite, was $value" }
}

internal fun requireNonnegativeFinite(value: Double, name: String) {
  require(value.isFinite() && value >= 0.0) { "$name must be finite and nonnegative, was $value" }
}

internal fun requireNonnegativeFinite(value: Dp, name: String) {
  require(value.value.isFinite() && value.value >= 0f) {
    "$name must be finite and nonnegative, was $value"
  }
}

internal fun requireNonnegativeFinite(value: Duration, name: String) {
  require(value.isFinite() && !value.isNegative()) {
    "$name must be finite and nonnegative, was $value"
  }
}
