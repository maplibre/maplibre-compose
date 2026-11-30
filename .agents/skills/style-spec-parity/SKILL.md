---
name: style-spec-parity
description:
  Keep the style API in line with the MapLibre style spec on both engines. Use
  when adding layer or source properties or types, or when an engine bump
  changes what each engine supports.
---

# Style spec parity

MapLibre Native, through maplibre-native-ffi and its Rust port mln-rs,
implements the whole pinned spec release. MapLibre GL JS can lag behind it.
Properties on shared layer types stay in the common API. A whole layer type that
only one engine accepts has its composable in that engine's source set.

`mise run style-spec:parity` reads `v8.json` at the pinned
[maplibre-style-spec](https://github.com/maplibre/maplibre-style-spec) release
and compares it with every Main source set that writes a layer or source.

```sh
mise run style-spec:parity
mise run style-spec:parity -- --check
mise run style-spec:parity -- --spec /path/to/v8.json
```

`--check` fails when a layer type, source type, style-root property, or paint or
layout property that the pinned engines implement is missing on an engine that
implements it, or written with the other kind. The catalog reads the named
`type` argument of `Layer` calls and their `paint`, `layout`, `root`, and
`paintTransition` declarations.

A GL JS `sdk-support` version counts only when it is at most the pin.
`maplibre-js` in `gradle/libs.versions.toml` is the GL JS pin, and
`maplibre-styleSpec` pins the spec release the catalog reads: the one the pinned
maplibre-gl release depends on, so bump both together. The spec's Android and
iOS `sdk-support` entries describe the C++ MapLibre Native, not mln-rs, so the
catalog ignores them and counts every spec property as native. When a spec bump
adds a property, check that the pinned mln-rs implements it
(`crates/mln_style/src/layers/*_properties.rs` in mln-rs).

GL JS parses every property in the pinned spec, because that release is the one
it bundles. A property only native renders is therefore still written in
`commonMain`; the catalog lists it as stored but not rendered on js.

Types the spec does not list, spec types this API does not construct, and spec
properties this API writes under another name belong in the extra, omitted, and
alias sets in `ci/style_spec_parity.py`. Read those sets and the catalog for the
current list.

## Read the catalog

Each spec property's GL JS `sdk-support.basic functionality` field is a version
string when GL JS implements it, and an issue URL when it does not.

- **GL JS implements it at the pin.** Write the property in `commonMain` with
  the matching `paint` or `layout` declaration.
- **Native renders a property that GL JS only stores.** Keep the property in
  `commonMain` and note on the parameter that the browser ignores it, with the
  issue link from `sdk-support`. A whole layer type that GL JS cannot accept
  follows the separate layer-type guidance below.

## Style-root objects

The `light`, `sky`, and `projection` objects at the style root are typed classes
in `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/style/`, one
file per object, each writing its properties with `putExpression`. The catalog
checks every spec property of those objects against the writes in that file. An
engine that lacks a whole object reports it through the `supportsSky`-style flag
on `StyleBinding`. `terrain` is in the omitted set until the API exposes it.

## Add a property

1. Add the composable parameter and a `layout` or `paint` declaration with the
   spec name in its `Layer` properties block. Built-in and plugin wrappers share
   the same layer implementation. Follow the surrounding layer. A new enum
   belongs next to the others in
   `lib/maplibre-compose/src/commonMain/kotlin/org/maplibre/compose/expressions/value/`.
2. Default to the spec default. Use `nil()` when the property is optional and an
   unset value should stay absent.
3. Add a `liveMapTest` round-trip case in `LayerPropertyRoundTripTest`. Native
   and GL JS sometimes report the same value in different JSON shapes; the
   `Case` helper takes a GL JS form for that.

A value one engine rejects, on a property it otherwise implements, needs no
special handling: the engine keeps the previous value and the library logs the
rejected write.

## Add a layer type one engine lacks

An engine refuses a layer of a type it lacks. Put the public composable in the
source set that has the engine:

- Native only: `maplibreNativeMain`.
- GL JS only: `webMain`.

The other platform's demo or helper uses `expect`/`actual` when it needs a
stand-in.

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
