package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.BearingLimit
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.camera.CubicBezier
import org.maplibre.compose.camera.DpPadding
import org.maplibre.compose.camera.NorthDirection
import org.maplibre.compose.camera.PitchLimit
import org.maplibre.compose.camera.Pole
import org.maplibre.compose.camera.ProjectedPosition
import org.maplibre.compose.camera.UnspecifiedBearingLimit
import org.maplibre.compose.camera.UnspecifiedCameraProjection
import org.maplibre.compose.camera.UnspecifiedPitchLimit
import org.maplibre.compose.interaction.GestureElasticity
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.GlobePanMode
import org.maplibre.compose.interaction.UnspecifiedGlobePanMode
import org.maplibre.nativeffi.AxisElasticity as FfiAxisElasticity
import org.maplibre.nativeffi.BearingLimit as FfiBearingLimit
import org.maplibre.nativeffi.BearingLimitLockedBelow
import org.maplibre.nativeffi.Camera
import org.maplibre.nativeffi.CameraElasticity as FfiCameraElasticity
import org.maplibre.nativeffi.CameraFitOptions
import org.maplibre.nativeffi.CameraOptions
import org.maplibre.nativeffi.CameraProjection as FfiCameraProjection
import org.maplibre.nativeffi.EdgeInsets
import org.maplibre.nativeffi.Focus
import org.maplibre.nativeffi.GlobePanMode as FfiGlobePanMode
import org.maplibre.nativeffi.LatLng
import org.maplibre.nativeffi.LatLngBounds
import org.maplibre.nativeffi.NorthDirection as FfiNorthDirection
import org.maplibre.nativeffi.ObliqueProjection
import org.maplibre.nativeffi.PitchLimit as FfiPitchLimit
import org.maplibre.nativeffi.PitchLimitCurve
import org.maplibre.nativeffi.Pole as FfiPole
import org.maplibre.nativeffi.ProjectedPoint
import org.maplibre.nativeffi.ScreenPoint
import org.maplibre.nativeffi.UnitBezier
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

// MapLibre Native works in logical pixels, the same units as Compose's dp, so these conversions are
// unit-preserving; scaling by density here would double-apply it on a HiDPI display.

internal fun LatLng.toPosition(): Position = Position(longitude = longitude, latitude = latitude)

internal fun Position.toLatLng(): LatLng = LatLng(latitude = latitude, longitude = longitude)

internal fun ScreenPoint.toDpOffset(): DpOffset = DpOffset(x.dp, y.dp)

internal fun ProjectedPoint.toProjectedPosition(): ProjectedPosition =
  ProjectedPosition(
    offset = point.toDpOffset(),
    isInFront = cameraDistance > 0,
    isOccluded = occluded,
  )

internal fun DpOffset.toScreenPoint(): ScreenPoint =
  ScreenPoint(x = x.value.toDouble(), y = y.value.toDouble())

internal fun LatLngBounds.toBoundingBox(): BoundingBox =
  BoundingBox(southwest = southwest.toPosition(), northeast = northeast.toPosition())

internal fun BoundingBox.toLatLngBounds(): LatLngBounds =
  LatLngBounds(
    southwest = southwest.toLatLng(),
    northeast =
      LatLng(
        latitude = north,
        longitude = if (east < west) east + 360.0 else east,
      ),
  )

/** The camera position of these options. */
internal fun CameraOptions.toCameraPosition(): CameraPosition =
  CameraPosition(
    center = center?.toPosition() ?: Position(0.0, 0.0),
    zoom = zoom ?: 0.0,
    bearing = bearing ?: 0.0,
    pitch = pitch ?: 0.0,
    focus = focus?.toTransformOrigin() ?: TransformOrigin.Center,
  )

/** A published camera has every field; no defaults need to be supplied by Compose. */
internal fun Camera.toCameraPosition(): CameraPosition =
  CameraPosition(
    center = center.toPosition(),
    zoom = zoom,
    bearing = bearing,
    pitch = pitch,
    focus = focus.toTransformOrigin(),
  )

internal fun CameraPosition.toCameraOptions(): CameraOptions =
  CameraOptions(
    center = center.toLatLng(),
    zoom = zoom,
    bearing = bearing,
    pitch = pitch,
    focus = focus.toFfi(),
  )

internal fun CameraUpdate.toCameraOptions(): CameraOptions =
  CameraOptions(
    center = center?.toLatLng(),
    zoom = zoom,
    bearing = bearing,
    pitch = pitch,
    focus = focus?.toFfi(),
  )

internal fun TransformOrigin.toFfi(): Focus =
  Focus(pivotFractionX.toDouble(), pivotFractionY.toDouble())

/** Rounding in the engine can leave a fraction just outside `0..1`. */
internal fun Focus.toTransformOrigin(): TransformOrigin =
  TransformOrigin(x.toFloat().coerceIn(0f, 1f), y.toFloat().coerceIn(0f, 1f))

internal fun DpPadding.toEdgeInsets(): EdgeInsets =
  EdgeInsets(
    top = top.value.toDouble(),
    left = left.value.toDouble(),
    bottom = bottom.value.toDouble(),
    right = right.value.toDouble(),
  )

internal fun EdgeInsets.toDpPadding(): DpPadding =
  DpPadding(left = left.dp, top = top.dp, right = right.dp, bottom = bottom.dp)

internal fun CubicBezier.toUnitBezier(): UnitBezier = UnitBezier(x1, y1, x2, y2)

@OptIn(ExperimentalMaplibreComposeApi::class)
internal fun CameraProjection.toFfi(): FfiCameraProjection =
  when (this) {
    CameraProjection.Perspective -> FfiCameraProjection.Perspective
    is CameraProjection.Oblique ->
      FfiCameraProjection.Oblique(ObliqueProjection(ScreenPoint(heightOffsetX, heightOffsetY)))
    UnspecifiedCameraProjection -> error("UnspecifiedCameraProjection is not valid")
  }

internal fun PitchLimit.toFfi(): FfiPitchLimit =
  when (this) {
    is PitchLimit.Fixed -> FfiPitchLimit.Fixed(maxPitch)
    is PitchLimit.Curve ->
      FfiPitchLimit.Curve(
        PitchLimitCurve(
          lowZoom = lowZoom,
          highZoom = highZoom,
          lowPitch = lowPitch,
          highPitch = highPitch,
          curve = easing.toUnitBezier(),
        ),
      )
    UnspecifiedPitchLimit -> error("UnspecifiedPitchLimit is not valid")
  }

internal fun BearingLimit.toFfi(): FfiBearingLimit =
  when (this) {
    BearingLimit.Free -> FfiBearingLimit.Free
    is BearingLimit.Locked -> FfiBearingLimit.Locked(bearing)
    is BearingLimit.LockedBelow ->
      FfiBearingLimit.LockedBelow(BearingLimitLockedBelow(minZoom = minZoom, bearing = bearing))
    UnspecifiedBearingLimit -> error("UnspecifiedBearingLimit is not valid")
  }

internal fun GlobePanMode.toFfi(): FfiGlobePanMode =
  when (this) {
    GlobePanMode.Turntable -> FfiGlobePanMode.TURNTABLE
    GlobePanMode.Trackball -> FfiGlobePanMode.TRACKBALL
    UnspecifiedGlobePanMode -> error("UnspecifiedGlobePanMode is not valid")
  }

internal fun GestureElasticity.toFfi(): FfiAxisElasticity =
  FfiAxisElasticity(
    maxOverscroll = if (enabled) maxOverscroll else 0.0,
    resistance = resistance,
    responseMs = response.inWholeMilliseconds.toULong(),
    dampingRatio = dampingRatio,
  )

internal fun GestureOptions.toFfiElasticity(): FfiCameraElasticity =
  FfiCameraElasticity(
    zoom = zoom.elasticity.toFfi(),
    pitch = pitch.elasticity.toFfi(),
    bearing = rotate.elasticity.toFfi(),
    pan = pan.elasticity.toFfi(),
  )

internal fun FfiNorthDirection.toNorthDirection(): NorthDirection =
  when (this) {
    is FfiNorthDirection.AngleDegrees -> NorthDirection.Angle(value)
    is FfiNorthDirection.Pole ->
      when (value) {
        FfiPole.NORTH -> NorthDirection.AtPole(Pole.North)
        FfiPole.SOUTH -> NorthDirection.AtPole(Pole.South)
        else -> NorthDirection.Unavailable
      }
    FfiNorthDirection.Unavailable,
    is FfiNorthDirection.Unknown -> NorthDirection.Unavailable
  }

internal fun CameraFit.toFfi(): CameraFitOptions =
  CameraFitOptions(
    margin = margin.toEdgeInsets(),
    focus = focus?.toFfi(),
    center = center?.toLatLng(),
    bearing = bearing,
    pitch = pitch,
  )
