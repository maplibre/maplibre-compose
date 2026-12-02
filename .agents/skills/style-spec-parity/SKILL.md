---
name: style-spec-parity
description:
  Keep the style API in line with the MapLibre style spec. Use when adding layer
  or source properties or types, or when bumping the engine or style spec pin.
---

# Style spec parity

Every platform runs MapLibre Native through `maplibre-native-ffi` and `mln-rs`,
which implements the whole pinned style spec release.

`mise run style-spec:parity` reads `v8.json` at the pinned
[maplibre-style-spec](https://github.com/maplibre/maplibre-style-spec) release
and compares it with every Main source set that writes a layer or source.

```sh
mise run style-spec:parity
mise run style-spec:parity -- --check
mise run style-spec:parity -- --spec /path/to/v8.json
```

`--check` fails when a layer type, source type, style-root property, or paint or
layout property in the pinned spec is missing or written with the wrong kind.
The catalog reads the named `type` argument of `Layer` calls and their `paint`,
`layout`, `root`, and `paintTransition` declarations.

`maplibre-styleSpec` in `gradle/libs.versions.toml` pins the spec release the
catalog reads. When a spec bump adds a property, check that the pinned `mln-rs`
implements it (`crates/mln_style/src/layers/*_properties.rs` in `mln-rs`).

Types the spec does not list, spec types this API does not construct, and spec
properties this API writes under another name belong in the extra, omitted, and
alias sets in `ci/style_spec_parity.py`.

## Style-root objects

The `light`, `sky`, and `projection` objects at the style root are typed classes
in `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/style/`, one
file per object, each writing its properties with `putExpression`. The catalog
checks every spec property of those objects against the writes in that file.
`terrain` is in the omitted set until the API exposes it.

## Add a property

1. Add the composable parameter and a `layout` or `paint` declaration with the
   spec name in its `Layer` properties block. Built-in and plugin wrappers share
   the same layer implementation. Follow the surrounding layer. A new enum
   belongs next to the others in
   `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/expressions/value/`.
2. Default to the spec default. Use `nil()` when the property is optional and an
   unset value should stay absent.
3. Add a `liveMapTest` round-trip case in `LayerPropertyRoundTripTest`.

## Verify

```sh
mise run style-spec:parity -- --check
mise run test:desktop
mise run test:js
mise run check
```

Run `mise run ci:test-scripts` when changing the catalog checker. For catalog or
documentation-only changes, select the relevant checks without running map
suites whose behavior is unchanged.
