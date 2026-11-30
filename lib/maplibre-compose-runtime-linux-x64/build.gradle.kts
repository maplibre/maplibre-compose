plugins {
  id("module-conventions")
  `java-library`
  id(libs.plugins.mavenPublish.get().pluginId)
}

mavenPublishing {
  pom {
    name = "MapLibre Compose Runtime (Linux x64)"
    description =
      "MapLibre Native and LWJGL native libraries for running MapLibre Compose " +
        "on Linux x64 with the Vulkan and OpenGL backends."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

dependencies {
  runtimeOnly(project(":lib:location-runtime-linux"))

  DesktopHostPlatform.LinuxX64.runtimeDependencies(
      ffiVersion = libs.versions.maplibre.nativeFfi.get(),
      lwjglVersion = libs.versions.lwjgl.get(),
    )
    .forEach { runtimeOnly(it) }
}
