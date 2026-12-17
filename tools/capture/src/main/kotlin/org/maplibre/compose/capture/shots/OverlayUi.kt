package org.maplibre.compose.capture.shots

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface

internal enum class CalloutIcon {
  Ferry,
  Mountain,
}

internal enum class AttributionAlign {
  Left,
  Center,
  Right,
}

private data class MaterialCalloutKey(
  val title: String,
  val subtitle: String,
  val icon: CalloutIcon,
  val containerArgb: Int,
  val onContainerArgb: Int,
  val densityKey: Int,
)

private val MaterialCalloutCache = ConcurrentHashMap<MaterialCalloutKey, ImageBitmap>()

private val BoldTypeface: Typeface? by lazy { resolveTypeface(FontStyle.BOLD) }
private val RegularTypeface: Typeface? by lazy { resolveTypeface(FontStyle.NORMAL) }
private val AttributionFont: Font by lazy { Font(RegularTypeface, 9.5f) }

private fun resolveTypeface(style: FontStyle): Typeface? {
  val fontMgr = FontMgr.default
  return fontMgr.matchFamilyStyle("Roboto", style)
    ?: fontMgr.matchFamilyStyle("SF Pro Text", style)
    ?: fontMgr.matchFamilyStyle("Helvetica Neue", style)
    ?: fontMgr.matchFamilyStyle(null, style)
}

internal fun cachedMaterialCallout(
  title: String,
  subtitle: String,
  icon: CalloutIcon,
  containerArgb: Int,
  onContainerArgb: Int,
  density: Float,
): ImageBitmap =
  MaterialCalloutCache.computeIfAbsent(
    MaterialCalloutKey(
      title,
      subtitle,
      icon,
      containerArgb,
      onContainerArgb,
      (density * 100).roundToInt(),
    ),
  ) {
    drawMaterialCalloutBitmap(title, subtitle, icon, containerArgb, onContainerArgb, density)
  }

/**
 * Draws a density-scaled Material 3 elevated card callout (`surfaceContainerLowest` `#FFFBFE`, soft
 * ambient shadow, tonal `primaryContainer` circular icon badge, `onSurface`/`onSurfaceVariant`
 * typography) anchored to a map symbol point.
 */
private fun drawMaterialCalloutBitmap(
  title: String,
  subtitle: String,
  icon: CalloutIcon,
  containerArgb: Int,
  onContainerArgb: Int,
  density: Float,
): ImageBitmap {
  val dpW = 192f
  val dpH = 74f
  val width = (dpW * density).roundToInt().coerceAtLeast(1)
  val height = (dpH * density).roundToInt().coerceAtLeast(1)

  return Surface.makeRasterN32Premul(width, height).use { surface ->
    val canvas = surface.canvas
    canvas.scale(density, density)

    val cardLeft = 10f
    val cardTop = 8f
    val cardW = dpW - 20f
    val cardH = 50f
    val radius = 16f

    val titleFont = Font(BoldTypeface, 13.5f)
    val subFont = Font(RegularTypeface, 11f)
    val cardRect = RRect.makeXYWH(cardLeft, cardTop, cardW, cardH, radius)

    val shadowPaint =
      Paint().apply {
        isAntiAlias = true
        color = 0x301D1B20
        maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, 4.5f)
      }
    val cardPaint =
      Paint().apply {
        isAntiAlias = true
        color = 0xFCFFFBFE.toInt()
      }
    val outlinePaint =
      Paint().apply {
        isAntiAlias = true
        mode = PaintMode.STROKE
        strokeWidth = 1f
        color = 0xAACAC4D0.toInt()
      }
    val containerPaint =
      Paint().apply {
        isAntiAlias = true
        color = containerArgb
      }
    val glyphPaint =
      Paint().apply {
        isAntiAlias = true
        color = onContainerArgb
      }
    val titlePaint =
      Paint().apply {
        isAntiAlias = true
        color = 0xFF1D1B20.toInt()
      }
    val subPaint =
      Paint().apply {
        isAntiAlias = true
        color = 0xFF49454F.toInt()
      }

    val cx = dpW / 2f
    val pointerY = cardTop + cardH

    // Shadow under card and downward pointer
    canvas.drawRRect(RRect.makeXYWH(cardLeft, cardTop + 2.5f, cardW, cardH, radius), shadowPaint)
    canvas.save()
    canvas.translate(cx, pointerY + 1.5f)
    canvas.rotate(45f)
    canvas.drawRect(Rect.makeXYWH(-5f, -5f, 10f, 10f), shadowPaint)
    canvas.restore()

    // Pointer diamond and elevated card surface
    canvas.save()
    canvas.translate(cx, pointerY)
    canvas.rotate(45f)
    canvas.drawRect(Rect.makeXYWH(-5.5f, -5.5f, 11f, 11f), cardPaint)
    canvas.drawRect(Rect.makeXYWH(-5.5f, -5.5f, 11f, 11f), outlinePaint)
    canvas.restore()
    canvas.drawRRect(cardRect, cardPaint)
    canvas.drawRRect(cardRect, outlinePaint)
    canvas.drawRect(Rect.makeXYWH(cx - 9f, pointerY - 4f, 18f, 4.5f), cardPaint)

    // Material 3 tonal primaryContainer icon circle
    val badgeCx = cardLeft + 25f
    val badgeCy = cardTop + cardH / 2f
    canvas.drawCircle(badgeCx, badgeCy, 15.5f, containerPaint)

    when (icon) {
      CalloutIcon.Ferry -> {
        canvas.drawRRect(RRect.makeXYWH(badgeCx - 5.5f, badgeCy - 6.5f, 11f, 6f, 2f), glyphPaint)
        canvas.drawRRect(RRect.makeXYWH(badgeCx - 8.5f, badgeCy - 0.5f, 17f, 4.5f, 2f), glyphPaint)
        canvas.drawRRect(RRect.makeXYWH(badgeCx - 6.5f, badgeCy + 5.5f, 13f, 2f, 1f), glyphPaint)
      }
      CalloutIcon.Mountain -> {
        canvas.save()
        canvas.translate(badgeCx - 1.5f, badgeCy + 4.5f)
        canvas.rotate(45f)
        canvas.drawRect(Rect.makeXYWH(-6.5f, -6.5f, 6.5f, 6.5f), glyphPaint)
        canvas.restore()
        canvas.save()
        canvas.translate(badgeCx + 4.5f, badgeCy + 4.5f)
        canvas.rotate(45f)
        canvas.drawRect(Rect.makeXYWH(-4.5f, -4.5f, 4.5f, 4.5f), glyphPaint)
        canvas.restore()
        canvas.drawRect(Rect.makeXYWH(badgeCx - 9f, badgeCy + 4f, 18f, 3f), containerPaint)
        canvas.drawRRect(RRect.makeXYWH(badgeCx - 8f, badgeCy + 4f, 16f, 2f, 1f), glyphPaint)
      }
    }

    val textX = badgeCx + 22f
    canvas.drawString(title, textX, cardTop + 22.5f, titleFont, titlePaint)
    canvas.drawString(subtitle, textX, cardTop + 38.5f, subFont, subPaint)

    surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
  }
}

/**
 * Draws a frosted Material 3 attribution pill along the bottom edge so rendered videos carry source
 * credits for OpenStreetMap, OpenFreeMap, VersaTiles, Protomaps, Open Landmarks, and USGS.
 */
internal fun drawAttributionPill(
  canvas: SkiaCanvas,
  widthPx: Int,
  heightPx: Int,
  density: Float,
  text: String,
  dark: Boolean = false,
  darkWeight: Float = if (dark) 1f else 0f,
  align: AttributionAlign = AttributionAlign.Right,
) {
  canvas.save()
  canvas.scale(density, density)
  val w = widthPx / density
  val h = heightPx / density

  val textW = AttributionFont.measureTextWidth(text)
  val padX = 9f
  val pillH = 20f
  val pillW = textW + padX * 2f
  val margin = 12f
  val left =
    when (align) {
      AttributionAlign.Left -> margin
      AttributionAlign.Center -> (w - pillW) / 2f
      AttributionAlign.Right -> w - margin - pillW
    }
  val top = h - margin - pillH
  val rect = RRect.makeXYWH(left, top, pillW, pillH, pillH / 2f)

  val k = darkWeight.coerceIn(0f, 1f)
  val bgPaint =
    Paint().apply {
      isAntiAlias = true
      color = lerpArgb(0xDCF7F2FA.toInt(), 0xB81D1B20.toInt(), k)
    }
  val borderPaint =
    Paint().apply {
      isAntiAlias = true
      mode = PaintMode.STROKE
      strokeWidth = 0.75f
      color = lerpArgb(0x99CAC4D0.toInt(), 0x8049454F.toInt(), k)
    }
  val textPaint =
    Paint().apply {
      isAntiAlias = true
      color = lerpArgb(0xFF49454F.toInt(), 0xFFE6E0E9.toInt(), k)
    }

  canvas.drawRRect(rect, bgPaint)
  canvas.drawRRect(rect, borderPaint)
  canvas.drawString(text, left + padX, top + 13.5f, AttributionFont, textPaint)
  canvas.restore()
}

private fun lerpArgb(a: Int, b: Int, t: Float): Int {
  val aA = (a ushr 24) and 0xFF
  val aR = (a ushr 16) and 0xFF
  val aG = (a ushr 8) and 0xFF
  val aB = a and 0xFF
  val bA = (b ushr 24) and 0xFF
  val bR = (b ushr 16) and 0xFF
  val bG = (b ushr 8) and 0xFF
  val bB = b and 0xFF
  val rA = (aA + (bA - aA) * t).roundToInt().coerceIn(0, 255)
  val rR = (aR + (bR - aR) * t).roundToInt().coerceIn(0, 255)
  val rG = (aG + (bG - aG) * t).roundToInt().coerceIn(0, 255)
  val rB = (aB + (bB - aB) * t).roundToInt().coerceIn(0, 255)
  return (rA shl 24) or (rR shl 16) or (rG shl 8) or rB
}
