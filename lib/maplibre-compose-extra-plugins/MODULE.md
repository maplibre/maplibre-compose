# Module maplibre-compose-extra-plugins

First-party MapLibre Native plugins from `mln-rs` bundled for Compose
Multiplatform:

- **Layer types:** `NgonLayer` (`org.maplibre.mlnrs.plugin.ngon`),
  `CollisionBoxesLayer` (`org.maplibre.mlnrs.plugin.collision-boxes`),
  `TileBoundariesLayer` (`org.maplibre.mlnrs.plugin.tile-boundaries`),
  `ParticleOverlayLayer` (`org.maplibre.mlnrs.plugin.particle-overlay`),
  `GltfLayer` (`org.maplibre.mlnrs.plugin.gltf`), `ImageProcessLayer`
  (`org.maplibre.mlnrs.plugin.image-process`), `StarfieldLayer`
  (`org.maplibre.mlnrs.plugin.starfield`), `BackdropLayer`
  (`org.maplibre.mlnrs.plugin.backdrop`), and `ClipLayer`
  (`org.maplibre.mlnrs.plugin.clip`).
- **Expressions:** `cameraScale` (`org.maplibre.mlnrs.plugin.camera-scale`),
  `mixColor` (`org.maplibre.mlnrs.plugin.mix-color`), and `contrastColor`
  (`org.maplibre.mlnrs.plugin.contrast-color`).
- **Projections:** `ProjectionType.Epsg3413` (`EPSG:3413`) and
  `ProjectionType.Epsg4326` (`EPSG:4326`).

Register [ExtraPlugins][org.maplibre.compose.extraplugins.ExtraPlugins] on a
[MapRuntime][org.maplibre.compose.map.MapRuntime] before using any of its
layers, expressions, or projections.
