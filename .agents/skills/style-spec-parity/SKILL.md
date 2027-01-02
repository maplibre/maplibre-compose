---
name: style-spec-parity
description:
  Keep the style API in line with the MapLibre style spec. Use when adding layer
  or source properties or types, or when bumping the engine or style spec pin.
---

# Style spec parity

Every platform runs MapLibre Native through `maplibre-native-ffi` and `mln-rs`,
which implements the whole pinned style spec release.

## Code generation from `v8.json`

`maplibre-styleSpec` in `gradle/libs.versions.toml` pins the exact
[maplibre-style-spec](https://github.com/maplibre/maplibre-style-spec) commit or
tag that `mln-rs` pins (`tools/style-codegen/v8.json` in `mln-rs`). Gradle
fetches `v8.json` as a dependency through the Ivy repository in
`settings.gradle.kts`, and `:lib:maplibre-compose:generateStyleSpec`
(`buildSrc/src/main/kotlin/GenerateStyleSpec.kt`) generates into
`lib/maplibre-compose/build/generated/styleSpec/commonMain/kotlin/`:

- Expression and source enum `value class`es (`expression/value/*`,
  `TileScheme`, `RasterDemEncoding`, `VectorTileEncoding`).
- All 10 typed layer builders and composables (`FillLayer`, `LineLayer`,
  `SymbolLayer`, etc.), including their layout/paint properties and transitions.
- Style-root value types (`Light`, `Sky`, `Terrain`).

The task fails the build if `v8.json` introduces a layer type, enum property, or
property value type that the generator does not map.

## Bumping the engine or style spec pin

When bumping `maplibre-nativeFfi`:

1. Check the `mln-rs` submodule pin in `maplibre-native-ffi`. Set
   `maplibre-mlnRs` in `gradle/libs.versions.toml` to that commit, set the same
   `rev` in each `Cargo.toml` under `lib/location/plugin`,
   `lib/maplibre-compose-extra-plugins/plugin`, and `demo-app/common/plugin`,
   and run `cargo update` in each directory. Then run
   `mise run generate:demo-shaders`. Update `maplibre-styleSpec` to the commit
   in `mln-rs`'s `.config/mise/tasks/deps/style-spec`.
2. Run `./gradlew :lib:maplibre-compose:generateStyleSpec` — generated enums,
   layers, transitions, and `light`/`sky`/`terrain` options update
   automatically, and any new layer type, enum property, or value type fails the
   build until mapped in `buildSrc/src/main/kotlin/GenerateStyleSpec.kt`.
3. Diff the old and new `v8.json` for the hand-written sections that codegen
   does not cover:
   - Source types and source properties (`source_vector`, `source_raster`,
     `source_raster_dem`, `source_geojson`, `source_image`, and new `source_*`
     tables) in
     `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/source/`.
   - Expression operators (`expression_name`) in
     `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/expression/dsl/`.
   - `projection` root properties (`Projection.kt` / `ProjectionType.kt`) and
     any new top-level style-root objects (`StyleOptions.kt`,
     `MapStyleState.kt`).
4. Update ABI dumps with `mise run api:update` if public APIs changed.

## Style-root objects

The `light`, `sky`, `projection`, `terrain`, `transition`, and `globalState`
settings at the style root are exposed both declaratively through `StyleOptions`
(passed to `rememberMapState`, `createMapState`, and `createSnapshotter`) and
imperatively on `MapStyleState` (`light`, `sky`, `projection`, `terrain`,
`transition`, `globalState`).

## Verify

```sh
mise run test:desktop
mise run test:js
mise run api:check
mise run check
```
