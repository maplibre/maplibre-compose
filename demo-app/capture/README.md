# Capture

Renders demo maps offline, one frame at a time, with `MapSnapshotter`. A capture
does not depend on a window, a frame rate, or tile loading speed, so the same
script renders the same pixels every time. Use it for release videos,
screenshots, and images that show a change in a pull request.

It captures the map only, without the demo's panels and controls. To show UI,
launch the demo with `--route` and the other launch arguments in `AGENTS.md`.

`ffmpeg` must be on the `PATH` to write video.

## One still

```sh
mise run capture --demo 3d-terrain --camera 12.3/45.99/7.70/215/76 \
  --parameter exaggeration=1.5 --size 1200x700 --out build/capture/terrain.png
```

`--camera` takes `zoom/latitude/longitude[/bearing[/pitch]]`, the MapLibre GL JS
map hash. Without it, a demo with an exact starting camera uses that camera.
`mise run capture` with no arguments lists every option.

## Scripts

A script is a JSON file of shots. Each shot is one continuous camera move over
one demo; it renders to `SHOT.mp4`, and its stills render to PNG. Rendering
every shot also joins them into `SCRIPT.mp4`.

```sh
mise run capture demo-app/capture/scripts/release.json --preview
mise run capture demo-app/capture/scripts/release.json --shot terrain
```

Output goes to `build/capture/SCRIPT/`. `--preview` renders at density 1 and at
most 15 frames per second into `build/capture/SCRIPT-preview/`, which is fast
enough to rerun after each change to a script. `--stills-only` and `--no-stills`
render one kind of output.

```json
{
  "size": "960x540",
  "density": 2,
  "fps": 60,
  "shots": [
    {
      "name": "globe",
      "demo": "iridescent-globe",
      "duration": 6,
      "camera": [
        { "at": 0, "camera": "0.9/24/-60" },
        { "at": 6, "camera": "1.5/34/-15/-8/25", "easing": "ease-out" }
      ],
      "parameters": {
        "atmosphere-tint": "Violet",
        "surface-scale": [
          { "at": 0, "value": 1 },
          { "at": 6, "value": 1.8 }
        ]
      },
      "stills": [{ "name": "globe-hero", "at": 4, "size": "1200x630" }]
    }
  ]
}
```

Top-level keys, all optional:

- `size`: frame size in dp as `WIDTHxHEIGHT`. Defaults to `1280x720`.
- `density`: pixels per dp. Defaults to 2, so `960x540` renders at 1080p.
- `fps`: frames per second. Defaults to 30.
- `description`: a note for readers; JSON has no comments.

Shot keys:

- `name`: the output file name. Defaults to `shot-N`.
- `demo`: the demo's id, its name in lowercase with hyphens. Defaults to `none`,
  the base style alone.
- `duration`: length in seconds. A shot without one renders only its stills.
- `camera`: one camera string, or keyframes `{ "at", "camera", "easing" }`.
  Defaults to the demo's starting camera when it has an exact one.
- `parameters`: values for the demo's parameters, each a constant or keyframes
  `{ "at", "value", "easing" }`. Numbers interpolate; switches and choices
  change at each keyframe.
- `stills`: `{ "name", "at" }`, with optional `size` and `density` that override
  the script's.
- `style`: a base style by name, such as `Liberty` or `Dark (Protomaps)`.
  Defaults to the demo's preferred style.
- `dark`: use the demo's dark style. Defaults to false.
- `projection`: `globe`, `flat`, or `style`, as in the demo's settings. Defaults
  to `globe`.

An easing describes the move into its keyframe:

- `linear`: constant speed.
- `ease-in`, `ease-out`, `ease-in-out` (default): cubic acceleration.
- `smooth`: a curve through the neighboring keyframes, so a run of `smooth`
  keyframes moves without stopping at each one.
- `fly`: camera only. Zooms out and back in along the path that MapLibre's
  `flyTo` takes, for moves between distant places.

## Demo parameters

A demo lists what scripts can set in `Demo.parameters`, usually its panel
controls. A `time` parameter is the demo's animation clock: unless a script sets
it, each frame sets it to the seconds since the shot started, so plugin
animations such as weather particles advance with the video. An unknown name
fails with the list of the demo's parameters.

A capture composes `Demo.MapContent` without running its effects. A demo that
loads data in an effect loads it in `Demo.prepareCapture` as well.
