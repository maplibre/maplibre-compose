# Capture

Renders MapLibre Compose maps offline, one frame at a time, through
`MapSnapshotter`. Because captures do not depend on a window, frame pacing, or
tile-loading timing, the same shot renders the same pixels on every run. Use it
for pull request screenshots, bug reproductions, release videos, and
documentation stills.

It captures only the rendered map, without Compose UI overlays or controls. To
capture demo UI, launch the demo with `--route` and the other launch arguments
in `AGENTS.md`.

`ffmpeg` must be on `PATH` to write MP4 video.

## One still of any style

Capture any MapLibre style URL, local style JSON file, or built-in preset
(`liberty`, `bright`, `positron`, `dark-matter`, `fiord`, `americana`,
`gouache`):

```sh
mise run capture -- --style https://code.sargunv.dev/gouache/style.json \
  --camera 12.3/45.99/7.70/215/76 --size 1200x700 --out build/capture/gouache.png

mise run capture -- --style path/to/repro-style.json \
  --camera 14/40.71/-74.01/0/60 --projection globe --out build/capture/repro.png
```

`--camera` takes `zoom/latitude/longitude[/bearing[/pitch]]`, the MapLibre GL JS
map hash format. Run `mise run capture` with no arguments for every option.

## Declarative Kotlin reels and shots

Shots that compose MapLibre Compose sources, layers, expressions, plugins,
terrain, sky, lighting, or animations live in
`tools/capture/src/main/kotlin/org/maplibre/compose/capture/shots/`.

```sh
# List registered reels and shots
mise run capture -- --list

# Fast preview of a reel (density 1, <= 15 fps, fast x264)
mise run capture -- example --preview

# One shot from a reel, or stills only
mise run capture -- example --shot matterhorn
mise run capture -- matterhorn --stills-only
```

Output goes to `build/capture/<name>/` (or `build/capture/<name>-preview/` with
`--preview`). Each shot with a positive duration writes `<shot>.mp4` plus its
PNG stills; rendering every shot of a multi-shot reel also joins them into
`<reel>.mp4`.

A `Shot` uses the same declarative styling API as any MapLibre Compose map, with
elapsed time `t` (in seconds) passed straight to `styleOptions` and `content`:

```kotlin
Shot(
  name = "matterhorn",
  baseStyle = BaseStyle.Uri("https://tiles.openfreemap.org/styles/liberty"),
  duration = 4.seconds,
  camera = cameraTrack {
    at(0.0, "11.2/45.995/7.71/200/76")
    at(4.0, "11.45/45.99/7.70/228/74", Easing.Linear)
  },
  stills = listOf(Still("matterhorn-hero", at = 2.0)),
  styleOptions = {
    StyleOptions {
      projection = Projection(ProjectionType.Globe)
      terrain = Terrain(dem) { exaggeration = 1.5f }
    }
  },
) {
  Anchor.Below({ it.id == "building" || it.type == "symbol" }) {
    HillshadeLayer(id = "terrain-hillshade", source = dem) {
      exaggeration = const(0.35f)
    }
  }
}
```

Available easings on `cameraTrack` and `numberTrack`:

- `Easing.Linear`: constant speed.
- `Easing.EaseIn`, `Easing.EaseOut`, `Easing.EaseInOut` (default): cubic easing.
- `Easing.Smooth`: cubic Hermite spline through neighboring keyframes.
- `Easing.Fly`: camera only; van Wijk and Nuij zoom/pan curve matching `flyTo`.

## Release and README media

```sh
# 1080p30 seamless-loop release announcement reel (build/capture/release/release.mp4)
mise run capture -- release

# 3-device (Android, Desktop, iOS) transparent animated WebP for README.md
mise run capture -- readme
mise run capture -- readme-mobile
python3 tools/capture/compose-readme-hero.py
```
