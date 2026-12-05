import com.vanniktech.maven.publish.AndroidSingleVariantLibrary

plugins {
  id("module-conventions")
  id(libs.plugins.android.classicLibrary.get().pluginId)
  id(libs.plugins.mavenPublish.get().pluginId)
}

mavenPublishing {
  // This runtime-only AAR has no API sources for AGP's embedded Dokka to document.
  configure(AndroidSingleVariantLibrary())
  pom {
    name = "MapLibre Compose Runtime (Android)"
    description =
      "The MapLibre Native FFI runtime for MapLibre Compose on Android, with the Vulkan and " +
        "OpenGL ES backends."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

android {
  namespace = "org.maplibre.compose.runtime"

  compileSdk {
    version =
      release(libs.versions.android.compileSdk.get().toInt()) {
        minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
      }
  }

  defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
}

dependencies {
  runtimeOnly(libs.maplibre.nativeFfi.runtime)
}
