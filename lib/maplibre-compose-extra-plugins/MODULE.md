# Module maplibre-compose-extra-plugins

First-party MapLibre Native plugins from `mln-rs` bundled for Compose
Multiplatform:

- **Layer types:** `NgonLayer` (`org.maplibre.ngon`), `CollisionBoxesLayer`
  (`org.maplibre.collision-boxes`), `TileBoundariesLayer`
  (`org.maplibre.tile-boundaries`), `ParticleOverlayLayer`
  (`org.maplibre.particle-overlay`), `GltfLayer` (`org.maplibre.gltf`),
  `ImageProcessLayer` (`org.maplibre.image-process`), `StarfieldLayer`
  (`org.maplibre.starfield`), `BackdropLayer` (`org.maplibre.backdrop`), and
  `ClipLayer` (`org.maplibre.clip`).
- **Expressions:** `cameraScale` (`org.maplibre.camera-scale`), `mixColor`
  (`org.maplibre.mix-color`), and `contrastColor`
  (`org.maplibre.contrast-color`).
- **Projections:** `ProjectionType.Epsg3413` (`EPSG:3413`) and
  `ProjectionType.Epsg4326` (`EPSG:4326`).

Register [ExtraPlugins][org.maplibre.compose.extraplugins.ExtraPlugins] on a
[MapRuntime][org.maplibre.compose.map.MapRuntime] before using any of its
layers, expressions, or projections.
