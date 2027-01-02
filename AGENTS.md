# Repository guidance

MapLibre Compose wraps MapLibre for Kotlin Multiplatform. Every platform uses
`maplibre-native-ffi`, which runs in WebAssembly with WebGL2 in the browser.

## Priorities

The published libraries are the product. What matters most there is correct
behavior on every supported platform and a clear API. Until 1.0, a release may
break source and binary compatibility to reach a better API; users upgrade by
following the migration notes in PR descriptions.

Everything else serves maintainers: the demo app, benchmarks, code metrics,
docs-site tooling, CI scripts, and planning documents. Maintainers run these
themselves and see failures right away, so they need to work for the ways we use
them, without anticipating every misuse, environment, or concurrent run. The
demo also shows users how to call the library, so its library usage should be
idiomatic.

MapLibre behavior is whatever the pinned `maplibre-native-ffi` release does.
Answer questions about engine behavior from its source and the MapLibre Native
engine it builds.

## Development

Public API follows the
[API guidelines](docs/src/content/docs/api-guidelines.md).

In code, use `Maplibre` and treat acronyms and initialisms as words (`Json`,
`Ui`, `Url`). Use PascalCase for constants. Preserve required external API
spellings. In prose, use established spellings such as MapLibre, JSON, and UI.

Use mise tasks: `mise tasks --all` lists them, and `CONTRIBUTING.md` covers
setup outside mise and the demo checks CI cannot run. For work that mise does
not cover, run one named Gradle task per invocation. `./gradlew build` builds
every target, including iOS release frameworks, and can exhaust memory.

- Static checks: `mise run check`; automatic fixes: `mise run fix`. `hk fix`
  rewrites the working tree and does not stage; add `--stage` to stage the
  fixes. The pre-commit hook still stages its own.
- Android Lint: `mise run lint:android`.
- Detekt: `mise run lint:detekt`.
- Tests: `mise run test:android`, `test:android:device`, `test:ios`, `test:js`,
  `test:wasm`, `test:macos`, or `test:desktop`.
- Documentation: `mise run build:docs` or `mise run //docs:dev`. These tasks
  supply versions derived from Git tags; direct Gradle builds use placeholders.

On Windows, a Gradle daemon that a piped command starts keeps the pipe open, so
the pipeline never ends
([gradle/gradle#3987](https://github.com/gradle/gradle/issues/3987)). Redirect
Gradle output to a file instead of piping it into `tail`, `Select-Object`, or
similar.

Checks, tests, and demo launches use local, disposable state. Run the ones a
change needs without asking first.

Keep tests that would catch a regression in the changed behavior, sized like the
neighboring tests; scratch checks used while working need not be committed.

Choose platforms by what the change can break. Shared Kotlin and calls to
existing FFI APIs can be validated on one platform, usually desktop; OS APIs,
GPU backends, loading, packaging, and the browser's single-threaded WebAssembly
runtime need their own platforms. The `nonWebMain` source set holds the code
that desktop, Android, iOS, and macOS share and the browser doesn't.

### Test environment

- Tests that need a MapLibre runtime and a Compose UI test host go in
  `liveMapTest`. `commonTest` has neither, because Android host tests inherit
  it. Android host and device tests live in `androidHostTest` and
  `androidDeviceTest`.
- Browser tests run real maps in Chromium, Firefox, and WebKit through Kotlin's
  Playwright runner; Windows hosts skip WebKit, whose build there lacks
  `OffscreenCanvas`. `mise run test:js` installs the browsers and their Linux
  system dependencies. Kotlin/Wasm tests use Karma with Chromium through
  `mise run test:wasm`, because Kotlin’s Playwright runner does not support Wasm
  yet.
- Android SDK lookup is `local.properties`, then `ANDROID_HOME`, then
  `ANDROID_SDK_ROOT`. `mise run android-sdk-packages` installs required
  packages. Without an SDK, run `mise -E android install` and then run Android
  tasks in that environment, for example `mise -E android run test:android`.

### Build conventions

- Dependency, plugin, Android SDK, and JVM versions belong in
  `gradle/libs.versions.toml`. `gradle.properties` holds build switches and
  placeholder release versions.
- `.mise/bin/version-args` derives published versions from `vMAJOR.MINOR.PATCH`
  tags and passes them to Gradle, so Gradle configuration does not depend on the
  checkout's Git state. Keep Git access in mise tasks and scripts.
- The `org.maplibre.compose` Gradle plugin is published from
  `lib/maplibre-compose-gradle-plugin`. `buildSrc` compiles the same sources, so
  that `:lib:location` and `:demo-app:common` apply the plugin they ship. Both
  compile Gradle `Action` lambdas with a receiver.
- `maplibre-mlnRs` in the catalog is the mln-rs commit inside the pinned
  `maplibre-native-ffi` release. The plugin crates' `Cargo.toml` files name the
  same commit, and the build fails when a crate's `Cargo.lock` differs.
- `demo-app/common/plugin` commits the Vulkan modules compiled from its GLSL
  (`*.br`). Regenerate them with `mise run generate:demo-shaders` after changing
  the GLSL, a program's layout, or the mln-rs commit.
- `lib/maplibre-compose/src/androidMain/baselineProfiles/baseline-prof.txt` is
  committed and packaged into the Android AAR; regenerate it before a release
  with `mise run baseline-profile:generate` instead of editing it by hand.
- CI jobs call mise tasks, so a job's command lives in its task. Workflows and
  composite actions pin each third-party action to a commit SHA with a
  `# version` comment, the same pin everywhere it is used;
  `mise run ci:check-action-pins` checks this. Dependabot updates both
  `.github/workflows` and `.github/actions/*`.

## Demo app

`demo-app/common` is the demo's only Kotlin Multiplatform module and contains
the shared app. Android (phone and TV), AWT desktop, Nucleus desktop, native
macOS ARM64, and iOS modules launch it; the browser entry point is in
`common/src/webMain`. Android Auto and CarPlay share a small map demo with
native controls, and `demo-app/wearos` presents a map with Wear Compose
controls.

Launch the demo directly in a screen instead of tapping through the menu. Every
launcher reads `route`, `camera`, `extent`, and `backend`:

- `route`: `demo/<id>`, `benchmarks`, `benchmark/<id>`, `settings`, or
  `settings/<location|input|camera|rendering>`. A demo id is its name in
  lowercase with hyphens (`demo/live-tracking`); a benchmark id is the
  scenario's id (`benchmark/animation`).
- `camera`: `zoom/latitude/longitude[/bearing[/pitch]]`, the MapLibre GL JS hash
  format. A demo route with a camera keeps it instead of flying.
- `extent`: `WIDTHxHEIGHT` in dp, desktop and native macOS only. `400x800` is
  the compact bottom-sheet layout; `900x700` and `1200x800` are the medium and
  expanded sidebars.
- `backend`: `metal`, `vulkan`, or `opengl`, the render backend the map starts
  with; every launcher except the browser. Without it, the map uses the platform
  default, and Android apps use the backend they were built with,
  `-Pmaplibre.android.backend` (`opengl` unless set).

`mise run demo:desktop`, `demo:desktop-nucleus`, and `demo:android` take them as
`--route`, `--camera`, `--extent`, and `--backend` flags. Without the tasks:
desktop and macOS binaries take `--route=<route>` and friends on the command
line, Android reads string extras
(`adb shell am start -n org.maplibre.compose.demoapp/.MainActivity --es route demo/castello-plan`),
iOS takes the same command-line form through `xcrun simctl launch`, and the
browser reads the query string (`/?route=settings/input`).

To show a map change in a pull request, or to render release media, use
`mise run capture`: it renders MapLibre Compose maps offline to PNG or MP4
through `MapSnapshotter`, either from a style URL/file on the command line or
from Kotlin shots in `tools/capture/`. See
[`tools/capture/README.md`](tools/capture/README.md). It captures only the map;
for UI, launch the demo.

On Android, record animations with `adb shell screenrecord` and split the frames
with ffmpeg; single screencaps miss a 300ms transition.

For Material Symbols, use the Android vector XML in Google's
[symbols/android](https://github.com/google/material-design-icons/tree/master/symbols/android).

## Documentation

Documentation describes the library as it is, for a reader who does not know its
history. Change it when a code change makes existing text wrong or changes what
a reader would do, and fix that text in place. Notes about what changed ("now",
"no longer", migration steps) belong in the PR description, where the reviewer
who knows the old behavior reads them.

Each layer carries a different level of detail:

- Site pages in `docs/src/content/docs/` help a user integrate the library,
  complete a task, or understand a concept. They cover the common path and the
  decisions most users make. Edge cases, platform differences, and exact
  contracts belong in the API reference.
- KDoc is the API contract: behavior, parameter meaning, lifecycle, threading,
  and platform limits that callers rely on.
- `CONTRIBUTING.md` explains project-specific decisions to contributors.

Library users know Compose but often not MapLibre, and many read English as a
second language, so say what the API does in literal terms.

Site pages that show how to use the library import Kotlin examples from
`// #region` blocks in
`demo-app/common/src/*/kotlin/org/maplibre/compose/docsnippets/`, which compile
with the demo app, so examples stay correct as the API changes. Add or update a
region for each Kotlin example.

## Issues and pull requests

[Rubberstamp](https://github.com/apps/rubberstamp-bot) labels each new issue and
PR from `.config/rubberstamp.yml`. Don't label by hand; correct a wrong label
instead, and leave GitHub's native issue type unset.

PR titles follow Conventional Commits, since they become the squash-merge commit
message. Write a short title and description for a reviewer who will read the
diff. Say what the diff, its KDoc, and CI can't:

- Open with the problem and what users can now do, or what maintainers gain.
- Show one small example of new API, or a bug's trigger with before and after.
- Add these only if they apply: what library users must change, measured numbers
  with a one-line method, and validation that CI does not run.
- Rewrite both when review changes the scope.

When you post AI-contributed GitHub content, including a new Discussion or
Issue, a reply, or a PR description or comment, append this disclosure:
`_AI-assisted — Tool: <tool>; model: <provider>/<model>_`

If Rubberstamp's CI plan skips coverage that a change needs, run every unit with
`gh workflow run CI --ref <branch>`.

## Code review rules

Weigh each finding against the priorities above: how likely the problem is in
real use, and what it costs the people it affects.
