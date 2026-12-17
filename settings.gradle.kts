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
    gradlePluginPortal { content { includeGroup("dev.nucleusframework") } }
    maven("https://developer.huawei.com/repo/") {
      content { includeGroupAndSubgroups("com.huawei") }
    }
    ivy("https://raw.githubusercontent.com") {
      patternLayout {
        artifact("/[organisation]/[module]/[revision]/src/reference/v8.[ext]")
      }
      metadataSources { artifact() }
      content { includeModule("maplibre", "maplibre-style-spec") }
    }
  }
}

include(
  ":",
  ":benchmarks:core",
  ":benchmarks:android",
  ":benchmarks:baseline-profile",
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
  ":lib:maplibre-compose-extra-plugins",
  ":lib:maplibre-compose-material3",
  ":lib:maplibre-compose-nucleus",
  ":lib:maplibre-compose-gradle-plugin",
  ":lib:location",
  ":lib:location-runtime-gms",
  ":lib:location-runtime-hms",
  ":lib:maplibre-compose-runtime-linux-x64",
  ":lib:maplibre-compose-runtime-linux-arm64",
  ":lib:maplibre-compose-runtime-macos-arm64",
  ":lib:maplibre-compose-runtime-windows-x64",
  ":lib:maplibre-compose-runtime-windows-arm64",
  ":tools:capture",
  ":tools:code-metrics",
)
