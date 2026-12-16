package org.maplibre.compose.demoapp

import kotlin.reflect.KMutableProperty0
import org.maplibre.compose.expression.value.EnumType
import org.maplibre.compose.expression.value.EnumValue

/**
 * A named piece of a demo's state, usually one of its panel controls, that a capture script reads
 * and sets. The capture tool sets a [Number] by interpolating between keyframes; it switches a
 * [Toggle] or a [Choice] at each keyframe.
 */
sealed interface DemoParameter {
  /** The name a capture script uses, in lowercase with hyphens, such as `sun-azimuth`. */
  val name: String

  /** A number. A [Number] named [TimeName] is the demo's animation clock; see [TimeName]. */
  class Number(override val name: String, private val property: KMutableProperty0<Float>) :
    DemoParameter {
    var value: Float
      get() = property.get()
      set(value) = property.set(value)
  }

  /** An on or off switch. */
  class Toggle(override val name: String, private val property: KMutableProperty0<Boolean>) :
    DemoParameter {
    var value: Boolean
      get() = property.get()
      set(value) = property.set(value)
  }

  /** One of [options], which a script names case-insensitively. */
  class Choice<T>(
    override val name: String,
    val options: List<T>,
    private val property: KMutableProperty0<T>,
    private val label: (T) -> String,
  ) : DemoParameter {
    var value: String
      get() = label(property.get())
      set(value) {
        property.set(
          requireNotNull(options.firstOrNull { label(it).equals(value, ignoreCase = true) }) {
            "Parameter '$name' has no option '$value'; options: ${options.joinToString { label(it) }}"
          },
        )
      }
  }

  companion object {
    /**
     * The name of the [Number] that holds a demo's animation time in seconds. A negative value
     * animates with the system clock. A capture sets it to the shot's elapsed time, so plugin
     * animations advance in step with the frames, unless the script sets it.
     */
    const val TimeName = "time"

    /** A [Choice] between the entries of an enum, named by their Kotlin names. */
    inline fun <reified E : Enum<E>> choice(name: String, property: KMutableProperty0<E>) =
      Choice(name, enumValues<E>().toList(), property) { it.name }

    /** A [Choice] between the values of a style-spec enum, named by their spec strings. */
    fun <V : EnumValue> choice(name: String, type: EnumType<V>, property: KMutableProperty0<V>) =
      Choice(name, type.entries, property) { it.value }
  }
}
