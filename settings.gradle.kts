rootProject.name = "maplibre-compose-project"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
  repositories {
    google {
      @Suppress("UnstableApiUsage")
      mavenContent {
        includeGroupAndSubgroups("androidx")
        includeGroupAndSubgroups("com.android")
        includeGroupAndSubgroups("com.google")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  @Suppress("UnstableApiUsage")
  repositories {
    google {
      mavenContent {
        includeGroupAndSubgroups("androidx")
        includeGroupAndSubgroups("com.android")
        includeGroupAndSubgroups("com.google")
      }
    }
    mavenCentral()
    maven("https://developer.huawei.com/repo/") {
      content { includeGroupAndSubgroups("com.huawei") }
    }
    // A local MapLibre Native FFI build, staged with its `kotlin:publish` task, replaces the
    // published one.
    providers.gradleProperty("maplibre.nativeFfi.repository").orNull?.let { repository ->
      exclusiveContent {
        forRepository { maven(repository) }
        filter { includeGroup("org.maplibre.nativeffi") }
      }
    }
  }
}

include(
  ":",
  ":benchmarks:core",
  ":benchmarks:android",
  ":benchmarks:ios",
  ":demo-app",
  ":demo-app:common",
  ":demo-app:android",
  ":demo-app:android-auto",
  ":demo-app:wearos",
  ":demo-app:desktop",
  ":demo-app:desktop-nucleus",
  ":demo-app:macos",
  ":lib",
  ":lib:maplibre-compose",
  ":lib:maplibre-compose-material3",
  ":lib:maplibre-compose-runtime-android",
  ":lib:location",
  ":lib:location-runtime-gms",
  ":lib:location-runtime-hms",
  ":lib:location-runtime-linux",
  ":lib:location-runtime-macos",
  ":lib:location-runtime-windows",
  ":lib:maplibre-compose-runtime-linux-x64",
  ":lib:maplibre-compose-runtime-linux-arm64",
  ":lib:maplibre-compose-runtime-macos-arm64",
  ":lib:maplibre-compose-runtime-windows-x64",
  ":lib:maplibre-compose-runtime-windows-arm64",
  ":tools:code-metrics",
)
