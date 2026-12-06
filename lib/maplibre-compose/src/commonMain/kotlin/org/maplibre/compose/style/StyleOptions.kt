package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyNullableBoolean
import kotlinx.serialization.json.JsonElement
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.map.MapOptionsDsl
import org.maplibre.compose.style.internal.InternalGlobalStatePrefix

/**
 * Declarative overrides for the style's root properties.
 *
 * Every nullable property defaults to `null`, which leaves the base style's value in place (and
 * allows imperative writes on [MapStyleState]). Setting a non-null value applies that override
 * across base-style reloads and restores the base style's value if later set back to `null`. Use
 * [Sky.None] or [Terrain.None] to explicitly clear a sky or terrain declared by the base style.
 *
 * Keys present in [globalState] are applied across base-style reloads, restored to their base-style
 * defaults when removed from the map, and blocked from imperative writes on
 * [MapStyleState.globalState]. Keys absent from [globalState] remain freely writable via
 * [MapStyleState.globalState].
 *
 * @property projection Map projection override, or `null` to inherit from the base style.
 * @property terrain 3D terrain override (or [Terrain.None] to disable), or `null` to inherit from
 *   the base style.
 * @property sky Sky, fog, and globe atmosphere override (or [Sky.None] to disable), or `null` to
 *   inherit from the base style.
 * @property light Global light source override, or `null` to inherit from the base style.
 * @property transition Global paint-property transition override, or `null` to inherit from the
 *   base style. Scaled by the platform's animator duration scale.
 * @property placementTransitions Whether symbol placement changes cross-fade, or `null` to inherit
 *   from the base style.
 * @property globalState Global expression state overrides keyed by property name. Names beginning
 *   with `maplibre-compose:` are reserved.
 */
@Immutable
public data class StyleOptions
private constructor(
  public val projection: Projection?,
  public val terrain: Terrain?,
  public val sky: Sky?,
  public val light: Light?,
  public val transition: TransitionOptions?,
  @property:IntentionallyNullableBoolean(
    reason = ExemptionReason.API_DESIGN,
    description = "Null inherits the base style's placement transition setting.",
  )
  public val placementTransitions: Boolean?,
  public val globalState: Map<String, JsonElement>,
) {
  init {
    for (name in globalState.keys) {
      require(!name.startsWith(InternalGlobalStatePrefix)) {
        "Global-state names beginning with '$InternalGlobalStatePrefix' are reserved, was '$name'"
      }
    }
  }

  private constructor(
    builder: Builder,
  ) : this(
    projection = builder.projection,
    terrain = builder.terrain,
    sky = builder.sky,
    light = builder.light,
    transition = builder.transition,
    placementTransitions = builder.placementTransitions,
    globalState = builder.globalState.toMap(),
  )

  /** Builds a [StyleOptions] starting from [from] and applying [block]. */
  public constructor(
    from: StyleOptions = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  override fun toString(): String =
    formatToString(
      "StyleOptions",
      "projection" to projection,
      "terrain" to terrain,
      "sky" to sky,
      "light" to light,
      "transition" to transition,
      "placementTransitions" to placementTransitions,
      "globalState" to globalState,
    )

  /** Mutable builder for [StyleOptions]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: StyleOptions?) {
    /** See [StyleOptions.projection]. */
    public var projection: Projection? = from?.projection

    /** See [StyleOptions.terrain]. */
    public var terrain: Terrain? = from?.terrain

    /** See [StyleOptions.sky]. */
    public var sky: Sky? = from?.sky

    /** See [StyleOptions.light]. */
    public var light: Light? = from?.light

    /** See [StyleOptions.transition]. */
    public var transition: TransitionOptions? = from?.transition

    /** See [StyleOptions.placementTransitions]. */
    @property:IntentionallyNullableBoolean(
      reason = ExemptionReason.API_DESIGN,
      description = "Null inherits the base style's placement transition setting.",
    )
    public var placementTransitions: Boolean? = from?.placementTransitions

    /** See [StyleOptions.globalState]. */
    public var globalState: Map<String, JsonElement> = from?.globalState.orEmpty()
  }

  public companion object {
    /** No style-root overrides: everything inherits from the base style. */
    public val Standard: StyleOptions = StyleOptions(Builder(from = null))
  }
}
