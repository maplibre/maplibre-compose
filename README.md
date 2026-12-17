<p align="center">
  <picture>
    <source
      media="(prefers-color-scheme: dark)"
      srcset="https://maplibre.org/img/maplibre-logos/maplibre-logo-for-dark-bg.svg"
    >
    <source
      media="(prefers-color-scheme: light)"
      srcset="https://maplibre.org/img/maplibre-logos/maplibre-logo-for-light-bg.svg"
    >
    <img
      alt="MapLibre Logo"
      src="https://maplibre.org/img/maplibre-logos/maplibre-logo-for-light-bg.svg"
      width="200"
    >
  </picture>
</p>

# MapLibre for Compose Multiplatform

[![Maven Central Version](https://img.shields.io/maven-central/v/org.maplibre.compose/maplibre-compose?label=Maven)](https://central.sonatype.com/namespace/org.maplibre.compose)
[![License](https://img.shields.io/github/license/maplibre/maplibre-compose?label=License)](https://github.com/maplibre/maplibre-compose/blob/main/LICENSE)
[![Kotlin Version](https://img.shields.io/badge/dynamic/toml?url=https%3A%2F%2Fraw.githubusercontent.com%2Fmaplibre%2Fmaplibre-compose%2Frefs%2Fheads%2Fmain%2Fgradle%2Flibs.versions.toml&query=versions.gradle-kotlin&prefix=v&logo=kotlin&label=Kotlin)](./gradle/libs.versions.toml)
[![Compose Version](https://img.shields.io/badge/dynamic/toml?url=https%3A%2F%2Fraw.githubusercontent.com%2Fmaplibre%2Fmaplibre-compose%2Frefs%2Fheads%2Fmain%2Fgradle%2Flibs.versions.toml&query=versions.gradle-compose&prefix=v&logo=jetpackcompose&label=Compose)](./gradle/libs.versions.toml)
[![Documentation](https://img.shields.io/badge/Documentation-blue?logo=astro&logoColor=white)](https://maplibre.org/maplibre-compose/)
[![API Reference](https://img.shields.io/badge/API_Reference-blue?logo=Kotlin&logoColor=white)](https://maplibre.org/maplibre-compose/api/)
[![Slack](https://img.shields.io/badge/Slack-4A154B?logo=slack&logoColor=white)](https://osmus.slack.com/archives/maplibre-compose)

## Introduction

MapLibre Compose shows interactive [MapLibre][maplibre] maps in [Compose
Multiplatform][compose] apps on Android, iOS, macOS, desktop, and the web. Every
platform renders with [MapLibre Native][mln], which runs as WebAssembly in the
browser.

<p align="center">
  <picture>
    <source
      media="(prefers-reduced-motion: reduce)"
      srcset="https://github.com/user-attachments/assets/2bd20870-6756-47fe-8dde-45f6eaa284dd"
    >
    <img
      src="https://github.com/user-attachments/assets/1dd7da49-a1cf-42c1-aee5-4e98cbc3a87e"
      width="880"
      alt="MapLibre Compose running on Android, Desktop, and iOS"
    >
  </picture>
</p>

## Usage

- [Getting Started](https://maplibre.org/maplibre-compose/getting-started/)
- [API Reference](https://maplibre.org/maplibre-compose/api/)
- [Demo App](./demo-app)

## Stability

MapLibre Compose uses [Kotlin's stability levels][stability] to describe update
risk. The public API is still evolving, and minor releases can contain breaking
changes.

| Platform             | Stability                                                             |
| -------------------- | --------------------------------------------------------------------- |
| Android              | [![Beta](https://kotl.in/badges/beta.svg)][stability]                 |
| iOS                  | [![Beta](https://kotl.in/badges/beta.svg)][stability]                 |
| macOS Native (ARM64) | [![Experimental](https://kotl.in/badges/experimental.svg)][stability] |
| Desktop (JVM)        | [![Alpha](https://kotl.in/badges/alpha.svg)][stability]               |
| Web                  | [![Alpha](https://kotl.in/badges/alpha.svg)][stability]               |

Desktop and Web are Alpha because their platform integrations depend on
implementation details in Compose and Skia.

## Sponsors

CI is provided by [Blacksmith](https://www.blacksmith.sh/) under its open source
program.

<a href="https://www.blacksmith.sh/">
  <img
    alt="CI powered by Blacksmith"
    src="https://github.com/user-attachments/assets/7d8455df-0b86-4676-9df8-fefe1f69ae4b"
    width="240"
  >
</a>

[compose]: https://www.jetbrains.com/compose-multiplatform/
[maplibre]: https://maplibre.org/
[mln]: https://github.com/maplibre/maplibre-native
[stability]: https://kotlinlang.org/docs/components-stability.html
