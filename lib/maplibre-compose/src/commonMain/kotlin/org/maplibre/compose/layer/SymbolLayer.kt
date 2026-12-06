package org.maplibre.compose.layer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.textOffset
import org.maplibre.compose.expression.internal.TextUnitContextExpression
import org.maplibre.compose.expression.internal.UnitConversion
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.DpOffsetValue
import org.maplibre.compose.expression.value.DpPaddingValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.FloatValue
import org.maplibre.compose.expression.value.FormattedValue
import org.maplibre.compose.expression.value.IconPitchAlignment
import org.maplibre.compose.expression.value.IconRotationAlignment
import org.maplibre.compose.expression.value.IconTextFit
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.expression.value.ListValue
import org.maplibre.compose.expression.value.StringValue
import org.maplibre.compose.expression.value.SymbolAnchor
import org.maplibre.compose.expression.value.SymbolHeightAnchor
import org.maplibre.compose.expression.value.SymbolOverlap
import org.maplibre.compose.expression.value.SymbolPlacement
import org.maplibre.compose.expression.value.SymbolZOrder
import org.maplibre.compose.expression.value.TextJustify
import org.maplibre.compose.expression.value.TextPitchAlignment
import org.maplibre.compose.expression.value.TextRotationAlignment
import org.maplibre.compose.expression.value.TextTransform
import org.maplibre.compose.expression.value.TextUnitOffsetValue
import org.maplibre.compose.expression.value.TextUnitValue
import org.maplibre.compose.expression.value.TextVariableAnchorOffsetValue
import org.maplibre.compose.expression.value.TextWritingMode
import org.maplibre.compose.expression.value.TranslateAnchor
import org.maplibre.compose.source.VectorSource
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.style.internal.styleFontScale

private const val AssumedSp = 16f // MapLibre's default text size

@Composable
private fun rememberDpContext() =
  LayerExpressionContext(
    emScale = UnitConversion(const(AssumedSp), styleFontScale()),
    spScale = styleFontScale(),
  )

@Composable
private fun rememberEmContext(textSize: Expression<TextUnitValue>): LayerExpressionContext {
  val textSizeSp =
    remember(textSize) {
      TextUnitContextExpression(textSize, emScale = const(AssumedSp), spScale = const(1f))
    }
  val spScale = remember(textSizeSp) { UnitConversion(const(1f), textSizeSp.cast(), divide = true) }
  return LayerExpressionContext(emScale = const(1f), spScale = spScale)
}

/** Builder for styling and visibility properties of [SymbolLayer]. */
@MapLayerDsl
public class SymbolLayerBuilder internal constructor() : VectorLayerBuilder() {
  /**
   * Sorts features within this layer in ascending order based on this value. Features with a higher
   * sort key will appear above features with a lower sort key. The expression may use feature
   * properties.
   */
  public var sortKey: Expression<FloatValue>? = null

  /** Symbol placement relative to its geometry. */
  public var placement: Expression<SymbolPlacement> = const(SymbolPlacement.Point)

  /**
   * Distance between two symbol anchors.
   *
   * Only applicable when [placement] is [SymbolPlacement.Line].
   */
  public var spacing: Expression<DpValue> = const(250.dp)

  /**
   * If true, the symbols will not cross tile edges to avoid mutual collisions. Recommended in
   * layers that don't have enough padding in the vector tile to prevent collisions, or if it is a
   * point symbol layer placed after a line symbol layer.
   */
  public var avoidEdges: Expression<BooleanValue> = const(false)

  /**
   * Determines whether overlapping symbols in the same layer are rendered in the order that they
   * appear in the data source or by their y-position relative to the viewport. To control the order
   * and prioritization of symbols otherwise, use [sortKey].
   */
  public var zOrder: Expression<SymbolZOrder> = const(SymbolZOrder.Auto)

  /**
   * Height in meters above [heightAnchor] at which the symbol is placed. Only applicable when
   * [placement] is [SymbolPlacement.Point]. The expression may use feature properties.
   */
  public var heightOffset: Expression<FloatValue>? = null

  /**
   * What [heightOffset] is measured from. [SymbolHeightAnchor.Ground] measures from the terrain
   * surface below the symbol, or from zero when terrain is off. [SymbolHeightAnchor.Absolute]
   * measures from sea level and ignores terrain.
   */
  public var heightAnchor: Expression<SymbolHeightAnchor>? = null

  // icon image
  /** Image to use for drawing an image background. The expression may use feature properties. */
  public var iconImage: Expression<ImageValue?>? = null

  // icon colors
  /**
   * The opacity at which the icon will be drawn. A value in the range `[0..1]`. The expression may
   * use feature properties and feature state.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconOpacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [iconOpacity]. Null uses the style's global transition. */
  public var iconOpacityTransition: TransitionOptions? = null

  /**
   * The color of the icon. This can only be used with SDF icons. The expression may use feature
   * properties and feature state.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconColor: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [iconColor]. Null uses the style's global transition. */
  public var iconColorTransition: TransitionOptions? = null

  /**
   * The color of the icon's halo. Icon halos can only be used with SDF icons. The expression may
   * use feature properties and feature state.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconHaloColor: Expression<ColorValue> = const(Color.Transparent)

  /** Timing for changes to [iconHaloColor]. Null uses the style's global transition. */
  public var iconHaloColorTransition: TransitionOptions? = null

  /**
   * Distance of halo to the icon outline. The unit is in dp only for SDF sprites that were created
   * with a blur radius of 8, multiplied by the display density. I.e., the radius needs to be 16
   * for @2x sprites, etc. The expression may use feature properties and feature state.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconHaloWidth: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [iconHaloWidth]. Null uses the style's global transition. */
  public var iconHaloWidthTransition: TransitionOptions? = null

  /**
   * Fade out the halo towards the outside. The expression may use feature properties and feature
   * state.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconHaloBlur: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [iconHaloBlur]. Null uses the style's global transition. */
  public var iconHaloBlurTransition: TransitionOptions? = null

  // icon layout
  /**
   * Scales the original size of the icon by the provided factor. The new pixel size of the image
   * will be the original pixel size multiplied by [iconSize]. 1 is the original size; 3 triples the
   * size of the image. The expression may use feature properties.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconSize: Expression<FloatValue> = const(1f)

  /**
   * In combination with [placement], determines the rotation behavior of icons.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconRotationAlignment: Expression<IconRotationAlignment> =
    const(IconRotationAlignment.Auto)

  /**
   * Orientation of icon when map is pitched.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconPitchAlignment: Expression<IconPitchAlignment> = const(IconPitchAlignment.Auto)

  /**
   * Scales the icon to fit around the associated text.
   *
   * Ignored if not both [iconImage] and [textField] are specified.
   */
  public var iconTextFit: Expression<IconTextFit> = const(IconTextFit.None)

  /**
   * Size of the additional area added to dimensions determined by [iconTextFit]. A negative value
   * shrinks that side.
   *
   * Only applicable when if [iconTextFit] is not [IconTextFit.None]. Ignored if not both
   * [iconImage] and [textField] are specified.
   */
  public var iconTextFitPadding: Expression<DpPaddingValue> = const(DpPadding.Zero)

  /**
   * If true, the icon may be flipped to prevent it from being rendered upside-down.
   *
   * Only applicable if [iconRotationAlignment] is [IconRotationAlignment.Map] and [placement] is
   * either [SymbolPlacement.Line] or [SymbolPlacement.LineCenter].
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconKeepUpright: Expression<BooleanValue> = const(false)

  /**
   * Rotates the icon clockwise by the number in degrees. The expression may use feature properties.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconRotate: Expression<FloatValue> = const(0f)

  // icon anchoring
  /**
   * Part of the icon placed closest to the anchor. The expression may use feature properties.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconAnchor: Expression<SymbolAnchor> = const(SymbolAnchor.Center)

  /**
   * Offset distance of icon from its anchor. Positive values indicate right and down, while
   * negative values indicate left and up. Each component is multiplied by the value of [iconSize]
   * to obtain the final offset in dp. When combined with [iconRotate] the offset will be as if the
   * rotated direction was up. The expression may use feature properties.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconOffset: Expression<DpOffsetValue> = const(DpOffset.Zero)

  // icon collision
  /**
   * Size of additional area round the icon bounding box used for detecting symbol collisions. A
   * negative value shrinks that side. The expression may use feature properties.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconPadding: Expression<DpPaddingValue> = const(DpPadding(2.dp, 2.dp, 2.dp, 2.dp))

  /**
   * If true, the icon will be visible even if it collides with other previously drawn symbols.
   *
   * Ignored if [iconImage] is not specified, overridden by [iconOverlap], if specified.
   */
  public var iconAllowOverlap: Expression<BooleanValue> = const(false)

  /**
   * Controls whether to show an icon when it overlaps other symbols on the map.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconOverlap: Expression<StringValue>? = null

  /**
   * If true, other symbols can be visible even if they collide with the icon.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconIgnorePlacement: Expression<BooleanValue> = const(false)

  /**
   * If true, text will display without their corresponding icons when the icon collides with other
   * symbols and the text does not.
   *
   * Ignored if not both [iconImage] and [textField] are specified.
   */
  public var iconOptional: Expression<BooleanValue> = const(false)

  // icon translate
  /**
   * The geometry's offset relative to the [iconTranslateAnchor]. Negative numbers indicate left and
   * up, respectively.
   *
   * Ignored if [iconImage] is not specified.
   */
  public var iconTranslate: Expression<DpOffsetValue> = const(DpOffset.Zero)

  /** Timing for changes to [iconTranslate]. Null uses the style's global transition. */
  public var iconTranslateTransition: TransitionOptions? = null

  /**
   * Frame of reference for offsetting geometry.
   *
   * Ignored if [iconTranslate] is not set.
   */
  public var iconTranslateAnchor: Expression<TranslateAnchor> = const(TranslateAnchor.Map)

  // text content
  /**
   * Value to use for a text label. Use e.g. `format(const("My label"))` to display the plain string
   * "My label". The expression may use feature properties.
   *
   * The text can also be formatted, employing different colors, fonts, etc., see
   * [format][org.maplibre.compose.expression.dsl.format].
   */
  public var textField: Expression<FormattedValue?> = const("").cast()

  // text glyph colors
  /**
   * The opacity at which the text will be drawn. The expression may use feature properties and
   * feature state.
   *
   * Ignored if [textField] is not specified.
   */
  public var textOpacity: Expression<FloatValue> = const(1f)

  /** Timing for changes to [textOpacity]. Null uses the style's global transition. */
  public var textOpacityTransition: TransitionOptions? = null

  /**
   * The color with which the text will be drawn. The expression may use feature properties and
   * feature state.
   *
   * Ignored if [textField] is not specified.
   */
  public var textColor: Expression<ColorValue> = const(Color.Black)

  /** Timing for changes to [textColor]. Null uses the style's global transition. */
  public var textColorTransition: TransitionOptions? = null

  /**
   * The color of the text's halo, which helps it stand out from backgrounds. The expression may use
   * feature properties and feature state.
   *
   * Ignored if [textField] is not specified.
   */
  public var textHaloColor: Expression<ColorValue> = const(Color.Transparent)

  /** Timing for changes to [textHaloColor]. Null uses the style's global transition. */
  public var textHaloColorTransition: TransitionOptions? = null

  /**
   * Distance of halo to the font outline. Max text halo width is 1/4 of the font-size. The
   * expression may use feature properties and feature state.
   *
   * Ignored if [textField] is not specified.
   */
  public var textHaloWidth: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [textHaloWidth]. Null uses the style's global transition. */
  public var textHaloWidthTransition: TransitionOptions? = null

  /**
   * The halo's fadeout distance towards the outside. The expression may use feature properties and
   * feature state.
   *
   * Ignored if [textField] is not specified.
   */
  public var textHaloBlur: Expression<DpValue> = const(0.dp)

  /** Timing for changes to [textHaloBlur]. Null uses the style's global transition. */
  public var textHaloBlurTransition: TransitionOptions? = null

  // text glyph properties
  /**
   * Font stack to use for displaying text. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textFont: Expression<ListValue<StringValue>> = LayerDefaults.FontNames

  /**
   * Font size in SP or EM relative to 16sp. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   *
   * **Important:** If [textSize] depends on [zoom][org.maplibre.compose.expression.dsl.zoom],
   * define the other text-unit properties ([textLetterSpacing], [textOffset], and so on) in EM
   * units, not SP or DP. SP and DP values depend on the text size, and MapLibre accepts
   * [zoom][org.maplibre.compose.expression.dsl.zoom] only as the input of a top-level
   * [step][org.maplibre.compose.expression.dsl.step] or
   * [interpolate][org.maplibre.compose.expression.dsl.interpolate].
   */
  public var textSize: Expression<TextUnitValue> = const(1.em)

  /** Specifies how to capitalize text. The expression may use feature properties. */
  public var textTransform: Expression<TextTransform> = const(TextTransform.None)

  /**
   * Text tracking amount. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textLetterSpacing: Expression<TextUnitValue> = const(0f.em)

  /**
   * In combination with [placement], determines the rotation behavior of the individual glyphs
   * forming the text.
   *
   * Ignored if [textField] is not specified.
   */
  public var textRotationAlignment: Expression<TextRotationAlignment> =
    const(TextRotationAlignment.Auto)

  /**
   * Orientation of text when map is pitched.
   *
   * Ignored if [textField] is not specified.
   */
  public var textPitchAlignment: Expression<TextPitchAlignment> = const(TextPitchAlignment.Auto)

  /**
   * Maximum angle change in degrees between adjacent characters.
   *
   * Only applicable if [placement] is [SymbolPlacement.Line] or [SymbolPlacement.LineCenter]
   *
   * Ignored if [textField] is not specified.
   */
  public var textMaxAngle: Expression<FloatValue> = const(45f)

  // text paragraph layout
  /**
   * The maximum line width for text wrapping. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textMaxWidth: Expression<TextUnitValue> = const(10f.em)

  /**
   * Text leading value for multi-line text.
   *
   * Ignored if [textField] is not specified.
   */
  public var textLineHeight: Expression<TextUnitValue> = const(1.2f.em)

  /**
   * Text justification options. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textJustify: Expression<TextJustify> = const(TextJustify.Center)

  /**
   * The property allows control over a symbol's orientation. Note that the property values act as a
   * hint, so that a symbol whose language doesn’t support the provided orientation will be laid out
   * in its natural orientation. Example: English point symbol will be rendered horizontally even if
   * array value contains single 'vertical' enum value. The order of elements in an array define
   * priority order for the placement of an orientation variant.
   *
   * Ignored if [textField] is not specified.
   */
  public var textWritingMode: Expression<ListValue<TextWritingMode>>? = null

  /**
   * If true, the text may be flipped vertically to prevent it from being rendered upside-down.
   *
   * Only applicable if [textRotationAlignment] is [TextRotationAlignment.Map] and [placement] is
   * [SymbolPlacement.Line] or [SymbolPlacement.LineCenter]
   *
   * Ignored if [textField] is not specified.
   */
  public var textKeepUpright: Expression<BooleanValue> = const(true)

  /**
   * Rotates the text clockwise. Unit in degrees. The expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textRotate: Expression<FloatValue> = const(0f)

  // text anchoring
  /**
   * Part of the text placed closest to the anchor. The expression may use feature properties.
   *
   * Overridden by [textVariableAnchorOffset].
   *
   * Ignored if [textField] is not specified.
   */
  public var textAnchor: Expression<SymbolAnchor> = const(SymbolAnchor.Center)

  /**
   * Offset distance of text from its anchor in ems. Positive values indicate right and down, while
   * negative values indicate left and up. If used with [textVariableAnchor], input values will be
   * taken as absolute values. Offsets along the x- and y-axis will be applied automatically based
   * on the anchor position. The expression may use feature properties.
   *
   * Use [org.maplibre.compose.expression.dsl.textOffset] with DP arguments for a fixed distance, or
   * SP/EM arguments for a distance that scales with text. See [textSize] for the zoom restriction.
   *
   * Overridden by [textRadialOffset].
   *
   * Ignored if [textField] is not specified.
   */
  public var textOffset: Expression<TextUnitOffsetValue> = textOffset(0f.em, 0f.em)

  /**
   * To increase the chance of placing high-priority labels on the map, you can provide an array of
   * [textAnchor] locations: the renderer will attempt to place the label at each location, in
   * order, before moving onto the next label. Use [textJustify] = [TextJustify.Auto] to choose
   * justification based on anchor position. To apply an offset, use the [textRadialOffset] or the
   * two-dimensional [textOffset].
   *
   * Only applicable if [placement] is [SymbolPlacement.Point].
   *
   * Ignored if [textField] is not specified.
   */
  public var textVariableAnchor: Expression<ListValue<SymbolAnchor>>? = null

  /**
   * Radial offset of text, in the direction of the symbol's anchor. Useful in combination with
   * [textVariableAnchor], which defaults to using the two-dimensional [textOffset] if present. The
   * expression may use feature properties.
   *
   * Ignored if [textField] is not specified.
   */
  public var textRadialOffset: Expression<TextUnitValue> = const(0f.em)

  /**
   * To increase the chance of placing high-priority labels on the map, you can provide an array of
   * [SymbolAnchor] locations, each paired with an offset value. The renderer will attempt to place
   * the label at each location, in order, before moving on to the next location+offset. Use
   * [textJustify] = [TextJustify.Auto] to choose justification based on anchor position. The
   * expression may use feature properties.
   *
   * Each anchor location has a [textOffset] expression in SP, EM, or DP. Positive offset values
   * indicate right and down, while negative values indicate left and up. Anchor locations may
   * repeat, which lets the renderer try multiple offsets for the same anchor.
   *
   * When present, this property takes precedence over [textAnchor], [textVariableAnchor],
   * [textOffset] and [textRadialOffset].
   *
   * Example:
   * ```kt
   * textVariableAnchorOffset(
   *   SymbolAnchor.Top to textOffset(0.em, 4.em),
   *   SymbolAnchor.Left to textOffset(3.em, 0.em),
   *   SymbolAnchor.Bottom to textOffset(1.em, 1.em),
   * )
   * ```
   *
   * When the renderer chooses the top anchor, [0, 4] will be used for [textOffset]; the text will
   * be shifted down by 4 ems. When the renderer chooses the left anchor, [3, 0] will be used for
   * [textOffset]; the text will be shifted right by 3 ems.
   *
   * Ignored if [textField] is not specified.
   */
  public var textVariableAnchorOffset: Expression<TextVariableAnchorOffsetValue>? = null

  // text collision
  /**
   * Size of the additional area in dp around the text bounding box used for detecting symbol
   * collisions.
   *
   * Ignored if [textField] is not specified.
   */
  public var textPadding: Expression<DpValue> = const(2.dp)

  /**
   * If true, the text will be visible even if it collides with other previously drawn symbols.
   *
   * Overridden by [textOverlap].
   *
   * Ignored if [textField] is not specified.
   */
  public var textAllowOverlap: Expression<BooleanValue> = const(false)

  /**
   * Controls whether to show an icon/text when it overlaps other symbols on the map. See
   * [SymbolOverlap][org.maplibre.compose.expression.value.SymbolOverlap]. Overrides
   * [textAllowOverlap].
   *
   * Ignored if [textField] is not specified.
   */
  public var textOverlap: Expression<SymbolOverlap>? = null

  /**
   * If true, other symbols can be visible even if they collide with the text.
   *
   * Ignored if [textField] is not specified.
   */
  public var textIgnorePlacement: Expression<BooleanValue> = const(false)

  /**
   * If true, icons will display without their corresponding text when the text collides with other
   * symbols and the icon does not.
   *
   * Ignored if not both [textField] and [iconImage] are specified.
   */
  public var textOptional: Expression<BooleanValue> = const(false)

  // text translate
  /**
   * Distance that the text's anchor is moved from its original placement in dp. Positive values
   * indicate right and down, while negative values indicate left and up.
   *
   * Ignored if [textField] is not specified.
   */
  public var textTranslate: Expression<DpOffsetValue> = const(DpOffset.Zero)

  /** Timing for changes to [textTranslate]. Null uses the style's global transition. */
  public var textTranslateTransition: TransitionOptions? = null

  /**
   * Controls the frame of reference for [textTranslate].
   *
   * Ignored if [textField] is not specified.
   */
  public var textTranslateAnchor: Expression<TranslateAnchor> = const(TranslateAnchor.Map)
}

/**
 * A symbol layer draws data from the [sourceLayer] in the given [source] as icons and/or text
 * labels.
 *
 * @param id Unique layer name.
 * @param source Vector data source for this layer.
 * @param sourceLayer Layer to use from the given vector tile [source].
 * @param onClick Function to call when any feature in this layer has been clicked.
 * @param onLongClick Called for a touch long press or secondary mouse click on this layer.
 * @param onDoubleClick Called for a double tap or double click on this layer.
 * @param hitPadding Expands tap queries to a square of this radius in dp; zero uses a point.
 * @param block Configures the layer's properties on [SymbolLayerBuilder].
 */
@Composable
@MaplibreComposable
public fun SymbolLayer(
  id: String,
  source: VectorSource,
  sourceLayer: String = "",
  onClick: FeaturesClickHandler? = null,
  onLongClick: FeaturesClickHandler? = null,
  onDoubleClick: FeaturesClickHandler? = null,
  hitPadding: Dp = 0.dp,
  block: SymbolLayerBuilder.() -> Unit = {},
) {
  val config = SymbolLayerBuilder().apply(block)
  // Scaling code will need changes after https://github.com/maplibre/maplibre-native/issues/3057.
  val contextWithDpTextSize = rememberDpContext()
  val contextWithEmTextSize = rememberEmContext(config.textSize)

  Layer(
    id = id,
    source = source,
    type = "symbol",
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  ) {
    root("source-layer", JsonPrimitive(sourceLayer))
    root("minzoom", JsonPrimitive(config.minZoom))
    root("maxzoom", JsonPrimitive(config.maxZoom))
    root("filter", config.filter)
    layout("visibility", JsonPrimitive(if (config.visible) "visible" else "none"))
    layout("symbol-placement", config.placement)
    layout("symbol-spacing", config.spacing)
    layout("symbol-avoid-edges", config.avoidEdges)
    layout("symbol-sort-key", config.sortKey)
    layout("symbol-z-order", config.zOrder)
    layout("symbol-height-offset", config.heightOffset)
    layout("symbol-height-anchor", config.heightAnchor)

    layout("icon-allow-overlap", config.iconAllowOverlap)
    layout("icon-overlap", config.iconOverlap)
    layout("icon-ignore-placement", config.iconIgnorePlacement)
    layout("icon-optional", config.iconOptional)
    layout("icon-rotation-alignment", config.iconRotationAlignment)
    layout("icon-size", config.iconSize)
    layout("icon-text-fit", config.iconTextFit)
    layout("icon-text-fit-padding", config.iconTextFitPadding)
    layout("icon-image", config.iconImage)
    layout("icon-rotate", config.iconRotate)
    layout("icon-padding", config.iconPadding)
    layout("icon-keep-upright", config.iconKeepUpright)
    layout("icon-offset", config.iconOffset)
    layout("icon-anchor", config.iconAnchor)
    layout("icon-pitch-alignment", config.iconPitchAlignment)
    paint("icon-opacity", config.iconOpacity)
    paintTransition("icon-opacity", config.iconOpacityTransition)
    paint("icon-color", config.iconColor)
    paintTransition("icon-color", config.iconColorTransition)
    paint("icon-halo-color", config.iconHaloColor)
    paintTransition("icon-halo-color", config.iconHaloColorTransition)
    paint("icon-halo-width", config.iconHaloWidth)
    paintTransition("icon-halo-width", config.iconHaloWidthTransition)
    paint("icon-halo-blur", config.iconHaloBlur)
    paintTransition("icon-halo-blur", config.iconHaloBlurTransition)
    paint("icon-translate", config.iconTranslate)
    paintTransition("icon-translate", config.iconTranslateTransition)
    paint("icon-translate-anchor", config.iconTranslateAnchor)

    layout("text-pitch-alignment", config.textPitchAlignment)
    layout("text-rotation-alignment", config.textRotationAlignment)
    layout("text-field", config.textField)
    layout("text-font", config.textFont)
    layout("text-size", config.textSize, units = contextWithDpTextSize)
    layout("text-max-width", config.textMaxWidth, units = contextWithEmTextSize)
    layout("text-line-height", config.textLineHeight, units = contextWithEmTextSize)
    layout("text-letter-spacing", config.textLetterSpacing, units = contextWithEmTextSize)
    layout("text-justify", config.textJustify)
    layout("text-radial-offset", config.textRadialOffset, units = contextWithEmTextSize)
    layout("text-variable-anchor", config.textVariableAnchor)
    layout(
      "text-variable-anchor-offset",
      config.textVariableAnchorOffset,
      units = contextWithEmTextSize,
    )
    layout("text-anchor", config.textAnchor)
    layout("text-max-angle", config.textMaxAngle)
    layout("text-writing-mode", config.textWritingMode)
    layout("text-rotate", config.textRotate)
    layout("text-padding", config.textPadding)
    layout("text-keep-upright", config.textKeepUpright)
    layout("text-transform", config.textTransform)
    layout("text-offset", config.textOffset, units = contextWithEmTextSize)
    layout("text-allow-overlap", config.textAllowOverlap)
    layout("text-overlap", config.textOverlap)
    layout("text-ignore-placement", config.textIgnorePlacement)
    layout("text-optional", config.textOptional)
    paint("text-opacity", config.textOpacity)
    paintTransition("text-opacity", config.textOpacityTransition)
    paint("text-color", config.textColor)
    paintTransition("text-color", config.textColorTransition)
    paint("text-halo-color", config.textHaloColor)
    paintTransition("text-halo-color", config.textHaloColorTransition)
    paint("text-halo-width", config.textHaloWidth)
    paintTransition("text-halo-width", config.textHaloWidthTransition)
    paint("text-halo-blur", config.textHaloBlur)
    paintTransition("text-halo-blur", config.textHaloBlurTransition)
    paint("text-translate", config.textTranslate)
    paintTransition("text-translate", config.textTranslateTransition)
    paint("text-translate-anchor", config.textTranslateAnchor)
  }
}
