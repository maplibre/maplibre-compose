package org.maplibre.compose.camera

import androidx.compose.ui.graphics.TransformOrigin
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable private data class SerializedFocus(val x: Float = 0.5f, val y: Float = 0.5f)

/** Writes a camera focus as its `x` and `y` fractions. */
internal object CameraFocusSerializer : KSerializer<TransformOrigin> {
  override val descriptor: SerialDescriptor = SerializedFocus.serializer().descriptor

  override fun serialize(encoder: Encoder, value: TransformOrigin) {
    encoder.encodeSerializableValue(
      SerializedFocus.serializer(),
      SerializedFocus(value.pivotFractionX, value.pivotFractionY),
    )
  }

  override fun deserialize(decoder: Decoder): TransformOrigin {
    val value = decoder.decodeSerializableValue(SerializedFocus.serializer())
    return TransformOrigin(value.x, value.y)
  }
}

/** Rejects a focus outside the visible area. */
internal fun requireFocusInside(focus: TransformOrigin) {
  require(focus.pivotFractionX in 0f..1f && focus.pivotFractionY in 0f..1f) {
    "Focus fractions must be in 0..1, was $focus"
  }
}
