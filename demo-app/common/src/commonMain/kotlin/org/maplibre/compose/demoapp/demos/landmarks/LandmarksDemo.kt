@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.demoapp.demos.landmarks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.vectorResource
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.DefaultMapControls
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoMapControls
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.OpenFreeMap
import org.maplibre.compose.demoapp.design.DropdownRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.demoapp.flyTo
import org.maplibre.compose.demoapp.generated.Res
import org.maplibre.compose.demoapp.generated.close_24px
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.extraplugins.GltfLayer
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.FeatureClickEvent
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.Source
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

object LandmarksDemo : Demo {
  override val name = "3D landmarks"
  override val description =
    "Open Landmarks glTF models over Liberty with clipped base buildings and shadows."

  override val preferredLightStyle = OpenFreeMap.Liberty

  // Open Landmarks models use X east / Y up / Z south with heading baked in;
  // org.maplibre.gltf maps (+X, +Y, +Z) at heading 0 to (West, Up, North), so 180° aligns them.
  private const val OpenLandmarksHeadingDeg = 180f

  private val LibertyBuildingLayers =
    JsonArray(listOf(JsonPrimitive("building"), JsonPrimitive("building-3d")))

  private enum class DetailMode(val label: String) {
    Auto("Auto"),
    Low("Low"),
    Detail("Detail"),
  }

  private enum class Preset(
    val label: String,
    val subtitle: String,
    val camera: CameraPosition,
    val requiresPreview: Boolean = false,
  ) {
    EiffelTower(
      label = "Eiffel Tower",
      subtitle = "Paris · 330 m",
      camera =
        CameraPosition(
          center = Position(longitude = 2.2945, latitude = 48.8588),
          zoom = 15.4,
          bearing = 28.0,
          pitch = 56.0,
        ),
    ),
    NotreDame(
      label = "Notre-Dame de Paris",
      subtitle = "Paris · 96 m",
      camera =
        CameraPosition(
          center = Position(longitude = 2.3499, latitude = 48.8530),
          zoom = 16.8,
          bearing = -35.0,
          pitch = 58.0,
        ),
    ),
    ArcDeTriomphe(
      label = "Arc de Triomphe",
      subtitle = "Paris · 50 m",
      camera =
        CameraPosition(
          center = Position(longitude = 2.2950, latitude = 48.8738),
          zoom = 17.0,
          bearing = 42.0,
          pitch = 56.0,
        ),
    ),
    Westminster(
      label = "Westminster & Big Ben",
      subtitle = "London · Preview",
      camera =
        CameraPosition(
          center = Position(longitude = -0.1246, latitude = 51.5000),
          zoom = 16.3,
          bearing = -45.0,
          pitch = 60.0,
        ),
      requiresPreview = true,
    ),
    LondonEye(
      label = "London Eye",
      subtitle = "London · Preview",
      camera =
        CameraPosition(
          center = Position(longitude = -0.1197, latitude = 51.5033),
          zoom = 16.4,
          bearing = 125.0,
          pitch = 58.0,
        ),
      requiresPreview = true,
    ),
    GoldenGate(
      label = "Golden Gate Bridge",
      subtitle = "San Francisco · Preview",
      camera =
        CameraPosition(
          center = Position(longitude = -122.4786, latitude = 37.8198),
          zoom = 14.8,
          bearing = 36.0,
          pitch = 62.0,
        ),
      requiresPreview = true,
    ),
    Transamerica(
      label = "Transamerica Pyramid",
      subtitle = "San Francisco · Preview",
      camera =
        CameraPosition(
          center = Position(longitude = -122.4028, latitude = 37.7952),
          zoom = 16.4,
          bearing = -25.0,
          pitch = 60.0,
        ),
      requiresPreview = true,
    ),
  }

  private var activePreset by mutableStateOf(Preset.EiffelTower)
  private var channel by mutableStateOf(LandmarkChannel.Latest)
  private var detailMode by mutableStateOf(DetailMode.Auto)
  private var carveOut by mutableStateOf(true)
  private var shadowIntensity by mutableFloatStateOf(0.75f)
  private var sunAzimuth by mutableFloatStateOf(225f)
  private var sunPolar by mutableFloatStateOf(52f)

  override val parameters =
    listOf(
      DemoParameter.choice("channel", ::channel),
      DemoParameter.choice("detail", ::detailMode),
      DemoParameter.Toggle("carve-out", ::carveOut),
      DemoParameter.Number("shadows", ::shadowIntensity),
      DemoParameter.Number("sun-azimuth", ::sunAzimuth),
      DemoParameter.Number("sun-polar", ::sunPolar),
    )

  override suspend fun prepareCapture() {
    if (channel !in loadedChannels) loadedChannels[channel] = fetchLandmarkChannel(channel)
  }

  private var inspected by mutableStateOf<LandmarkInfo?>(null)

  private val loadedChannels = mutableStateMapOf<LandmarkChannel, LoadedLandmarkChannel>()
  private var loadingChannel by mutableStateOf<LandmarkChannel?>(null)
  private var loadError by mutableStateOf<String?>(null)

  override val destination: DemoDestination
    get() = DemoDestination.ExactCamera(activePreset.camera)

  override val pointerPin: DemoPointerPin
    get() = DemoPointerPin(activePreset.camera.center, destination)

  override fun interactions(mapState: MapState) = MapInteractions {
    onUnhandledClick {
      if (inspected != null) {
        inspected = null
        ClickResult.Consume
      } else {
        ClickResult.Pass
      }
    }
  }

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle): StyleOptions {
    val azimuth = sunAzimuth
    val polar = sunPolar
    val shadows = shadowIntensity
    return StyleOptions(base) {
      light = Light {
        anchor = const(IlluminationAnchor.Map)
        color = const(Color.White)
        intensity = const(0.5f)
        position = const(listOf(1.5f, azimuth, polar))
        shadowIntensity = const(shadows)
      }
    }
  }

  @Composable
  override fun MapContent(style: DemoStyle) {
    val activeChannel = channel
    LaunchedEffect(activeChannel) {
      loadError = null
      if (activeChannel in loadedChannels) {
        loadingChannel = null
        return@LaunchedEffect
      }
      loadingChannel = activeChannel
      try {
        loadedChannels[activeChannel] = fetchLandmarkChannel(activeChannel)
      } catch (e: CancellationException) {
        throw e
      } catch (err: Exception) {
        Logger.w(err) { "Open Landmarks catalogue request failed" }
        loadError = err.message ?: "Request failed"
      } finally {
        if (loadingChannel == activeChannel) loadingChannel = null
      }
    }

    val data = loadedChannels[activeChannel] ?: return
    val modelSource =
      rememberGeoJsonSource(GeoJsonData.Features(data.models)) {
        attributionHtml = data.attribution
      }
    val clipSource =
      rememberGeoJsonSource(GeoJsonData.Features(data.clips)) {
        tolerance = 0f
      }

    val onLandmarkClick: (FeatureClickEvent) -> ClickResult = { event ->
      val id = event.hits.first().feature.properties?.get("id")?.jsonPrimitive?.content
      val match = id?.let { target -> data.landmarks.firstOrNull { it.id == target } }
      if (match != null) {
        inspected = match
        ClickResult.Consume
      } else {
        ClickResult.Pass
      }
    }

    // Place right above Liberty's `building-3d` (and `bridge_*`); matching `type == "symbol"`
    // would land below `road_one_way_arrow`, drawing bridges on top of 3D landmarks.
    Anchor.Below(
      {
        it.id == "boundary_3" || it.id == "waterway_line_label" || it.id == "poi_r20"
      },
    ) {
      when (detailMode) {
        DetailMode.Low ->
          LandmarkGltfLayer(
            id = "landmarks-low",
            source = modelSource,
            urlProperty = "low_url",
            minZoom = 13f,
            maxZoom = 24f,
            tier = null,
            onClick = onLandmarkClick,
          )
        DetailMode.Detail ->
          LandmarkGltfLayer(
            id = "landmarks-detail",
            source = modelSource,
            urlProperty = "detail_url",
            minZoom = 13f,
            maxZoom = 24f,
            tier = null,
            onClick = onLandmarkClick,
          )
        DetailMode.Auto -> {
          LandmarkGltfLayer(
            id = "landmarks-low-major",
            source = modelSource,
            urlProperty = "low_url",
            minZoom = 13f,
            maxZoom = 15f,
            tier = "major",
            onClick = onLandmarkClick,
          )
          LandmarkGltfLayer(
            id = "landmarks-detail-major",
            source = modelSource,
            urlProperty = "detail_url",
            minZoom = 15f,
            maxZoom = 24f,
            tier = "major",
            onClick = onLandmarkClick,
          )
          LandmarkGltfLayer(
            id = "landmarks-low-standard",
            source = modelSource,
            urlProperty = "low_url",
            minZoom = 14f,
            maxZoom = 15f,
            tier = "standard",
            onClick = onLandmarkClick,
          )
          LandmarkGltfLayer(
            id = "landmarks-detail-standard",
            source = modelSource,
            urlProperty = "detail_url",
            minZoom = 15f,
            maxZoom = 24f,
            tier = "standard",
            onClick = onLandmarkClick,
          )
        }
      }
    }

    if (carveOut) {
      when (detailMode) {
        DetailMode.Low,
        DetailMode.Detail ->
          LandmarkClipLayer(
            id = "landmarks-clip",
            source = clipSource,
            minZoom = 13f,
            tier = null,
          )
        DetailMode.Auto -> {
          LandmarkClipLayer(
            id = "landmarks-clip-major",
            source = clipSource,
            minZoom = 13f,
            tier = "major",
          )
          LandmarkClipLayer(
            id = "landmarks-clip-standard",
            source = clipSource,
            minZoom = 14f,
            tier = "standard",
          )
        }
      }
    }
  }

  @Composable
  @MaplibreComposable
  private fun LandmarkGltfLayer(
    id: String,
    source: Source,
    urlProperty: String,
    minZoom: Float,
    maxZoom: Float,
    tier: String?,
    onClick: (FeatureClickEvent) -> ClickResult,
  ) {
    GltfLayer(id = id, source = source) {
      this.minZoom = minZoom
      this.maxZoom = maxZoom
      if (tier != null) filter = feature["tier"].eq(const(tier))
      url = feature[urlProperty].asString()
      heading = const(OpenLandmarksHeadingDeg)
      interactions { onClick(handler = onClick) }
    }
  }

  @Composable
  @MaplibreComposable
  private fun LandmarkClipLayer(
    id: String,
    source: Source,
    minZoom: Float,
    tier: String?,
  ) {
    Layer(id = id, type = "org.maplibre.clip", source = source) {
      root("minzoom", JsonPrimitive(minZoom))
      if (tier != null) root("filter", feature["tier"].eq(const(tier)))
      root("org.maplibre:clip-layers", LibertyBuildingLayers)
      root("org.maplibre:clip-mode", JsonPrimitive("exclude"))
    }
  }

  @Composable
  override fun MapOverlayScope.Overlay(state: DemoAppState, controls: DemoMapControls) {
    val selected = inspected
    if (selected != null) {
      LandmarkCallout(
        landmark = selected,
        onDismiss = { inspected = null },
        modifier =
          Modifier.placedAt(selected.position, alignment = Alignment.BottomCenter)
            .padding(bottom = 28.dp),
      )
    }
    DefaultMapControls(controls)
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    val scope = rememberCoroutineScope()
    DropdownRow(
      label = "Landmark",
      options = Preset.entries,
      selected = activePreset,
      optionLabel = { "${it.label} (${it.subtitle})" },
      onSelect = { preset ->
        activePreset = preset
        inspected = null
        if (preset.requiresPreview && channel != LandmarkChannel.Preview) {
          channel = LandmarkChannel.Preview
        }
        scope.launch {
          state.mapState.flyTo(
            DemoDestination.ExactCamera(preset.camera),
            state.settings.flightAnimation,
          )
        }
      },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    SwitchRow("Carve out base buildings", carveOut) { carveOut = it }
    SegmentedRow(
      label = "Catalogue",
      options = LandmarkChannel.entries,
      selected = channel,
      optionLabel = { it.label },
      onSelect = {
        channel = it
        inspected = null
      },
    )
    SegmentedRow(
      label = "Model detail",
      options = DetailMode.entries,
      selected = detailMode,
      optionLabel = { it.label },
      onSelect = { detailMode = it },
    )
    SectionHeader("Lighting & shadows")
    SliderRow(
      label = "Shadows",
      value = shadowIntensity,
      range = 0f..1f,
      valueLabel = { if (it <= 0.01f) "Off" else "${(it * 100).roundToInt()}%" },
      onChange = { shadowIntensity = it },
    )
    SliderRow(
      label = "Sun angle",
      value = sunAzimuth,
      range = 0f..360f,
      valueLabel = { "${it.roundToInt()}°" },
      onChange = { sunAzimuth = it },
    )
    SliderRow(
      label = "Sun tilt",
      value = sunPolar,
      range = 10f..80f,
      valueLabel = { "${it.roundToInt()}°" },
      onChange = { sunPolar = it },
    )
    Text(
      text = statusText(),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
  }

  private fun statusText(): String {
    loadError?.let {
      return "Could not load Open Landmarks ($it)"
    }
    if (loadingChannel == channel) return "Fetching Open Landmarks catalogue…"
    val data = loadedChannels[channel] ?: return "Loading Open Landmarks…"
    val scope = if (channel == LandmarkChannel.Latest) "approved" else "preview"
    val carve = if (carveOut) "cutouts on" else "cutouts off"
    return "${data.landmarks.size} $scope models · $carve · ${data.attribution}"
  }
}

@Composable
private fun LandmarkCallout(
  landmark: LandmarkInfo,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val status = if (landmark.approved) "Approved" else "Preview"
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLowest,
    shadowElevation = 4.dp,
  ) {
    Row(
      modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column {
        Text(landmark.name, style = MaterialTheme.typography.titleSmall)
        Text(
          "${landmark.city} · ${landmark.heightMeters} m · $status",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      IconButton(onClick = onDismiss) {
        Icon(vectorResource(Res.drawable.close_24px), contentDescription = "Close landmark info")
      }
    }
  }
}
