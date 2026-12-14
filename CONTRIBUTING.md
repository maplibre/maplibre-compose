# Contributing

For a feature or a bug fix without an issue,
[file one](https://github.com/maplibre/maplibre-compose/issues/new/choose) first
to discuss the change. Browse
[open bugs](https://github.com/maplibre/maplibre-compose/issues?q=is%3Aissue%20state%3Aopen%20label%3Abug)
and
[feature requests](https://github.com/maplibre/maplibre-compose/issues?q=is%3Aissue%20state%3Aopen%20label%3Afeature),
or filter the
[label catalog](https://github.com/maplibre/maplibre-compose/labels) by the area
or platform you know.

If you use AI assistance, follow the [AI policy](./AI_POLICY.md).

## Set up

Install [mise](https://mise.jdx.dev/getting-started.html) and run `mise install`
for the tool versions CI uses. `mise tasks` lists every task, and CI runs the
same tasks, so a local failure reproduces with the command the job ran.

Use IntelliJ IDEA or Android Studio with the
[Kotlin Multiplatform](https://plugins.jetbrains.com/plugin/14936-kotlin-multiplatform),
[Android](https://plugins.jetbrains.com/plugin/22989-android), and
[Jetpack Compose](https://plugins.jetbrains.com/plugin/18409-jetpack-compose)
plugins; Kotlin Multiplatform has no stable LSP.

Some tools stay outside `mise install`:

- **Android SDK:** point `sdk.dir` in `local.properties` at an existing SDK and
  run `mise run android-sdk-packages`. Without one, `mise -E android install`
  installs the pinned SDK in a separate environment, because installing SDK
  packages accepts their licenses; run Android tasks with `MISE_ENV=android`.
- **Xcode:** `mise run install-xcode`. It is several gigabytes, so
  `mise install` only fetches the `xcodes` CLI that manages it.
- **Rust:** install [rustup](https://rustup.rs). The location puck and the
  demo's n-gon layer are MapLibre plugin crates (`lib/location/plugin`,
  `demo-app/common/plugin`) that the build compiles with Cargo, and each crate's
  `rust-toolchain.toml` selects its toolchain and targets.
- **Vulkan:** on Linux and Windows, the desktop tests drive a real GPU through a
  headless Vulkan device and fail on a host without one. macOS tests render with
  Metal.
- **MSVC build tools:** `mise install` installs the Rust toolchain that
  `rust-toolchain.toml` pins, which builds the location puck plugin. On Windows,
  Rust links with the MSVC tools from the Visual Studio Build Tools' **Desktop
  development with C++** workload.
- **Git for Windows:** mise runs tasks in its Git Bash, so run them from any
  shell.

Every platform uses the published
[`maplibre-native-ffi`](https://github.com/maplibre/maplibre-native-ffi)
bindings, so the build needs no C++ compiler. The
[benchmark guide](benchmarks/README.md) covers performance measurements.

## Check changes by hand

CI tests the AWT desktop host. For desktop bridge changes, also run
`demo:desktop` and `demo:desktop-nucleus` with each backend and check resize,
zoom, pan, and window closure.

The browser demo runs as Kotlin/JS with `mise run demo:js` or Kotlin/Wasm with
`mise run demo:wasm`. The Kotlin/JS demo also serves a Compose HTML ferry
departure board at `/?ferries`.

### Android and iOS devices

Android tests and demos use
[devices-cli](https://github.com/sargunv/devices-cli) to acquire devices owned
by the current worktree. Emulators and simulators run headless by default; pass
`--headful` to `demo:android`, `demo:wearos`, `demo:android-tv`, or `demo:ios`
for an interactive window. Wear and TV tasks select their image and hardware
profile; `--api-level` chooses the image version. Android SDK lookup keeps
`local.properties` ahead of environment variables.

Pass an Android serial (or set `ANDROID_SERIAL`) to use a connected device.
`demo:ios --device [udid]` selects a connected iPhone; a positional UDID without
`--device` selects an existing simulator. `--runtime` and `--device-type` select
an owned simulator. Phone and TV demos accept `--route` and `--camera`;
`demo:ios` accepts them too. `ios-simulator:install-runtime` installs older
runtimes for the API floor tests. `devices-cli release` releases only the
current worktree’s devices, including simulators; explicitly selected devices
are left alone. Android failure diagnostics include the selected serial and CLI
log.

### Android Auto

`mise run demo:android-auto` needs the
[Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu):

1. On a connected phone, install and update Android Auto, enable its developer
   mode, allow unknown sources, and start the head unit server from its
   developer menu.
2. Install **Android Auto Desktop Head Unit Emulator** from Android Studio's SDK
   Tools, or run `sdkmanager 'extras;google;auto'`.
3. Run the task and select **MapLibre** in the car launcher.

For Surface integration changes, check map rendering, pan/zoom, recentering,
day/night mode, window resizing, and reconnecting the host.

### CarPlay

Run `mise run demo:ios --headful`, choose **I/O > External Displays > CarPlay**
in Simulator, and open **maplibre-compose-demo** in the car launcher. Check map
rendering, pan/zoom, recentering, day/night mode, and reconnecting the CarPlay
display while the phone app stays open.

Only simulator builds carry the CarPlay maps entitlement. A physical CarPlay
connection needs Apple's
[CarPlay entitlement approval](https://developer.apple.com/documentation/carplay/requesting-carplay-entitlements),
a matching provisioning profile, and `CODE_SIGN_ENTITLEMENTS` set to
`iosApp/CarPlay.entitlements` for the device SDK.

## Documentation and versions

Build the site with `mise run build:docs` or serve it with `mise run //docs:dev`
rather than calling Astro or Gradle directly. The tasks pass versions derived
from Git tags, which the site quotes as dependency coordinates; Gradle alone
uses the `0.0.0` placeholders from `gradle.properties`.

Releases are tagged `vMAJOR.MINOR.PATCH`. Any other commit builds as a snapshot
of the next patch; `mise run version` prints what this checkout builds as.

## Make CI happy

`mise run check` reports problems and `mise run fix` rewrites what it can; the
pre-commit hook that mise installs runs them on staged files.
`mise run lint:android` runs Android Lint, which CI runs in the same job.

Run browser tests with `mise run test:js` and `mise run test:wasm`. The Wasm
suite uses Karma and Chromium because Kotlin’s Playwright test runner currently
supports only JavaScript. Its adapter applies Kotlin’s test filtering in
JavaScript to avoid a Kotlin 2.4.21 Wasm callback cast in the Karma transformer.

Public API changes follow the
[API guidelines](docs/src/content/docs/api-guidelines.md).

On macOS with Xcode, `mise run api:check` compares the published Kotlin APIs
with the committed dumps in each module's `api/` directory. After an intentional
API change, run `mise run api:update`, review the diff, and include it in the
same pull request.

## Pull requests

Prefer Conventional Commits for PR titles, which become the squash-merge commit
message.
