package org.maplibre.compose.style

import org.maplibre.compose.map.rememberMapState

/** Style-level commands for a [MapStyleState] whose base style and options are not declared. */
public class MutableMapStyleState internal constructor(private val style: MapStyleState) {
  /**
   * Loads a new base style and replaces the current generation's resources.
   *
   * Setting it throws [IllegalStateException] when [rememberMapState] declares the base style.
   */
  public var baseStyle: BaseStyle
    get() = style.baseStyle
    set(value) {
      // The message leaves out the value: a style URL or JSON can contain an access token.
      check(!style.baseStyleDeclared) { "The base style is declared by rememberMapState" }
      style.updateBaseStyle(value)
    }

  /**
   * Updates the declarative style-root overrides applied on top of the base style.
   *
   * Setting it throws [IllegalStateException] when [rememberMapState] declares the style options.
   */
  public var styleOptions: StyleOptions
    get() = style.styleOptions
    set(value) {
      check(!style.styleOptionsDeclared) { "StyleOptions are declared by rememberMapState" }
      style.updateStyleOptions(value)
    }

  override fun toString(): String = "MutableMapStyleState(style=$style)"
}
